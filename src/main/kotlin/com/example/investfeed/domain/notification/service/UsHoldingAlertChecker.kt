package com.example.investfeed.domain.notification.service

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.assistant.dto.factsheet.HoldingAlertHit
import com.example.investfeed.domain.assistant.service.UsMarketCalendarService
import com.example.investfeed.domain.auth.repository.MemberApiKeyRepository
import com.example.investfeed.domain.holding.repository.BrokerRepository
import com.example.investfeed.domain.notification.entity.AssetType
import com.example.investfeed.domain.notification.entity.Direction
import com.example.investfeed.domain.us.stock.repository.UsStockMasterRepository
import com.example.investfeed.domain.us.stock.service.UsEtfService
import com.example.investfeed.domain.us.stock.service.UsSessionBaseService
import com.example.investfeed.kiwoom.us.stock.client.UsStockClient
import com.example.investfeed.kiwoom.us.stock.dto.req.KiwoomUsStockInfoReq
import com.example.investfeed.kiwoom.us.stock.dto.res.KiwoomUsStockInfoRes
import kotlinx.coroutines.runBlocking
import mu.KotlinLogging
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * 미국 가격 알림 대상 한 건 — 보유 종목(held) 또는 보유하지 않은 관심종목 (2026-12-04).
 * code 는 보유 표와 같은 "티커_US" — 알림함의 달러 표기·상세 이동이 이 접미어로 판단한다
 */
data class UsAlertAsset(val memberId: Long, val code: String, val name: String, val held: Boolean) {
    val ticker: String get() = code.removeSuffix(UsHoldingAlertChecker.US_SUFFIX)
}

/** 미국 보유 종목·관심종목 급등락 알림. 판정 규칙은 보유·관심 공통이고, 보유만 비서 타임라인·텔레그램으로 간다 (PriceAlertJudge) */
@Service
class UsHoldingAlertChecker(
    private val usStockClient: UsStockClient,
    private val usStockMasterRepository: UsStockMasterRepository,
    private val usMarketCalendarService: UsMarketCalendarService,
    private val usSessionBaseService: UsSessionBaseService,
    private val usEtfService: UsEtfService,
    private val brokerRepository: BrokerRepository,
    private val memberApiKeyRepository: MemberApiKeyRepository,
    private val judge: PriceAlertJudge,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        val US_STOCK_THRESHOLDS = listOf(5.0, 10.0, 15.0, 20.0, 30.0)
        const val US_SUFFIX = "_US"
        private const val TOSS_BROKER_NAME = "토스증권"
        private val PRE_OPEN_ET: LocalTime = LocalTime.of(4, 0)
        private val US_OPEN_ET: LocalTime = LocalTime.of(9, 30)
        private val YYYYMMDD: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
    }

    /** assets 는 회원·종목별 한 건 (보유이면서 관심인 종목은 보유 한 건으로 합쳐 넘긴다) */
    fun check(assets: List<UsAlertAsset>, hits: MutableList<HoldingAlertHit>, now: LocalDateTime) {
        if (assets.isEmpty()) return

        val ny = now.atZone(UsMarketCalendarService.KST).withZoneSameInstant(UsMarketCalendarService.NY)
        val usDate = ny.toLocalDate()
        val nyTime = ny.toLocalTime()
        val regular = usMarketCalendarService.isUsTradingDay(usDate) && !nyTime.isBefore(US_OPEN_ET) && !nyTime.isAfter(usMarketCalendarService.closeTimeEt(usDate))
        val etfTickers = usEtfService.etfTickers(assets.map { it.ticker })
        if (regular) checkRegular(assets, etfTickers, hits, usDate) else checkExtSession(assets, etfTickers, hits, now)
    }

    /** 알림 이름은 목록 규칙을 따른다: 미국 ETF 는 티커, 그 밖은 보유 표·관심종목에 저장된 이름 */
    private fun alertName(a: UsAlertAsset, etfTickers: Set<String>): String =
        usEtfService.displayName(a.ticker, a.name, etfTickers) ?: a.name

    /** 정규장: 전일 종가(키움 base_close_pric) 대비 당일 고가·저가 */
    private fun checkRegular(assets: List<UsAlertAsset>, etfTickers: Set<String>, hits: MutableList<HoldingAlertHit>, usDate: LocalDate) {
        val byTicker = assets.groupBy { it.ticker }
        val stexByTicker = stexByTicker(byTicker.keys)
        val todayUs = usDate.format(YYYYMMDD)
        val seen = mutableSetOf<Pair<Long, String>>()

        byTicker.forEach { (ticker, members) ->
            val stexTp = stexByTicker[ticker] ?: run { log.warn { "미국 알림 종목 거래소 구분 없음(us_stock_master): $ticker" }; return@forEach }
            val res = stockInfo(stexTp, ticker) ?: return@forEach
            val base = price(res.base_close_pric) ?: return@forEach
            val high = price(res.high_pric) ?: return@forEach
            val low = price(res.low_pric) ?: return@forEach
            val curPrice = price(res.cur_prc)
            val curRate = curPrice?.let { (it - base) / base * 100 }
            val maxUpRt = (high - base) / base * 100
            val maxDownRt = (low - base) / base * 100
            val link = "/us-stock/detail/$stexTp/$ticker"

            members.filter { seen.add(it.memberId to it.code) }.forEach { a ->
                val t = AlertTarget(a.memberId, AssetType.STOCK, a.code, alertName(a, etfTickers), link, held = a.held, curRate = curRate, curPrice = curPrice)
                if (maxUpRt > 0) judge.judge(t, Direction.UP, maxUpRt, US_STOCK_THRESHOLDS, hits, usDate)
                if (maxDownRt < 0) judge.judge(t, Direction.DOWN, maxDownRt, US_STOCK_THRESHOLDS, hits, usDate)
                if (res.wk52_hgst_pric_dt == todayUs) judge.judge(t, Direction.HIGH_52W, high, PriceAlertJudge.SINGLE, hits, usDate)
                if (res.wk52_lwst_pric_dt == todayUs) judge.judge(t, Direction.LOW_52W, low, PriceAlertJudge.SINGLE, hits, usDate)
            }
        }
    }

    /**
     * 장외(애프터·데이·프리): 직전 정규장 공식 종가 대비 현재가 (2026-10-29).
     * - 토스 연동 회원: 토스 일봉 종가로 세 구간 모두
     * - 그 외 회원(토스 조회 실패 포함): 프리마켓만 키움 기준가. 키움은 프리마켓 무렵 거래일을 넘겨 base_close_pric 이
     *   직전 정규장 종가가 되고, 애프터·데이마켓에는 그 전날 종가로 남아 있다 (10-29 실측: 데이마켓 101.08 → 프리마켓 107.35)
     * 장외에서 보낸 알림도 다음 정규장에서 다시 보낸다 — 중복 방지는 AlertSession.EXT 로 따로 센다
     */
    private fun checkExtSession(assets: List<UsAlertAsset>, etfTickers: Set<String>, hits: MutableList<HoldingAlertHit>, now: LocalDateTime) {
        val assetsByMember = assets.groupBy { it.memberId }
        val tossBases = tossBases(assetsByMember)
        val kiwoomMembers = if (isPreMarket(now)) assetsByMember.keys - tossBases.keys else emptySet()
        if (tossBases.isEmpty() && kiwoomMembers.isEmpty()) return   // 정규장·휴장·장 사이 공백

        val tickers = tossBases.values.flatMap { it.closes.keys } +
            kiwoomMembers.flatMap { m -> assetsByMember.getValue(m).map { it.ticker } }
        val quotes = quotes(tickers.toSet())

        tossBases.forEach { (memberId, base) ->
            assetsByMember.getValue(memberId).distinctBy { it.code }.forEach { a ->
                val close = base.closes[a.ticker] ?: return@forEach
                val (stexTp, res) = quotes[a.ticker] ?: return@forEach
                judgeExt(a, alertName(a, etfTickers), stexTp, close, price(res.cur_prc) ?: return@forEach, base.baseDate, base.session, hits)
            }
        }

        if (kiwoomMembers.isEmpty()) return
        val baseDate = usMarketCalendarService.lastClosedUsTradingDay(now)
        kiwoomMembers.flatMap { assetsByMember.getValue(it) }.distinctBy { it.memberId to it.code }.forEach { a ->
            val (stexTp, res) = quotes[a.ticker] ?: return@forEach
            if (price(res.open_pric) != null) return@forEach   // 당일 시가가 남아 있으면 아직 거래일을 안 넘긴 것 → base_close_pric 이 직전 정규장 종가가 아니다
            val close = price(res.base_close_pric) ?: return@forEach
            judgeExt(a, alertName(a, etfTickers), stexTp, close, price(res.cur_prc) ?: return@forEach, baseDate, UsSessionBaseService.ExtSession.PRE, hits)
        }
    }

    private fun judgeExt(
        a: UsAlertAsset, name: String, stexTp: String, close: Double, curPrice: Double,
        baseDate: LocalDate, session: UsSessionBaseService.ExtSession, hits: MutableList<HoldingAlertHit>,
    ) {
        val rate = (curPrice - close) / close * 100
        val direction = when {
            rate > 0 -> Direction.UP
            rate < 0 -> Direction.DOWN
            else -> return
        }
        val t = AlertTarget(a.memberId, AssetType.STOCK, a.code, name, "/us-stock/detail/$stexTp/${a.ticker}", held = a.held, curRate = rate, curPrice = curPrice)
        judge.judge(t, direction, rate, US_STOCK_THRESHOLDS, hits, baseDate, session)
    }

    /** 토스 연동 회원별 기준 종가. 회원 본인 토스 키로 받고, 종가는 Redis 에 종목·날짜별로 남아 같은 종목은 처음 한 번만 토스를 부른다 */
    private fun tossBases(assetsByMember: Map<Long, List<UsAlertAsset>>): Map<Long, UsSessionBaseService.SessionBase> {
        val tossBroker = brokerRepository.findByName(TOSS_BROKER_NAME) ?: return emptyMap()
        return memberApiKeyRepository.findAllByBrokerId(tossBroker.id)
            .filter { it.member.id in assetsByMember }
            .associate { it.member.id to it.member.loginId }
            .mapNotNull { (memberId, loginId) ->
                val codes = assetsByMember.getValue(memberId).map { it.code }
                val base = try {
                    withMemberContext(loginId) { runBlocking { usSessionBaseService.currentBases(codes) } }
                } catch (e: Exception) {
                    log.failure(e) { "미국 장외 기준 종가 조회 실패: member=$memberId" }
                    null
                }
                base?.let { memberId to it }
            }.toMap()
    }

    /** 프리마켓 ET 04:00~09:30 (미국 거래일) */
    private fun isPreMarket(now: LocalDateTime): Boolean {
        val ny = now.atZone(UsMarketCalendarService.KST).withZoneSameInstant(UsMarketCalendarService.NY)
        val t = ny.toLocalTime()
        return usMarketCalendarService.isUsTradingDay(ny.toLocalDate()) && !t.isBefore(PRE_OPEN_ET) && t.isBefore(US_OPEN_ET)
    }

    private fun quotes(tickers: Set<String>): Map<String, Pair<String, KiwoomUsStockInfoRes>> {
        val stexByTicker = stexByTicker(tickers)
        return tickers.mapNotNull { ticker ->
            val stexTp = stexByTicker[ticker] ?: run { log.warn { "미국 알림 종목 거래소 구분 없음(us_stock_master): $ticker" }; return@mapNotNull null }
            stockInfo(stexTp, ticker)?.let { ticker to (stexTp to it) }
        }.toMap()
    }

    private fun stexByTicker(tickers: Collection<String>): Map<String, String> =
        usStockMasterRepository.findByStkCdIn(tickers).groupBy { it.stkCd }.mapValues { (_, rows) -> rows.first().stexTp }

    private fun stockInfo(stexTp: String, ticker: String): KiwoomUsStockInfoRes? = try {
        usStockClient.usStockInfo(KiwoomUsStockInfoReq(stex_tp = stexTp, stk_cd = ticker), alertLane = true)
    } catch (e: Exception) {
        log.failure(e) { "미국 알림 종목 시세 조회 실패: $ticker" }
        null
    }

    /** 토스는 회원 본인 키로만 부를 수 있어 잠시 그 회원으로 바꿨다가 스케줄러 인증으로 되돌린다 (키움 호출은 스케줄러 인증) */
    private fun <T> withMemberContext(loginId: String, block: () -> T): T {
        val context = SecurityContextHolder.getContext()
        val previous = context.authentication
        context.authentication = UsernamePasswordAuthenticationToken(loginId, null, emptyList())
        try {
            return block()
        } finally {
            context.authentication = previous
        }
    }

    private fun price(s: String?): Double? = s?.toDoubleOrNull()?.let { abs(it) }?.takeIf { it > 0 }
}
