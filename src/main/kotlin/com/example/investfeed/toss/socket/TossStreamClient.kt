package com.example.investfeed.toss.socket

import com.example.investfeed.domain.us.stock.service.UsSessionBaseService
import com.example.investfeed.domain.us.stock.service.UsBrokerSymbolService
import com.example.investfeed.kiwoom.config.WebSocketHandler
import com.example.investfeed.toss.auth.service.TossAuthClient
import com.example.investfeed.common.util.failure
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import mu.KotlinLogging
import org.springframework.stereotype.Service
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
    private val closes = ConcurrentHashMap<String, Map<String, Double>>()

    // 계정 → 토스 코드별 화면 티커. 토스 체결을 화면이 등록한 티커(키움 표기)로 되돌려 보낸다
    private val tickersBySymbol = ConcurrentHashMap<String, Map<String, String>>()

    /** 정리 스케줄러(매분): 화면 소켓이 5분간 없는 회원의 토스 연결을 끊는다 */
    fun releaseIdleConnections() {
        tossSocketManager.releaseIdleConnections()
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
        if (!tossAuthClient.hasApiKey(loginId)) return emptySet()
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
        val baseCloses = runBlocking { usSessionBaseService.streamCloses(tossSymbols.keys) }
        val byToss = tossSymbols.filterKeys { it in baseCloses }
        if (byToss.isEmpty()) {
            clear(loginId)
            return emptySet()
        }

        // 구독 직후 오는 체결부터 새 기준으로 계산하도록 먼저 바꾼다
        closes[loginId] = baseCloses
        tickersBySymbol[loginId] = byToss.entries.associate { (ticker, symbol) -> symbol to ticker }
        if (!tossSocketManager.subscribe(loginId, byToss.values.toSet(), ::onTrade, ::onLost)) {
            forget(loginId)   // 연결하지 못했으니 전부 키움으로 받는다
            return emptySet()
        }
        return byToss.keys
    }

    /** 토스 소켓 수신 스레드에서 불린다. symbol: 토스 코드 */
    private fun onTrade(loginId: String, symbol: String, price: String) {
        val ticker = tickersBySymbol[loginId]?.get(symbol) ?: return
        val prevClose = closes[loginId]?.get(ticker) ?: return
        val cur = price.toDoubleOrNull()?.takeIf { it > 0 } ?: return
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
        closes.remove(loginId)
        tickersBySymbol.remove(loginId)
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
