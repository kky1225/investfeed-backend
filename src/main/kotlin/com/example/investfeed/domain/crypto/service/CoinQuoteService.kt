package com.example.investfeed.domain.crypto.service

import com.example.investfeed.upbit.market.client.MarketClient
import com.example.investfeed.upbit.market.dto.res.UpbitMarketRes
import com.example.investfeed.upbit.ticker.client.TickerClient
import com.example.investfeed.upbit.ticker.dto.res.UpbitTickerRes
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** 코인의 원화 시세. estimated 면 BTC·USDT 마켓의 마지막 거래가를 원화로 환산한 추산값이다 */
data class CoinQuote(
    val price: Double,
    val prevClose: Double?,         // 전일 종가
    val changeRate: Double?,        // 전일 대비 비율 (0.01 = 1%)
    val change: String?,            // RISE, EVEN, FALL
    val estimated: Boolean = false,
    val tradedAt: Long? = null,     // 마지막 거래 시각(epoch ms). 추산일 때만 값 존재
)

class CoinQuotes(
    private val quotes: Map<String, CoinQuote>,
    private val krwTickers: Map<String, UpbitTickerRes>,
) {
    /** 원화 마켓 코드(KRW-XXX)로 찾는다. null 이면 시세 없는 코인 */
    operator fun get(market: String): CoinQuote? = quotes[market]

    /** 화폐(BTC·USDT) 1개의 원화 가격 */
    fun krwRate(currency: String): Double? = krwTickers["KRW-$currency"]?.trade_price?.takeIf { it > 0 }
}

/** 저장해 둔 코인(보유·관심)의 원화 시세. 원화 마켓에 없는 코인은 BTC·USDT 마켓 가격으로 추산한다 */
@Service
class CoinQuoteService(
    private val tickerClient: TickerClient,
    private val marketClient: MarketClient,
) {
    companion object {
        // 양쪽에 다 있으면 BTC 마켓을 쓴다
        val ESTIMATE_CURRENCIES = listOf("BTC", "USDT")
        private val TRADE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd")

        /** 오늘 거래가 있었는지. 없으면 전일 종가·고가·저가·등락률이 마지막 거래일 값으로 온다 (업비트 하루는 UTC 기준) */
        fun isTradedToday(ticker: UpbitTickerRes): Boolean = ticker.trade_date == LocalDate.now(ZoneOffset.UTC).format(TRADE_DATE)
    }

    /** 업비트에서 거래되는 모든 코인을 실제로 거래되는 마켓 하나씩으로. 원화 마켓이 있으면 원화, 없으면 BTC·USDT 순이고 목록도 이 순서다 */
    fun listTradeMarkets(): List<UpbitMarketRes> {
        val byCurrency = marketClient.getMarketAll().groupBy { it.market.substringBefore('-') }
        return (listOf("KRW") + ESTIMATE_CURRENCIES).flatMap { byCurrency[it].orEmpty() }
            .distinctBy { it.market.substringAfter('-') }
    }

    /** 저장된 코드(KRW-XXX)의 코인이 실제로 거래되는 마켓. 어느 마켓에도 없으면 null */
    fun findMarket(market: String): UpbitMarketRes? {
        val coin = market.substringAfter('-')
        return listTradeMarkets().find { it.market.substringAfter('-') == coin }
    }

    /** estimate=false 면 원화 마켓에 없는 코인은 시세 없는 코인이 된다 */
    fun getQuotes(markets: Collection<String>, estimate: Boolean): CoinQuotes {
        val krwTickers = tickerClient.getKrwTickers()
        val missing = markets.filter { krwTickers[it]?.trade_price == null }
        val coinTickers = if (estimate && missing.isNotEmpty()) tickerClient.getCoinMarketTickers() else emptyMap()

        val quotes = markets.mapNotNull { market ->
            val quote = krwTickers[market]?.let { toKrwQuote(it) }
                ?: estimate(market.substringAfter('-'), coinTickers, krwTickers)
            quote?.let { market to it }
        }.toMap()
        return CoinQuotes(quotes, krwTickers)
    }

    private fun toKrwQuote(ticker: UpbitTickerRes): CoinQuote? =
        ticker.trade_price?.let { CoinQuote(it, ticker.prev_closing_price, ticker.signed_change_rate, ticker.change) }

    private fun estimate(
        coin: String,
        coinTickers: Map<String, UpbitTickerRes>,
        krwTickers: Map<String, UpbitTickerRes>,
    ): CoinQuote? = ESTIMATE_CURRENCIES.firstNotNullOfOrNull { currency ->
        val ticker = coinTickers["$currency-$coin"]
        val rate = krwTickers["KRW-$currency"]
        val price = ticker?.trade_price?.let { p -> rate?.trade_price?.let { p * it } } ?: return@firstNotNullOfOrNull null

        // 오늘 거래가 없으면 어제 종가는 마지막 거래가와 같다
        val prevCoinPrice = if (isTradedToday(ticker)) ticker.prev_closing_price else ticker.trade_price
        val prevClose = prevCoinPrice?.let { p -> rate?.prev_closing_price?.let { p * it } }?.takeIf { it > 0 }
        val changeRate = prevClose?.let { price / it - 1 }

        CoinQuote(
            price = price,
            prevClose = prevClose,
            changeRate = changeRate,
            change = changeRate?.let { if (it > 0) "RISE" else if (it < 0) "FALL" else "EVEN" },
            estimated = true,
            tradedAt = ticker.trade_timestamp,
        )
    }
}
