package com.example.investfeed.toss.socket

import com.example.investfeed.domain.us.stock.service.UsSessionBaseService
import com.example.investfeed.domain.us.stock.service.UsBrokerSymbolService
import com.example.investfeed.kiwoom.config.WebSocketHandler
import com.example.investfeed.toss.auth.service.TossAuthClient
import com.example.investfeed.common.util.failure
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import mu.KotlinLogging
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * 토스 미국 실시간 등록. 토스 연동 회원은 미국 실시간을 토스 체결로 받고, 미연동 회원은 키움 그대로다.
 * 토스 코드가 없는 종목(키움에만 있는 종목)과 기준 종가를 구하지 못한 종목은 연동 회원도 키움으로 받는다.
 * 토스 체결은 키움 미국 실시간 체결가(FE)와 같은 형식으로 보내 화면은 그대로 쓴다.
 *
 * 키움과 같은 규칙: 화면 이동에도 연결은 유지하고 다음 화면 등록이 구독을 덮어쓴다. 등록할 미국 종목이 없으면 구독만 비우고,
 * 화면 소켓이 5분간 없으면 정리 스케줄러가 연결을 끊는다. 토스 연결이 끊기면 화면 소켓을 닫아 화면이 다시 등록하게 한다.
 */
@Service
class TossStreamClient(
    private val tossSocketManager: TossSocketManager,
    private val tossAuthClient: TossAuthClient,
    private val usSessionBaseService: UsSessionBaseService,
    private val usBrokerSymbolService: UsBrokerSymbolService,
    private val webSocketHandler: WebSocketHandler,
    private val objectMapper: ObjectMapper,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        private const val TRADE_TYPE = "FE"   // 키움 미국주식 실시간 체결가와 같은 형식으로 보낸다
        private const val TRADE_NAME = "미국체결"
    }

    // 계정 → 종목별 전일대비 기준 종가. 다음 등록이 덮어쓰므로 유휴 정리 때는 지우지 않는다 (정리 직후 들어온 등록 값을 지우지 않도록)
    private val bases = ConcurrentHashMap<String, UsSessionBaseService.StreamBase>()

    // 계정 → 토스 코드별 화면 티커. 토스 체결을 화면이 등록한 티커(키움 표기)로 되돌려 보낸다
    private val tickersBySymbol = ConcurrentHashMap<String, Map<String, String>>()

    // 계정 → 구독 중인 종목별 마지막 체결가. 기준 종가가 바뀔 때 다시 보내는 데만 쓴다
    private val lastPrices = ConcurrentHashMap<String, ConcurrentHashMap<String, Double>>()

    /** 정리 스케줄러(매분): 화면 소켓이 5분간 없는 회원의 토스 연결을 끊는다 */
    fun releaseIdleConnections() {
        tossSocketManager.releaseIdleConnections()
    }

    /**
     * 정리 스케줄러(매분): 화면을 켜 둔 채 정규장이 끝나면 등락률 기준을 그날 종가로 바꾼다. 구독은 그대로 둔다.
     * 마감 직후 받은 종가는 확정 전일 수 있어, 모든 종목의 확정된 종가를 받을 때까지 매분 다시 읽는다 (화면 조회와 같은 Redis 값, 토스 호출은 약 2분마다).
     * 기준이 바뀐 종목은 마지막 체결가로 한 번 보내, 마감 뒤 체결이 없는 종목도 화면이 새 기준으로 바뀌게 한다
     */
    fun refreshBases(now: Instant = Instant.now()) {
        bases.forEach { (loginId, base) ->
            if (!webSocketHandler.hasSession(setOf(loginId))) return@forEach   // 화면이 없으면 다음 등록 때 새로 받는다
            val tickers = tickersBySymbol[loginId]?.values?.toSet() ?: return@forEach
            if (!base.isExpired(now) && base.settled && base.closes.keys.containsAll(tickers)) return@forEach

            try {
                if (!tossAuthClient.hasApiKey(loginId)) {   // 화면을 켜 둔 채 키를 지웠으면 매분 실패하지 않게 비우고, 화면이 다시 등록해 키움으로 받게 한다
                    clear(loginId)
                    webSocketHandler.requestReconnect(setOf(loginId))
                    return@forEach
                }
                val fresh = withMemberContext(loginId) { runBlocking { usSessionBaseService.streamBase(tickers) } } ?: return@forEach
                // 같은 날 종가를 다시 받은 것이면 이번에 못 받은 종목은 앞서 받은 값을 쓴다. 날짜가 바뀌었으면 이전 기준은 버린다
                val next = if (fresh.baseDate != base.baseDate) fresh else fresh.copy(
                    settled = fresh.settled && fresh.closes.keys.containsAll(tickers),
                    closes = base.closes + fresh.closes,
                )
                if (!bases.replace(loginId, base, next)) return@forEach   // 그 사이 화면이 다시 등록했으면 그 값을 둔다
                sendRebased(loginId, base.closes, next.closes)
            } catch (e: Exception) {
                log.failure(e) { "토스 실시간 기준 종가 갱신 실패: loginId=$loginId" }
            }
        }
    }

    /** 기준 종가가 달라진 종목만 마지막 체결가로 등락률을 다시 계산해 보낸다 */
    private fun sendRebased(loginId: String, before: Map<String, Double>, after: Map<String, Double>) {
        lastPrices[loginId]?.forEach { (ticker, cur) ->
            val close = after[ticker] ?: return@forEach
            if (close != before[ticker]) webSocketHandler.sendTo(setOf(loginId), tradeMessage(ticker, cur, close))
        }
    }

    /**
     * 화면 실시간 등록 (키움 등록 전에 부른다). tickers: 미국 종목 티커.
     * 토스 연동 회원이면 토스 코드와 기준 종가가 있는 종목을 토스로 구독하고, 토스로 받는 티커를 돌려준다.
     * 호출부는 돌려받은 티커만 키움 등록에서 빼고 나머지(토스 코드나 기준 종가가 없는 종목)는 키움으로 받는다.
     * 미연동 회원이거나 토스 종목코드를 아직 받지 못했으면 빈 집합 (전부 키움).
     * 토스 쪽이 실패하면(연결·토큰·기준 종가·종목코드 조회) 화면 등록을 막지 않고 빈 집합으로 전부 키움으로 받는다
     */
    fun register(tickers: List<String>): Set<String> {
        val loginId = tossAuthClient.currentLoginIdOrNull() ?: return emptySet()
        return try {
            registerToss(loginId, tickers)
        } catch (e: Exception) {
            forget(loginId)   // 남은 토스 구독의 체결은 버려지고, 다음 등록이 구독을 덮어쓴다
            log.failure(e) { "토스 미국 실시간 등록 실패, 키움으로 받음: loginId=$loginId" }
            emptySet()
        }
    }

    private fun registerToss(loginId: String, tickers: List<String>): Set<String> {
        if (!tossAuthClient.hasApiKey(loginId)) {
            clear(loginId)   // 키를 지운 회원의 남은 토스 구독이 키움 체결과 섞이지 않게
            return emptySet()
        }
        // 토스 종목코드를 한 번도 받지 못했으면 토스에 보낼 코드를 모르니 미연동 회원처럼 키움으로 받는다
        if (usBrokerSymbolService.tossSymbolsMissing()) {
            clear(loginId)   // 남은 토스 구독이 키움 체결과 섞이지 않게
            return emptySet()
        }

        // 토스 코드가 없는 종목은 토스로 구독하지 않는다 (키움 표기 그대로 보내면 받을 수 없다). 그 종목은 호출부가 키움에 등록한다
        val tossSymbols = usBrokerSymbolService.symbols(UsBrokerSymbolService.TOSS, tickers)
        if (tossSymbols.isEmpty()) {
            clear(loginId)
            return emptySet()
        }

        // 기준 종가가 없으면 토스 체결로 등락률을 만들 수 없어 버려진다. 그 종목은 토스로 받지 않고 호출부가 키움에 등록한다
        val base = runBlocking { usSessionBaseService.streamBase(tossSymbols.keys) }
        val byToss = tossSymbols.filterKeys { base != null && it in base.closes }
        if (base == null || byToss.isEmpty()) {
            clear(loginId)
            return emptySet()
        }

        // 구독 직후 오는 체결부터 새 기준으로 계산하도록 먼저 바꾼다
        // 연결이 이어지는 동안 계속 구독 중인 종목은 마지막 체결가를 이어받는다 (연결이 끊겼던 사이의 옛 가격은 버린다)
        val kept = if (tossSocketManager.isConnected(loginId)) lastPrices[loginId].orEmpty().filterKeys { it in byToss } else emptyMap()
        bases[loginId] = base
        tickersBySymbol[loginId] = byToss.entries.associate { (ticker, symbol) -> symbol to ticker }
        lastPrices[loginId] = ConcurrentHashMap(kept)   // 티커 뒤에 바꿔 이전 화면 종목의 체결가가 섞이지 않게
        if (!tossSocketManager.subscribe(loginId, byToss.values.toSet(), ::onTrade, ::onLost)) {
            forget(loginId)   // 연결하지 못했으니 전부 키움으로 받는다
            return emptySet()
        }
        return byToss.keys
    }

    /** 토스 소켓 수신 스레드에서 불린다. symbol: 토스 코드 */
    private fun onTrade(loginId: String, symbol: String, price: String) {
        val ticker = tickersBySymbol[loginId]?.get(symbol) ?: return
        val cur = price.toDoubleOrNull()?.takeIf { it > 0 } ?: return
        lastPrices[loginId]?.put(ticker, cur)
        val base = bases[loginId] ?: return
        // 정규장이 끝났는데 기준을 아직 못 바꿨으면 보내지 않는다 (화면 조회 값은 이미 새 기준이라 두 등락률이 번갈아 보인다).
        // 이때 받은 가격은 기준을 바꾼 뒤 refreshBases 가 보낸다
        if (base.isExpired(Instant.now())) return
        val prevClose = base.closes[ticker] ?: return
        webSocketHandler.sendTo(setOf(loginId), tradeMessage(ticker, cur, prevClose))
    }

    private fun clear(loginId: String) {
        forget(loginId)
        tossSocketManager.clear(loginId)
    }

    private fun onLost(loginId: String) {
        forget(loginId)
        webSocketHandler.requestReconnect(setOf(loginId))
    }

    /** 이 회원의 토스 체결을 화면에 보내지 않게 한다 (onTrade 가 티커를 못 찾아 버린다) */
    private fun forget(loginId: String) {
        bases.remove(loginId)
        tickersBySymbol.remove(loginId)
        lastPrices.remove(loginId)
    }

    /** 토스는 회원 본인 키로만 부를 수 있어 잠시 그 회원으로 바꿨다가 스케줄러 인증으로 되돌린다 */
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

    /** 키움 실시간 체결가(FE)와 같은 모양: 10 현재가, 11 전일대비, 12 등락율, 25 전일대비기호 (부호 포함 문자열) */
    private fun tradeMessage(symbol: String, cur: Double, prevClose: Double): String {
        val change = UsSessionBaseService.PriceChange.of(cur, prevClose)   // 화면 첫 시세와 같은 계산
        val values = mapOf(
            "10" to change.curPrc,
            "11" to change.predPre,
            "12" to change.fluRt,
            "25" to change.predPreSig,
        )
        return objectMapper.writeValueAsString(
            mapOf("trnm" to "REAL", "data" to listOf(mapOf("type" to TRADE_TYPE, "name" to TRADE_NAME, "item" to symbol, "values" to values)))
        )
    }
}
