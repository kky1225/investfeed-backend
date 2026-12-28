package com.example.investfeed.domain.marketindex.service

import com.example.investfeed.binance.client.BinanceFuturesClient
import com.example.investfeed.common.util.MarketTimeUtil
import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.assistant.service.UsMarketCalendarService
import com.example.investfeed.domain.marketindex.MarketIndexType
import com.example.investfeed.domain.marketindex.dto.res.MarketIndexRes
import mu.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * 원자재(국제 금·WTI·은·구리) 시세. 네이버가 CME 상품을 로그인 사용자에게만 주기 시작해(2026-12-17) 바이낸스 무기한 선물 가격으로 보여 준다.
 *
 * 바이낸스는 24시간 거래되지만 CME 장 시간(뉴욕 전날 18:00 ~ 당일 17:00)에 맞춘다:
 * - 장이 쉬는 동안(평일 1시간·주말·미국 증시 휴장일)에는 직전 장의 마지막 가격에서 멈춘다
 * - 등락은 직전 장의 CME 정산 시각 가격과 비교한다 (바이낸스가 주는 24시간 등락은 CME 전일 대비와 다르다)
 * 조기폐장일은 따로 보지 않고 평일처럼 처리한다
 */
@Service
class CommodityQuoteService(
    private val binanceFuturesClient: BinanceFuturesClient,
    private val usMarketCalendarService: UsMarketCalendarService,
) {
    private val log = KotlinLogging.logger {}

    /** [settleTime]: CME 정산 시각 (뉴욕), [decimals]: 가격·등락폭의 소수 자릿수 */
    private data class Commodity(val type: MarketIndexType, val symbol: String, val settleTime: LocalTime, val decimals: Int = 2)

    private data class SettlePrice(val settledAt: Instant, val price: Double)
    private val settlePrices = ConcurrentHashMap<MarketIndexType, SettlePrice>()

    companion object {
        private const val SOURCE = "바이낸스"
        private val COMMODITIES = listOf(
            Commodity(MarketIndexType.GOLD_INTERNATIONAL, "XAUUSDT", LocalTime.of(13, 30)),
            Commodity(MarketIndexType.WTI, "CLUSDT", LocalTime.of(14, 30)),
            Commodity(MarketIndexType.SILVER, "XAGUSDT", LocalTime.of(13, 25)),
            Commodity(MarketIndexType.COPPER, "COPPERUSDT", LocalTime.of(13, 0), decimals = 3),   // 파운드당 달러라 값이 작다
        )
        private val NY: ZoneId = MarketTimeUtil.US_ZONE
        private val SESSION_OPEN: LocalTime = LocalTime.of(18, 0)    // 거래일 전날
        private val SESSION_CLOSE: LocalTime = LocalTime.of(17, 0)   // 거래일 당일
    }

    /** 지금 시세. 장이 쉬는 중이면 직전 장의 마지막 시세. 조회하지 못한 상품은 뺀다 */
    fun currentQuotes(): List<MarketIndexRes> {
        val now = Instant.now()
        val tradeDate = lastOpenedTradeDate(now)
        return COMMODITIES.mapNotNull { quoteOrNull(it, tradeDate, now) }
    }

    /**
     * 가장 최근에 끝난 장의 마지막 가격과 그 장의 등락 (장전 브리핑용).
     * 여름에는 07:00 KST 가 새 장이 열리는 시각이라 지금 시세를 쓰면 간밤 등락이 사라진다.
     * 브리핑은 하루 한 번만 만들므로 일시 장애 때 한 번 더 조회한다
     */
    fun lastClosedQuote(type: MarketIndexType): MarketIndexRes? {
        val commodity = COMMODITIES.firstOrNull { it.type == type } ?: return null
        val now = Instant.now()
        return quoteOrNull(commodity, lastClosedTradeDate(now), now, retry = true)
    }

    /** 저장해 둔 시세 [res] 가 가장 최근에 끝난 장보다 뒤에 열린 장의 값인지 */
    fun isAfterLastClosedSession(res: MarketIndexRes): Boolean =
        lastOpenedTradeDate(res.updatedAt.atZone(ZoneId.systemDefault()).toInstant()).isAfter(lastClosedTradeDate(Instant.now()))

    /** [tradeDate] 장의 시세. 그 장이 이미 끝났으면 마감 시각 가격 */
    private fun quoteOrNull(commodity: Commodity, tradeDate: LocalDate, now: Instant, retry: Boolean = false): MarketIndexRes? {
        val closeAt = closeAt(tradeDate)
        val price = priceOrNull(commodity, minOf(now, closeAt), "현재가", retry) ?: return null
        val settledAt = ZonedDateTime.of(previousTradeDate(tradeDate), commodity.settleTime, NY).toInstant()
        val change = settlePriceOrNull(commodity, settledAt, retry)?.let { base -> (price - base) to (price / base - 1) * 100 }

        return MarketIndexRes(
            type = commodity.type.name,
            name = commodity.type.displayName,
            price = "%,.${commodity.decimals}f".format(price),
            changeAmount = change?.let { signed(it.first, commodity.decimals) } ?: "-",
            changeRate = change?.let { "${signed(it.second)}%" } ?: "-",
            delayStatus = if (now.isBefore(closeAt)) "실시간" else "장마감",
            updatedAt = LocalDateTime.ofInstant(now, ZoneId.systemDefault()),
            source = SOURCE,
        )
    }

    /** 정산 시각 가격. 지난 시각의 값이라 바뀌지 않으므로 상품마다 마지막으로 받은 것을 기억해 둔다 */
    private fun settlePriceOrNull(commodity: Commodity, settledAt: Instant, retry: Boolean): Double? {
        settlePrices[commodity.type]?.takeIf { it.settledAt == settledAt }?.let { return it.price }
        return priceOrNull(commodity, settledAt, "직전 정산 시각 가격", retry)
            ?.also { settlePrices[commodity.type] = SettlePrice(settledAt, it) }
    }

    private fun priceOrNull(commodity: Commodity, at: Instant, label: String, retry: Boolean): Double? =
        runCatching { binanceFuturesClient.getPriceAt(commodity.symbol, at, retry) }
            .onFailure { log.failure(it) { "[${commodity.type.displayName}] $label 조회 실패" } }
            .getOrNull()

    /** 가장 최근에 열린 장의 거래일. 장은 거래일 전날 18:00(뉴욕)에 열린다 */
    private fun lastOpenedTradeDate(now: Instant): LocalDate {
        val ny = now.atZone(NY)
        val date = if (ny.toLocalTime().isBefore(SESSION_OPEN)) ny.toLocalDate() else ny.toLocalDate().plusDays(1)
        return if (usMarketCalendarService.isUsTradingDay(date)) date else previousTradeDate(date)
    }

    /** 가장 최근에 끝난 장의 거래일 */
    private fun lastClosedTradeDate(now: Instant): LocalDate {
        val opened = lastOpenedTradeDate(now)
        return if (now.isBefore(closeAt(opened))) previousTradeDate(opened) else opened
    }

    private fun previousTradeDate(date: LocalDate): LocalDate =
        generateSequence(date.minusDays(1)) { it.minusDays(1) }.first { usMarketCalendarService.isUsTradingDay(it) }

    private fun closeAt(tradeDate: LocalDate): Instant = ZonedDateTime.of(tradeDate, SESSION_CLOSE, NY).toInstant()

    /** 반올림한 값이 0 이면 부호를 붙이지 않는다 */
    private fun signed(value: Double, decimals: Int = 2): String =
        "%+,.${decimals}f".format(value).let { text -> if (text.none { it in '1'..'9' }) text.drop(1) else text }
}
