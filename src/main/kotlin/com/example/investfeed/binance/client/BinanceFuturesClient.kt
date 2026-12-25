package com.example.investfeed.binance.client

import com.example.investfeed.binance.exception.BinanceApiException
import com.example.investfeed.binance.exception.BinanceResponseException
import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.global.ratelimit.BinanceRetryFilter
import com.fasterxml.jackson.databind.JsonNode
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
import java.time.Duration
import java.time.Instant

@Service
class BinanceFuturesClient(
    @Qualifier("binanceFuturesWebClient")
    private val binanceFuturesWebClient: WebClient,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        // 1분봉 배열의 항목 순서: [시작 시각, 시가, 고가, 저가, 종가, ...]
        private const val OPEN_TIME = 0
        private const val CLOSE = 4
        private val MAX_CANDLE_AGE = Duration.ofMinutes(10)
    }

    /**
     * [at] 시점의 가격 (그 직전 1분봉의 종가, 현재 시각을 넘기면 현재가).
     * 거래가 멈춰 [at] 보다 [MAX_CANDLE_AGE] 넘게 오래된 봉이 오면 그 시점 가격이 아니므로 실패로 본다
     * [retry]: 일시 장애 때 한 번 더 부른다 (하루 한 번만 만드는 브리핑용, BinanceRetryFilter 가 처리)
     */
    fun getPriceAt(symbol: String, at: Instant, retry: Boolean = false): Double {
        try {
            val candle = binanceFuturesWebClient.get()
                .uri {
                    it.path("/fapi/v1/klines")
                        .queryParam("symbol", symbol)
                        .queryParam("interval", "1m")
                        .queryParam("endTime", at.toEpochMilli() - 1)   // endTime 은 그 시각에 시작한 봉도 포함한다
                        .queryParam("limit", 1)
                        .build()
                }
                .attribute(BinanceRetryFilter.RETRY_ATTR, retry)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.BINANCE); throw BinanceApiException() })
                .bodyToMono<JsonNode>()
                .block()
                ?.lastOrNull()

            val openTime = candle?.get(OPEN_TIME)?.asLong()?.let(Instant::ofEpochMilli)
            val close = candle?.get(CLOSE)?.asText()?.toDoubleOrNull()?.takeIf { it > 0 }
            if (openTime == null || close == null || openTime.isBefore(at.minus(MAX_CANDLE_AGE))) {
                log.apiResponseError(ApiProvider.BINANCE) { "api=klines, symbol=$symbol, at=$at, candle=$candle" }
                throw BinanceResponseException()
            }

            return close
        } catch (e: BinanceApiException) {
            throw e
        } catch (e: BinanceResponseException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.BINANCE) { "api=klines, symbol=$symbol, at=$at" }

            throw ExternalApiFailureException(e)
        }
    }
}
