package com.example.investfeed.domain.stock.service

import com.example.investfeed.common.util.DateUtil
import com.example.investfeed.common.util.failure
import com.example.investfeed.global.constant.RedisKeyPrefix
import com.example.investfeed.global.holiday.HolidayService
import com.example.investfeed.global.holiday.KrMarketSessionService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.data.redis.core.RedisTemplate
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import com.example.investfeed.domain.dividend.service.StockDividendService
import com.example.investfeed.domain.stock.dto.req.StockCandleReq
import com.example.investfeed.domain.stock.dto.req.StockDetailReq
import com.example.investfeed.domain.stock.dto.req.StockInvestorFlowReq
import com.example.investfeed.domain.stock.dto.req.StockStreamReq
import com.example.investfeed.domain.stock.dto.res.*
import com.example.investfeed.domain.stock.repository.StockMasterRepository
import com.example.investfeed.kiwoom.chart.client.StockChartClient
import com.example.investfeed.kiwoom.chart.dto.stock.req.*
import com.example.investfeed.kiwoom.chart.dto.stock.res.KiwoomStockChartDay
import com.example.investfeed.kiwoom.price.dto.res.KiwoomStockTradeInfoRes
import com.example.investfeed.kiwoom.chart.enum.StockChartType
import com.example.investfeed.kiwoom.etf.client.EtfClient
import com.example.investfeed.kiwoom.etf.dto.req.KiwoomEtfTimeTrendReq
import com.example.investfeed.kiwoom.price.client.PriceClient
import com.example.investfeed.kiwoom.price.dto.req.KiwoomStockProgramTradeDayReq
import com.example.investfeed.kiwoom.price.dto.req.KiwoomStockProgramTradeMinuteReq
import com.example.investfeed.kiwoom.price.dto.req.KiwoomStockTradeInfoReq
import com.example.investfeed.kiwoom.shortselling.client.ShortSellingClient
import com.example.investfeed.kiwoom.shortselling.dto.req.KiwoomStockShortSellingReq
import com.example.investfeed.kiwoom.socket.KiwoomStreamClient
import com.example.investfeed.kiwoom.socket.dto.StreamEntry
import com.example.investfeed.kiwoom.socket.dto.StreamMarket
import com.example.investfeed.kiwoom.stock.client.StockClient
import com.example.investfeed.kiwoom.stock.dto.req.*
import mu.KotlinLogging
import org.springframework.stereotype.Service
import kotlinx.coroutines.runBlocking
import com.example.investfeed.domain.watchlist.service.WatchlistService
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlin.coroutines.cancellation.CancellationException

@Service
class StockService(
    private val kiwoomStreamClient: KiwoomStreamClient,
    private val stockClient: StockClient,
    private val priceClient: PriceClient,
    private val stockChartClient: StockChartClient,
    private val shortSellingClient: ShortSellingClient,
    private val stockDividendService: StockDividendService,
    private val stockMasterRepository: StockMasterRepository,
    private val etfClient: EtfClient,
    private val krMarketSessionService: KrMarketSessionService,
    private val watchlistService: WatchlistService,
    private val holidayService: HolidayService,
    private val redisTemplate: RedisTemplate<String, String>,
    private val objectMapper: ObjectMapper,
) {
    private val log = KotlinLogging.logger {}
    // 그날 수급이 확정됐다고 보는 시각. 이 수급으로 등급을 매기는 추천 산출(22:00)과 같은 기준
    private val INVESTOR_FLOW_SETTLED: LocalTime = LocalTime.of(22, 0)
    private val MARKET_CODE_ETF = "8"
    private val DATE_PATTERN = Regex("\\d{8}")

    private fun normalizeMarketName(marketName: String?): String? =
        if (marketName == "거래소") "코스피" else marketName

    /**
     * 종목 상세. 서로 다른 TR 8건(기본정보·종목정보·거래정보·투자자·차트·투자자차트·프로그램매매·VI)은 독립이라 동시에 요청하고,
     * 다른 응답에 의존하는 호출(시간외 단일가=종목정보, 공매도=프로그램매매 날짜, 배당=시장구분, ETF 괴리율=시장구분)만 뒤에서 부른다.
     * 코루틴 경계: 요청 스레드에서 runBlocking — SecurityContext·JPA 세션이 그대로 보인다.
     */
    fun getStock(
        stkCd: String,
        req: StockDetailReq,
        memberId: Long,
    ): StockDetailRes = runBlocking {
        val defaultInfoDeferred = async { stockClient.stockDefaultInfo(req = KiwoomDefaultStockInfoReq(stk_cd = stkCd)) }
        val infoDeferred = async {
            stockClient.stockInfo(req = KiwoomStockInfoReq(stk_cd = stkCd.replace("_AL", "").replace("_NXT", "").replace("_SOR", "")))
        }
        val tradeInfoDeferred = async { priceClient.stockTradeInfo(req = KiwoomStockTradeInfoReq(stk_cd = stkCd)) }
        val investorDeferred = async {
            stockClient.stockInvestor(
                req = KiwoomStockInvestorReq(dt = DateUtil.today("yyyyMMdd"), stk_cd = stkCd, amt_qty_tp = "2", trde_tp = "0", unit_tp = "1")
            )
        }
        val chartDeferred = async { fetchChartList(stkCd, req.chartType, tradeInfoDeferred) }
        val chartInvestorDeferred = async {
            stockChartClient.stockChartInvestor(req = KiwoomStockChartInvestorReq(mrkt_tp = "000", amt_qty_tp = "2", trde_tp = "0", stk_cd = stkCd))
        }
        val programTradeDeferred = async {
            priceClient.stockProgramTradeDay(req = KiwoomStockProgramTradeDayReq(amt_qty_tp = "2", stk_cd = stkCd, date = DateUtil.today("yyyyMMdd")))
        }
        val viListDeferred = async { fetchViList(stkCd) }
        val dailyChartDeferred = if (req.chartType == StockChartType.DAY) null else async { fetchDayChartRowsOrNull(stkCd) }

        val kiwoomStockDefaultInfoRes = defaultInfoDeferred.await()
        val kiwoomStockInfoRes = infoDeferred.await()
        val etfDisptyDeferred = if (kiwoomStockInfoRes.marketCode == MARKET_CODE_ETF) async { fetchEtfDisptyRt(stkCd) } else null
        val kiwoomStockTradeInfoRes = tradeInfoDeferred.await()
        val kiwoomStockInvestor = investorDeferred.await()

        var stockInfo: StockInfo? = null
        if (kiwoomStockDefaultInfoRes.return_code == 0 && kiwoomStockTradeInfoRes.return_code == 0) {
            stockInfo = StockInfo(
                stkCd = kiwoomStockDefaultInfoRes.stk_cd,
                stkNm = kiwoomStockDefaultInfoRes.stk_nm,
                per = kiwoomStockDefaultInfoRes.per,
                eps = kiwoomStockDefaultInfoRes.eps,
                roe = kiwoomStockDefaultInfoRes.roe,
                pbr = kiwoomStockDefaultInfoRes.pbr,
                mac = kiwoomStockDefaultInfoRes.mac,
                macWght = kiwoomStockDefaultInfoRes.mac_wght,
                forExhRt = kiwoomStockDefaultInfoRes.for_exh_rt,
                _250hgst = kiwoomStockDefaultInfoRes._250hgst,
                _250lwst = kiwoomStockDefaultInfoRes._250lwst,
                highPric = kiwoomStockDefaultInfoRes.high_pric,
                openPric = kiwoomStockDefaultInfoRes.open_pric,
                lowPric = kiwoomStockDefaultInfoRes.low_pric,
                curPrc = kiwoomStockDefaultInfoRes.cur_prc,
                preSig = kiwoomStockDefaultInfoRes.pre_sig,
                predPre = kiwoomStockDefaultInfoRes.pred_pre,
                fluRt = kiwoomStockDefaultInfoRes.flu_rt,
                trdeQty = kiwoomStockDefaultInfoRes.trde_qty,
                trdePrica = kiwoomStockTradeInfoRes.trde_prica,
                tm = kiwoomStockTradeInfoRes.date + DateUtil.time("HHmm"),
                nxtEnable = kiwoomStockInfoRes.nxtEnable,
                orderWarning = kiwoomStockInfoRes.orderWarning,
                auditInfo = kiwoomStockInfoRes.auditInfo,
                state = kiwoomStockInfoRes.state,
                marketCode = kiwoomStockInfoRes.marketCode,
                marketName = normalizeMarketName(kiwoomStockInfoRes.marketName),
                upName = kiwoomStockInfoRes.upName,
                disptyRt = etfDisptyDeferred?.await(),
            ).apply {
                if (krMarketSessionService.today().isCallAuction(LocalTime.now())) {
                    val pric = kiwoomStockDefaultInfoRes.exp_cntr_pric
                    if (!pric.isNullOrBlank() && pric != "0") {
                        expCntrPric = pric
                    }
                }
            }
        }

        val stockInvestorList: MutableList<StockInvestor> = mutableListOf()
        if (kiwoomStockInvestor.return_code == 0) {
            kiwoomStockInvestor.stk_invsr_orgn?.forEach {
                stockInvestorList.add(
                    StockInvestor(
                        dt = it.dt,
                        indInvsr = it.ind_invsr,
                        frgnrInvsr = it.frgnr_invsr,
                        orgn = it.orgn,
                        etcFnnc = it.etc_fnnc,
                        fnncInvt = it.fnnc_invt,
                        insrnc = it.insrnc,
                        invtrt = it.invtrt,
                        samoFund = it.samo_fund,
                        penfndEtc = it.penfnd_etc,
                        bank = it.bank,
                        natn = it.natn,
                        etcCorp = it.etc_corp,
                        natfor = it.natfor
                    )
                )
            }
        }

        val (chartListRes, kiwoomDayChartList) = chartDeferred.await()

        val kiwoomIndexInvestorRes = chartInvestorDeferred.await()

        val stockInvestorChartList: MutableList<StockInvestorChart> = mutableListOf()
        if (kiwoomIndexInvestorRes.return_code == 0) {
            kiwoomIndexInvestorRes.opmr_invsr_trde_chart?.forEach {
                stockInvestorChartList.add(
                    StockInvestorChart(
                        tm = it.tm,
                        frgnrInvsr = it.frgnr_invsr,
                        orgn = it.orgn,
                        penfnd_etc = it.penfnd_etc,
                    )
                )
            }
        }

        val kiwoomStockProgramTradeDayRes = programTradeDeferred.await()

        val stockProgramList: MutableList<StockProgram> = mutableListOf()
        if(kiwoomStockProgramTradeDayRes.return_code == 0) {
            kiwoomStockProgramTradeDayRes.stk_daly_prm_trde_trnsn?.forEach {
                stockProgramList.add(
                    StockProgram(
                        dt = it.dt,
                        prmSellQty = "-" + it.prm_sell_qty,
                        prmBuyQty = it.prm_buy_qty,
                        prmNetprpsQty = it.prm_netprps_qty?.replace("--", "-"),
                        prmNetprpsQtyIrds = it.prm_netprps_qty_irds?.replace("--", "-"),
                    )
                )
            }
        }

        // 공매도 조회 기간은 프로그램매매 응답의 날짜 범위에 의존 — 순차
        val kiwoomStockShortSellingRes = shortSellingClient.stockShortSelling(
            req = KiwoomStockShortSellingReq(
                stk_cd = stkCd,
                tm_tp = "1",
                strt_dt = stockProgramList.lastOrNull()?.dt ?: DateUtil.today("yyyyMMdd"),
                end_dt = stockProgramList.firstOrNull()?.dt ?: DateUtil.today("yyyyMMdd"),
            )
        )

        val stockShortSellingList: MutableList<StockShortSelling> = mutableListOf()
        if (kiwoomStockShortSellingRes.return_code == 0) {
            kiwoomStockShortSellingRes.shrts_trnsn?.forEach {
                stockShortSellingList.add(
                    StockShortSelling(
                        dt = it.dt,
                        trdeQty = it.trde_qty,
                        shrtsQty = it.shrts_qty,
                        trdeWght = it.trde_wght,
                        shrtsTrdePrica = it.shrts_trde_prica,
                        shrtsAvgPric = it.shrts_avg_pric,
                    )
                )
            }
        }

        val dividendList = stockDividendService.getDividendList(stkCd, kiwoomStockInfoRes.marketCode)

        val viList: List<StockVi> = viListDeferred.await()

        val dailyPriceList = try {
            val dayList = kiwoomDayChartList
                ?: dailyChartDeferred?.await()
                ?: emptyList()

            dayList.mapIndexed { index, it ->
                val curPrc = it.cur_prc?.removePrefix("+")?.removePrefix("-")?.toLongOrNull() ?: 0L
                val predClosePric = dayList.getOrNull(index + 1)?.cur_prc
                    ?.removePrefix("+")?.removePrefix("-")?.toLongOrNull() ?: 0L
                val predPre = curPrc - predClosePric
                val fluRt = if (predClosePric > 0L) predPre.toDouble() / predClosePric * 100 else 0.0

                StockDailyPrice(
                    dt = it.dt,
                    curPrc = it.cur_prc,
                    predPreSig = if (predPre > 0L) "2" else if (predPre < 0L) "5" else "3",
                    predPre = if (predPre > 0L) "+$predPre" else "$predPre",
                    fluRt = if (predClosePric <= 0L) "" else if (predPre > 0L) "+%.2f".format(fluRt) else "%.2f".format(fluRt),
                    accTrdeQty = it.trde_qty,
                )
            }
        } catch (e: Exception) {
            log.failure(e) { "국내 주식 일별 시세 조회 실패 : stkCd=$stkCd" }
            emptyList()
        }

        StockDetailRes(
            stockInfo = stockInfo,
            stockChartList = chartListRes,
            stockInvestorChartList = stockInvestorChartList,
            stockInvestorList = stockInvestorList,
            stockProgramList = stockProgramList,
            stockShortSellingList = stockShortSellingList,
            dailyPriceList = dailyPriceList,
            dividendList = dividendList,
            viList = viList,
            watchlistGroupIds = watchlistGroupIdsOf(memberId, stkCd),
        )
    }

    /** 이 종목이 들어 있는 내 관심 그룹. 하트는 부가 정보라 조회에 실패해도 상세 전체를 실패시키지 않는다. */
    private fun watchlistGroupIdsOf(memberId: Long, stkCd: String): List<Long> = try {
        watchlistService.groupIdsContaining(memberId, stkCd, stexTp = null)
    } catch (e: Exception) {
        log.failure(e) { "관심 그룹 조회 실패 : stkCd=$stkCd" }
        emptyList()
    }


    /**
     * 차트의 과거 구간 한 페이지. cursor 없이 부르면 가장 최근 구간, cursor 를 주면 그 이전 구간.
     * 분봉도 당일로 자르지 않고 받은 그대로 준다(종목 상세의 분봉은 선 차트용이라 당일만 준다).
     */
    fun getStockCandles(stkCd: String, req: StockCandleReq): StockCandleRes = runBlocking {
        val page = stockChartClient.chartPage(
            chartType = req.chartType,
            stkCd = stkCd,
            baseDt = DateUtil.today("yyyyMMdd"),
            nextKey = req.cursor,
        )
        StockCandleRes(
            candles = page.rows.map {
                StockChart(dt = it.dt, curPrc = it.cur_prc, openPric = it.open_pric, highPric = it.high_pric, lowPric = it.low_pric, trdeQty = it.trde_qty, trdePrica = it.trde_prica)
            },
            nextCursor = page.nextKey,
        )
    }

    /**
     * 차트 수급 지표의 일별 외국인·연기금 순매수 금액 한 페이지(키움 ka10059 1회). cursor 없이 부르면 오늘부터, 주면 그날부터 과거로.
     * 금액은 추천 로직과 같은 산식(순매수 수량 × 그날 종가)이다. 장중 오늘 값은 잠정치 그대로 준다(수급 표와 같은 값).
     * 요청한 날보다 뒤의 행은 버린다. 키움이 일자를 무시하고 같은 페이지를 다시 주면 남는 행이 없어 이어 받기가 끝난다.
     */
    fun getStockInvestorFlows(stkCd: String, req: StockInvestorFlowReq): StockInvestorFlowRes {
        req.cursor?.let { return fetchInvestorFlows(stkCd, it) }    // 형식은 요청 검증(@Pattern)에서 막는다
        // 최근 페이지는 차트들이 1분마다 다시 묻는다. 같은 종목은 저장해 둔 값을 같이 써서 키움 호출을 줄인다
        val key = RedisKeyPrefix.STOCK_INVESTOR_FLOW.prefix + stkCd
        redisTemplate.opsForValue().get(key)?.let { return objectMapper.readValue(it, StockInvestorFlowRes::class.java) }
        val now = LocalDateTime.now()
        val res = fetchInvestorFlows(stkCd, now.toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE))
        // 언제까지 둘지는 요청 시각으로 정하고, 남은 시간은 키움 응답을 받은 뒤에 잰다.
        // (호출 전 시각으로 재면 응답 시간만큼 다음 분까지 남아, 다음 분의 요청이 지난 값을 받는다)
        investorFlowCacheUntil(now, res)
            ?.let { Duration.between(LocalDateTime.now(), it) }
            ?.takeIf { it.toMillis() > 0 }
            ?.let { redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(res), it) }
        return res
    }

    /**
     * 수급 최근 페이지를 언제까지 저장해 둘지. null 이면 저장하지 않는다(빈 응답도 저장하지 않는다).
     * - 거래일 NXT 시작~22:00: 장중 잠정치와 마감 뒤 확정을 기다리는 구간이라, 그 분이 끝날 때까지만 같이 쓴다
     *   (차트들이 매 분 같은 순간에 물으므로 갱신 속도는 그대로다)
     * - 그 밖(22:00 이후·개장 전·주말·휴장일): 다음 거래일 NXT 시작까지. 단 마지막 거래일 값이 아직 없으면
     *   저장하지 않고 다음 요청 때 다시 묻는다(키움 반영이 늦어도 다음 날 아침까지 비어 있지 않게)
     */
    internal fun investorFlowCacheUntil(now: LocalDateTime, res: StockInvestorFlowRes): LocalDateTime? {
        val latestDt = res.flows.maxOfOrNull { it.dt } ?: return null
        val today = now.toLocalDate()
        val time = now.toLocalTime()
        val todayOpen = if (holidayService.isHoliday(today)) null else krMarketSessionService.of(today).nxtOpen
        return when {
            todayOpen != null && !time.isBefore(todayOpen) && time.isBefore(INVESTOR_FLOW_SETTLED) ->
                now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
            else -> {
                val lastDay = if (todayOpen != null && !time.isBefore(INVESTOR_FLOW_SETTLED)) today
                    else holidayService.lastTradingDay(today.minusDays(1))
                if (latestDt < lastDay.format(DateTimeFormatter.BASIC_ISO_DATE)) return null
                if (todayOpen != null && time.isBefore(todayOpen)) today.atTime(todayOpen)
                else holidayService.nextTradingDay(today).let { it.atTime(krMarketSessionService.of(it).nxtOpen) }
            }
        }
    }

    private fun fetchInvestorFlows(stkCd: String, baseDt: String): StockInvestorFlowRes = runBlocking {
        val res = stockClient.stockInvestor(
            req = KiwoomStockInvestorReq(dt = baseDt, stk_cd = stkCd, amt_qty_tp = "2", trde_tp = "0", unit_tp = "1")
        )
        val flows = res.stk_invsr_orgn.orEmpty().mapNotNull { row ->
            val dt = row.dt?.takeIf { DATE_PATTERN.matches(it) && it <= baseDt } ?: return@mapNotNull null
            val price = kiwoomSignedLong(row.cur_prc)?.let(::abs) ?: return@mapNotNull null
            StockInvestorFlow(
                dt = dt,
                frgnrInvsrAmt = (kiwoomSignedLong(row.frgnr_invsr) ?: 0L) * price,
                penfndEtcAmt = (kiwoomSignedLong(row.penfnd_etc) ?: 0L) * price,
            )
        }
        val nextCursor = flows.minOfOrNull { it.dt }
            ?.let { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE).minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE) }
        StockInvestorFlowRes(flows = flows, nextCursor = nextCursor)
    }

    /** 키움 부호 숫자("+1234", "-1234", 모의서버의 "--1234")를 Long 으로. 비었거나 숫자가 아니면 null */
    private fun kiwoomSignedLong(value: String?): Long? =
        value?.trim()?.replace("--", "-")?.removePrefix("+")?.toLongOrNull()

    /** 종목 차트(차트 갱신용 경량 응답). 기본정보·종목정보·거래정보·차트 4건 동시 요청. */
    fun getStockChart(stkCd: String, req: StockDetailReq): StockChartRes = runBlocking {
        val defaultInfoDeferred = async { stockClient.stockDefaultInfo(req = KiwoomDefaultStockInfoReq(stk_cd = stkCd)) }
        val infoDeferred = async {
            stockClient.stockInfo(req = KiwoomStockInfoReq(stk_cd = stkCd.replace("_AL", "").replace("_NXT", "").replace("_SOR", "")))
        }
        val tradeInfoDeferred = async { priceClient.stockTradeInfo(req = KiwoomStockTradeInfoReq(stk_cd = stkCd)) }
        val chartDeferred = async { fetchChartList(stkCd, req.chartType, tradeInfoDeferred) }

        val kiwoomStockDefaultInfoRes = defaultInfoDeferred.await()
        val kiwoomStockInfoRes = infoDeferred.await()
        val kiwoomStockTradeInfoRes = tradeInfoDeferred.await()

        var stockInfo: StockInfo? = null
        if (kiwoomStockDefaultInfoRes.return_code == 0 && kiwoomStockTradeInfoRes.return_code == 0) {
            stockInfo = StockInfo(
                stkCd = kiwoomStockDefaultInfoRes.stk_cd,
                stkNm = kiwoomStockDefaultInfoRes.stk_nm,
                per = kiwoomStockDefaultInfoRes.per,
                eps = kiwoomStockDefaultInfoRes.eps,
                roe = kiwoomStockDefaultInfoRes.roe,
                pbr = kiwoomStockDefaultInfoRes.pbr,
                mac = kiwoomStockDefaultInfoRes.mac,
                macWght = kiwoomStockDefaultInfoRes.mac_wght,
                forExhRt = kiwoomStockDefaultInfoRes.for_exh_rt,
                _250hgst = kiwoomStockDefaultInfoRes._250hgst,
                _250lwst = kiwoomStockDefaultInfoRes._250lwst,
                highPric = kiwoomStockDefaultInfoRes.high_pric,
                openPric = kiwoomStockDefaultInfoRes.open_pric,
                lowPric = kiwoomStockDefaultInfoRes.low_pric,
                curPrc = kiwoomStockDefaultInfoRes.cur_prc,
                preSig = kiwoomStockDefaultInfoRes.pre_sig,
                predPre = kiwoomStockDefaultInfoRes.pred_pre,
                fluRt = kiwoomStockDefaultInfoRes.flu_rt,
                trdeQty = kiwoomStockDefaultInfoRes.trde_qty,
                trdePrica = kiwoomStockTradeInfoRes.trde_prica,
                tm = kiwoomStockTradeInfoRes.date + DateUtil.time("HHmm"),
                nxtEnable = kiwoomStockInfoRes.nxtEnable,
                orderWarning = kiwoomStockInfoRes.orderWarning,
                auditInfo = kiwoomStockInfoRes.auditInfo,
                state = kiwoomStockInfoRes.state,
                marketCode = kiwoomStockInfoRes.marketCode,
                marketName = normalizeMarketName(kiwoomStockInfoRes.marketName),
                upName = kiwoomStockInfoRes.upName,
            )
        }

        val (chartListRes, _) = chartDeferred.await()

        StockChartRes(stockInfo = stockInfo, stockChartList = chartListRes)
    }

    /**
     * 차트 종류별 TR 1건 조회 후 공통 응답으로 변환. DAY 면 원본 일봉 행도 함께 돌려줘 일별시세가 재사용한다.
     * 분봉만 거래정보의 날짜로 당일 데이터를 거르므로 그 Deferred 를 받아 필요할 때만 기다린다.
     */
    private suspend fun fetchChartList(
        stkCd: String,
        chartType: StockChartType,
        tradeInfoDeferred: Deferred<KiwoomStockTradeInfoRes>,
    ): Pair<List<StockChart>, List<KiwoomStockChartDay>?> {
        val chartListRes: MutableList<StockChart> = mutableListOf()
        var kiwoomDayChartList: List<KiwoomStockChartDay>? = null
        when (chartType) {
            StockChartType.DAY -> {
                val res = stockChartClient.chartDayList(KiwoomStockChartDayReq(stk_cd = stkCd, base_dt = DateUtil.today("yyyyMMdd"), upd_stkpc_tp = "1"))
                if (res.return_code == 0) {
                    kiwoomDayChartList = res.stk_dt_pole_chart_qry
                    res.stk_dt_pole_chart_qry?.forEach { chartListRes.add(StockChart(dt = it.dt, curPrc = it.cur_prc, openPric = it.open_pric, highPric = it.high_pric, lowPric = it.low_pric, trdeQty = it.trde_qty, trdePrica = it.trde_prica)) }
                }
            }
            StockChartType.WEEK -> {
                val res = stockChartClient.chartWeekList(KiwoomStockChartWeekReq(stk_cd = stkCd, base_dt = DateUtil.today("yyyyMMdd"), upd_stkpc_tp = "1"))
                if (res.return_code == 0) res.stk_stk_pole_chart_qry?.forEach { chartListRes.add(StockChart(dt = it.dt, curPrc = it.cur_prc, openPric = it.open_pric, highPric = it.high_pric, lowPric = it.low_pric, trdeQty = it.trde_qty, trdePrica = it.trde_prica)) }
            }
            StockChartType.MONTH -> {
                val res = stockChartClient.chartMonthList(KiwoomStockChartMonthReq(stk_cd = stkCd, base_dt = DateUtil.today("yyyyMMdd"), upd_stkpc_tp = "1"))
                if (res.return_code == 0) res.stk_mth_pole_chart_qry?.forEach { chartListRes.add(StockChart(dt = it.dt, curPrc = it.cur_prc, openPric = it.open_pric, highPric = it.high_pric, lowPric = it.low_pric, trdeQty = it.trde_qty, trdePrica = it.trde_prica)) }
            }
            StockChartType.YEAR -> {
                val res = stockChartClient.chartYearList(KiwoomStockChartYearReq(stk_cd = stkCd, base_dt = DateUtil.today("yyyyMMdd"), upd_stkpc_tp = "1"))
                if (res.return_code == 0) res.stk_yr_pole_chart_qry?.forEach { chartListRes.add(StockChart(dt = it.dt, curPrc = it.cur_prc, openPric = it.open_pric, highPric = it.high_pric, lowPric = it.low_pric, trdeQty = it.trde_qty, trdePrica = it.trde_prica)) }
            }
            else -> {
                chartType.value?.let { tic ->
                    val res = stockChartClient.chartMinuteList(KiwoomStockChartMinuteReq(stk_cd = stkCd, tic_scope = tic, upd_stkpc_tp = "1"))
                    if (res.return_code == 0) {
                        val tradeDate = tradeInfoDeferred.await().date
                        res.stk_min_pole_chart_qry?.filter { tradeDate?.let { date -> it.cntr_tm?.contains(date) == true } == true }?.forEach {
                            chartListRes.add(StockChart(dt = it.cntr_tm, curPrc = it.cur_prc, openPric = it.open_pric, highPric = it.high_pric, lowPric = it.low_pric, trdeQty = it.trde_qty))
                        }
                    }
                }
            }
        }
        return chartListRes to kiwoomDayChartList
    }

    private suspend fun fetchEtfDisptyRt(stkCd: String): String? {
        return try {
            etfClient.etfTimeTrend(req = KiwoomEtfTimeTrendReq(stk_cd = stkCd.substringBefore("_")))
                .etftisl_trnsn
                ?.firstOrNull { !it.navetf.isNullOrBlank() }
                ?.navetf
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "getStock etfTimeTrend Error: stkCd=$stkCd" }
            null
        }
    }

    private suspend fun fetchViList(stkCd: String): List<StockVi> {
        return try {
            stockClient.viList(req = KiwoomStockViListReq(stk_cd = stkCd))
                .motn_stk
                ?.map { item ->
                    val direction = listOf(item.dynm_dispty_rt, item.static_dispty_rt, item.open_pric_pre_flu_rt)
                        .firstOrNull { rate -> ((rate?.trim()?.removePrefix("+")?.toDoubleOrNull()) ?: 0.0) != 0.0 }
                        ?.let { rate -> if (rate.trim().startsWith("-")) "하락" else "상승" }
                        ?: ""

                    StockVi(
                        motnPric = item.motn_pric,
                        motnTime = item.trde_cntr_proc_time,
                        relisTime = item.virelis_time,
                        viType = item.viaplc_tp,
                        dynmDisptyRt = item.dynm_dispty_rt,
                        staticDisptyRt = item.static_dispty_rt,
                        openPricPreFluRt = item.open_pric_pre_flu_rt,
                        vimotnCnt = item.vimotn_cnt,
                        direction = direction,
                        active = item.virelis_time.isNullOrBlank() || item.virelis_time == "000000",
                    )
                } ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "getStock viList Error: stkCd=$stkCd" }
            emptyList()
        }
    }

    private suspend fun fetchDayChartRowsOrNull(stkCd: String): List<KiwoomStockChartDay>? {
        return try {
            stockChartClient.chartDayList(
                req = KiwoomStockChartDayReq(stk_cd = stkCd, base_dt = DateUtil.today("yyyyMMdd"), upd_stkpc_tp = "1")
            ).stk_dt_pole_chart_qry
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "국내 주식 일별 시세 조회 실패 : stkCd=$stkCd" }
            null
        }
    }

    fun getStockProgramChart(
        stkCd: String
    ): List<StockProgramChart> {
        val stockProgramChartList: MutableList<StockProgramChart> = mutableListOf()

        val kiwoomStockProgramTradeMinuteRes = runBlocking { priceClient.stockProgramTradeMinute(
            req = KiwoomStockProgramTradeMinuteReq(
                amt_qty_tp = "2",
                stk_cd = stkCd,
                date = DateUtil.today("yyyyMMdd")
            )
        ) }

        if (kiwoomStockProgramTradeMinuteRes.return_code == 0) {
            kiwoomStockProgramTradeMinuteRes.stk_tm_prm_trde_trnsn
                ?.groupBy { it.tm?.substring(0, 4) }
                ?.map { (_, items) -> items.last() }
                ?.forEach {
                    stockProgramChartList.add(
                        StockProgramChart(
                            tm = it.tm?.substring(0, 4),
                            prmSellAmt = it.prm_sell_qty,
                            prmBuyAmt = it.prm_buy_qty,
                            prmNetprpsAmt = it.prm_netprps_qty?.replace("--", "-"),
                        )
                    )
                }
        }

        return stockProgramChartList.reversed()
    }

    fun searchStocks(
        keyword: String
    ): List<StockSearchItem> {
        return stockMasterRepository.findTop20ByStkNmContainingIgnoreCase(keyword)
            .map { StockSearchItem(stkCd = it.stkCd + "_AL", stkNm = it.stkNm, marketName = it.mrktNm ?: "") }
    }

    fun streamStocks(
        req: StockStreamReq
    ) {
        kiwoomStreamClient.register(
            StreamEntry(
                market = StreamMarket.NXT,
                items = req.items,
                types = listOf("0B", "0H", "1h")
            )
        )
    }

}