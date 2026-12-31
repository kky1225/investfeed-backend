package com.example.investfeed.domain.crypto.service

import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.domain.crypto.dto.req.CryptoCandleReq
import com.example.investfeed.domain.crypto.dto.req.CryptoChartType
import com.example.investfeed.domain.crypto.dto.req.CryptoDetailReq
import com.example.investfeed.domain.crypto.dto.res.*
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.feargreed.client.FearGreedClient
import com.example.investfeed.upbit.candle.client.CandleClient
import com.example.investfeed.upbit.config.CryptoType
import com.example.investfeed.upbit.exception.UpbitApiException
import com.example.investfeed.upbit.market.client.MarketClient
import com.example.investfeed.upbit.ticker.client.TickerClient
import com.example.investfeed.upbit.websocket.client.CryptoStreamClient
import mu.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Service
class CryptoService(
    private val tickerClient: TickerClient,
    private val candleClient: CandleClient,
    private val fearGreedClient: FearGreedClient,
    private val cryptoStreamClient: CryptoStreamClient,
    private val marketClient: MarketClient,
    private val coinQuoteService: CoinQuoteService,
) {
    private val log = KotlinLogging.logger {}

    fun streamCryptos(markets: List<String>) {
        cryptoStreamClient.cryptoListStream(markets)
    }

    fun listCryptos(): CryptoListRes {
        val cryptoTypes = CryptoType.entries
        val markets = cryptoTypes.joinToString(",") { it.market }

        val tickers = tickerClient.getTickers(markets)

        val cryptoList = cryptoTypes.map { cryptoType ->
            val ticker = tickers.find { it.market == cryptoType.market }

            // 3분봉 480개 = 24시간 (API 최대 200개씩 페이징)
            val allCandles = mutableListOf<CryptoChartMinute>()
            var to: String? = null
            val totalNeeded = 480

            while (allCandles.size < totalNeeded) {
                val remaining = totalNeeded - allCandles.size
                val fetchCount = minOf(remaining, 200)

                val candles = candleClient.getCandlesMinutes(
                    unit = 3,
                    market = cryptoType.market,
                    count = fetchCount,
                    to = to,
                )

                if (candles.isEmpty()) break

                allCandles.addAll(candles.map {
                    CryptoChartMinute(
                        tradePrice = it.trade_price,
                        candleDateTimeKst = it.candle_date_time_kst,
                        openingPrice = it.opening_price,
                        highPrice = it.high_price,
                        lowPrice = it.low_price,
                    )
                })

                // Upbit API의 to 파라미터는 UTC 시간을 기대하므로 candle_date_time_utc 사용
                to = candles.last().candle_date_time_utc
            }

            val chartMinuteList = allCandles.reversed()

            CryptoListItem(
                market = cryptoType.market,
                koreanName = cryptoType.koreanName,
                englishName = cryptoType.englishName,
                tradePrice = ticker?.trade_price,
                change = ticker?.change,
                changeRate = ticker?.change_rate,
                changePrice = ticker?.change_price,
                signedChangeRate = ticker?.signed_change_rate,
                signedChangePrice = ticker?.signed_change_price,
                accTradePrice24h = ticker?.acc_trade_price_24h,
                accTradeVolume24h = ticker?.acc_trade_volume_24h,
                highest52WeekPrice = ticker?.highest_52_week_price,
                highest52WeekDate = ticker?.highest_52_week_date,
                lowest52WeekPrice = ticker?.lowest_52_week_price,
                lowest52WeekDate = ticker?.lowest_52_week_date,
                tradeDateTimeKst = "${ticker?.trade_date_kst} ${ticker?.trade_time_kst}",
                chartMinuteList = chartMinuteList,
            )
        }

        val fearGreed = fearGreedIndex()

        return CryptoListRes(cryptoList = cryptoList, fearGreed = fearGreed)
    }

    /**
     * 코인 상세. 원화 마켓에 없는 코인은 BTC·USDT 마켓을 찾아 그 화폐 가격 그대로 준다 (응답의 market 이 실제로 조회한 마켓).
     * 어느 마켓에도 없는 코인은 가격 없이 돌려준다.
     */
    fun getCrypto(market: String, req: CryptoDetailReq): CryptoDetailRes {
        if (CryptoType.entries.any { it.market == market }) return getMarketDetail(market, req)

        val found = coinQuoteService.findMarket(market)
            ?: return CryptoDetailRes(CryptoDetailInfo(market = market, koreanName = market.substringAfter('-')), emptyList())
        return getMarketDetail(found.market, req)
    }

    /** 원화 마켓만 보여 주는 화면(멀티 화면)용 코인 상세 */
    fun getKrwCrypto(market: String, req: CryptoDetailReq): CryptoDetailRes {
        require(market.startsWith("KRW-")) { "Invalid market: $market" }
        return getMarketDetail(market, req)
    }

    private fun getMarketDetail(market: String, req: CryptoDetailReq): CryptoDetailRes {
        val cryptoType = CryptoType.entries.find { it.market == market }
        val koreanName: String
        val englishName: String

        if (cryptoType != null) {
            koreanName = cryptoType.koreanName
            englishName = cryptoType.englishName
        } else {
            val marketInfo = marketClient.getMarketAll().find { it.market == market }
                ?: throw IllegalArgumentException("Invalid market: ${market}")
            koreanName = marketInfo.korean_name
            englishName = marketInfo.english_name
        }

        // BTC·USDT 마켓은 원화 추산에 쓸 그 화폐의 원화 가격도 함께 조회한다
        val rateMarket = market.substringBefore('-').takeIf { it != "KRW" }?.let { "KRW-$it" }
        val tickers = tickerClient.getTickers(listOfNotNull(market, rateMarket).joinToString(","))
        // 가격 없이 돌려주면 화면이 어느 마켓에도 없는 코인으로 안내하므로 실패로 처리한다
        val ticker = tickers.find { it.market == market && it.trade_price != null } ?: run {
            log.apiResponseError(ApiProvider.UPBIT) { "api=getTickers, 시세 없음, market=$market" }
            throw UpbitApiException()
        }

        val chartList: List<CryptoChart> = when (req.chartType) {
            CryptoChartType.MINUTE_1,
            CryptoChartType.MINUTE_3,
            CryptoChartType.MINUTE_5,
            CryptoChartType.MINUTE_10,
            CryptoChartType.MINUTE_30 -> {
                val unit = req.chartType.unit!!
                val totalNeeded = when (req.chartType) {
                    CryptoChartType.MINUTE_1 -> 200   // 약 3.3시간
                    CryptoChartType.MINUTE_3 -> 480   // 24시간
                    CryptoChartType.MINUTE_5 -> 288   // 24시간
                    CryptoChartType.MINUTE_10 -> 144  // 24시간
                    CryptoChartType.MINUTE_30 -> 48   // 24시간
                    else -> 200
                }
                fetchMinuteCandles(unit, market, totalNeeded)
            }

            CryptoChartType.DAY -> {
                val allCandles = mutableListOf<com.example.investfeed.upbit.candle.dto.res.UpbitCandleDayRes>()
                var to: String? = null
                repeat(5) {
                    val batch = candleClient.getCandlesDays(market = market, count = 200, to = to)
                    if (batch.isEmpty()) return@repeat
                    allCandles.addAll(batch)
                    to = batch.last().candle_date_time_utc
                }
                allCandles.reversed().map {
                    CryptoChart(
                        dt = it.candle_date_time_kst,
                        tradePrice = it.trade_price,
                        openingPrice = it.opening_price,
                        highPrice = it.high_price,
                        lowPrice = it.low_price,
                        candleAccTradeVolume = it.candle_acc_trade_volume,
                        candleAccTradePrice = it.candle_acc_trade_price,
                    )
                }
            }

            CryptoChartType.WEEK -> {
                val allCandles = mutableListOf<com.example.investfeed.upbit.candle.dto.res.UpbitCandleWeekMonthRes>()
                var to: String? = null
                repeat(3) {
                    val batch = candleClient.getCandlesWeeks(market = market, count = 200, to = to)
                    if (batch.isEmpty()) return@repeat
                    allCandles.addAll(batch)
                    to = batch.last().candle_date_time_utc
                }
                allCandles.reversed().map {
                    CryptoChart(
                        dt = it.candle_date_time_kst,
                        tradePrice = it.trade_price,
                        openingPrice = it.opening_price,
                        highPrice = it.high_price,
                        lowPrice = it.low_price,
                        candleAccTradeVolume = it.candle_acc_trade_volume,
                        candleAccTradePrice = it.candle_acc_trade_price,
                    )
                }
            }

            CryptoChartType.MONTH -> {
                val first = candleClient.getCandlesMonths(market = market, count = 200)
                val oldestTime = first.lastOrNull()?.candle_date_time_utc
                val second = if (oldestTime != null) candleClient.getCandlesMonths(market = market, count = 200, to = oldestTime) else emptyList()
                (second + first).reversed().map {
                    CryptoChart(
                        dt = it.candle_date_time_kst,
                        tradePrice = it.trade_price,
                        openingPrice = it.opening_price,
                        highPrice = it.high_price,
                        lowPrice = it.low_price,
                        candleAccTradeVolume = it.candle_acc_trade_volume,
                        candleAccTradePrice = it.candle_acc_trade_price,
                    )
                }
            }

            CryptoChartType.YEAR -> {
                candleClient.getCandlesYears(market = market, count = 200).reversed().map {
                    CryptoChart(
                        dt = it.candle_date_time_kst,
                        tradePrice = it.trade_price,
                        openingPrice = it.opening_price,
                        highPrice = it.high_price,
                        lowPrice = it.low_price,
                        candleAccTradeVolume = it.candle_acc_trade_volume,
                        candleAccTradePrice = it.candle_acc_trade_price,
                    )
                }
            }
        }

        val cryptoInfo = CryptoDetailInfo(
            market = market,
            koreanName = koreanName,
            englishName = englishName,
            tradePrice = ticker.trade_price,
            openingPrice = ticker.opening_price,
            highPrice = ticker.high_price,
            lowPrice = ticker.low_price,
            prevClosingPrice = ticker.prev_closing_price,
            change = ticker.change,
            signedChangeRate = ticker.signed_change_rate,
            signedChangePrice = ticker.signed_change_price,
            accTradePrice24h = ticker.acc_trade_price_24h,
            accTradeVolume24h = ticker.acc_trade_volume_24h,
            highest52WeekPrice = ticker.highest_52_week_price,
            highest52WeekDate = ticker.highest_52_week_date,
            lowest52WeekPrice = ticker.lowest_52_week_price,
            lowest52WeekDate = ticker.lowest_52_week_date,
            tradeDateTimeKst = "${ticker.trade_date_kst} ${ticker.trade_time_kst}",
            krwRate = tickers.find { it.market == rateMarket }?.trade_price,
        )

        return CryptoDetailRes(
            cryptoInfo = cryptoInfo,
            chartList = chartList,
        )
    }

    fun fearGreedIndex(): FearGreedRes {
        val apiRes = fearGreedClient.getFearGreedIndex(limit = 30)
        val dateFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd").withZone(ZoneId.of("Asia/Seoul"))

        val items = apiRes.data?.map { data ->
            FearGreedItem(
                value = data.value?.toIntOrNull() ?: 0,
                classification = data.value_classification ?: "",
                date = data.timestamp?.toLongOrNull()?.let {
                    dateFormatter.format(Instant.ofEpochSecond(it))
                } ?: "",
            )
        } ?: emptyList()

        return FearGreedRes(
            current = items.firstOrNull() ?: FearGreedItem(),
            history = items,
        )
    }

    /**
     * 코인 검색. 원화 마켓에 없는 코인도 찾는다. 이름·기호가 정확히 같은 코인, 원화 마켓 코인, 나머지 순.
     * "BTC" 로 BTC 마켓 코인이 모두 걸리지 않게, 마켓 코드는 "KRW-BTC" 처럼 코드로 입력했을 때만 견준다.
     */
    fun searchCryptos(keyword: String): List<CryptoSearchItem> {
        val byCode = '-' in keyword
        return coinQuoteService.listTradeMarkets()
            .mapNotNull { info ->
                val symbol = info.market.substringAfter('-')
                val names = listOf(symbol, info.korean_name, info.english_name, info.market)
                val searched = if (byCode) names else names - info.market
                if (searched.none { it.contains(keyword, ignoreCase = true) }) return@mapNotNull null

                val exact = names.any { it.equals(keyword, ignoreCase = true) }
                exact to CryptoSearchItem(
                    market = "KRW-$symbol",
                    tradeMarket = info.market,
                    koreanName = info.korean_name,
                    englishName = info.english_name,
                )
            }
            .sortedByDescending { (exact, _) -> exact }
            .take(20)
            .map { (_, item) -> item }
    }

    /**
     * 차트의 과거 구간 한 페이지(업비트 1회 최대 200개). cursor 는 앞선 페이지에서 가장 오래된 캔들의 UTC 시각이고,
     * 업비트는 그 시각보다 앞선 캔들을 준다. cursor 가 없으면 가장 최근 구간이다.
     */
    fun getCryptoCandles(market: String, req: CryptoCandleReq): CryptoCandleRes {
        val to = req.cursor?.takeIf { it.isNotBlank() }
        require(MARKET_PATTERN.matches(market) && (to == null || CURSOR_PATTERN.matches(to))) { "차트 조회 값을 확인해주세요." }

        // 최신→과거 순. 캔들마다 UTC 시각과 화면에 줄 값을 함께 둔다
        val rows: List<Pair<String?, CryptoChart>> = when (req.chartType) {
            CryptoChartType.DAY -> candleClient.getCandlesDays(market = market, count = CANDLE_PAGE_SIZE, to = to).map {
                it.candle_date_time_utc to CryptoChart(
                    dt = it.candle_date_time_kst, tradePrice = it.trade_price, openingPrice = it.opening_price,
                    highPrice = it.high_price, lowPrice = it.low_price,
                    candleAccTradeVolume = it.candle_acc_trade_volume, candleAccTradePrice = it.candle_acc_trade_price,
                )
            }

            CryptoChartType.WEEK, CryptoChartType.MONTH, CryptoChartType.YEAR -> when (req.chartType) {
                CryptoChartType.WEEK -> candleClient.getCandlesWeeks(market = market, count = CANDLE_PAGE_SIZE, to = to)
                CryptoChartType.MONTH -> candleClient.getCandlesMonths(market = market, count = CANDLE_PAGE_SIZE, to = to)
                else -> candleClient.getCandlesYears(market = market, count = CANDLE_PAGE_SIZE, to = to)
            }.map {
                it.candle_date_time_utc to CryptoChart(
                    dt = it.candle_date_time_kst, tradePrice = it.trade_price, openingPrice = it.opening_price,
                    highPrice = it.high_price, lowPrice = it.low_price,
                    candleAccTradeVolume = it.candle_acc_trade_volume, candleAccTradePrice = it.candle_acc_trade_price,
                )
            }

            else -> candleClient.getCandlesMinutes(
                unit = req.chartType.unit ?: 1, market = market, count = CANDLE_PAGE_SIZE, to = to,
            ).map {
                it.candle_date_time_utc to CryptoChart(
                    dt = it.candle_date_time_kst, tradePrice = it.trade_price, openingPrice = it.opening_price,
                    highPrice = it.high_price, lowPrice = it.low_price,
                    candleAccTradeVolume = it.candle_acc_trade_volume, candleAccTradePrice = it.candle_acc_trade_price,
                )
            }
        }

        return CryptoCandleRes(
            candles = rows.map { it.second }.reversed(),
            // 꽉 채워 오지 않았으면 그 앞은 없다
            nextCursor = rows.lastOrNull()?.first?.takeIf { rows.size >= CANDLE_PAGE_SIZE },
        )
    }

    private fun fetchMinuteCandles(unit: Int, market: String, totalNeeded: Int): List<CryptoChart> {
        val allCandles = mutableListOf<CryptoChart>()
        var to: String? = null

        while (allCandles.size < totalNeeded) {
            val remaining = totalNeeded - allCandles.size
            val fetchCount = minOf(remaining, 200)

            val candles = candleClient.getCandlesMinutes(
                unit = unit,
                market = market,
                count = fetchCount,
                to = to,
            )

            if (candles.isEmpty()) break

            allCandles.addAll(candles.map {
                CryptoChart(
                    dt = it.candle_date_time_kst,
                    tradePrice = it.trade_price,
                    openingPrice = it.opening_price,
                    highPrice = it.high_price,
                    lowPrice = it.low_price,
                    candleAccTradeVolume = it.candle_acc_trade_volume,
                    candleAccTradePrice = it.candle_acc_trade_price,
                )
            })

            to = candles.last().candle_date_time_utc
        }

        return allCandles.reversed()
    }

    fun listCryptoRanks(): List<CryptoRankItem> {
        val tickers = tickerClient.getKrwTickers()

        // 마켓 목록은 1시간 캐시라, 그사이 상장폐지돼 시세가 없는 코인은 뺀다
        return marketClient.getKrwMarkets().mapNotNull { marketInfo ->
            val ticker = tickers[marketInfo.market] ?: return@mapNotNull null

            CryptoRankItem(
                market = marketInfo.market,
                koreanName = marketInfo.korean_name,
                englishName = marketInfo.english_name,
                tradePrice = ticker.trade_price ?: 0.0,
                signedChangePrice = ticker.signed_change_price ?: 0.0,
                signedChangeRate = ticker.signed_change_rate ?: 0.0,
                change = ticker.change ?: "EVEN",
                accTradePrice24h = ticker.acc_trade_price_24h ?: 0.0,
                accTradeVolume24h = ticker.acc_trade_volume_24h ?: 0.0,
                highPrice = ticker.high_price ?: 0.0,
                lowPrice = ticker.low_price ?: 0.0,
                prevClosingPrice = ticker.prev_closing_price ?: 0.0,
                warning = marketInfo.market_event?.warning ?: false,
            )
        }.sortedByDescending { it.accTradePrice24h }
    }

    fun streamCryptoRanks() {
        val krwMarkets = marketClient.getKrwMarkets()
        val markets = krwMarkets.map { it.market }
        cryptoStreamClient.cryptoListStream(markets)
    }

    companion object {
        private const val CANDLE_PAGE_SIZE = 200    // 업비트가 한 번에 주는 캔들의 최대 개수
        // 주소에 그대로 붙여 보내는 값이라 모양을 확인한다
        private val MARKET_PATTERN = Regex("^[A-Z0-9]{2,6}-[A-Z0-9]{1,20}$")                // KRW-BTC
        private val CURSOR_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}$")   // 2026-11-18T00:00:00
    }
}
