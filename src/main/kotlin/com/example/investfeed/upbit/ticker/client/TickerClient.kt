package com.example.investfeed.upbit.ticker.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.exception.InvestFeedException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.upbit.exception.UpbitApiException
import com.example.investfeed.upbit.ticker.dto.res.UpbitTickerRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.ParameterizedTypeReference
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient

@Service
class TickerClient(
    @Qualifier("upbitWebClient")
    private val upbitWebClient: WebClient,
) {
    private val log = KotlinLogging.logger {}

    fun getTickers(markets: String): List<UpbitTickerRes> {
        try {
            val res = upbitWebClient.get()
                .uri("/v1/ticker?markets=$markets")
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.UPBIT); throw UpbitApiException() })
                .bodyToMono(object : ParameterizedTypeReference<List<UpbitTickerRes>>() {})
                .block()

            return res ?: run {
                log.apiResponseError(ApiProvider.UPBIT) { "api=getTickers, 본문 없음, markets=$markets" }
                throw UpbitApiException()
            }
        } catch (e: InvestFeedException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.UPBIT) { "api=getTickers, markets=$markets" }
            throw ExternalApiFailureException(e)
        }
    }

    /**
     * 원화 마켓 전체 시세 (마켓 코드 → 시세). 맵에 없는 코인은 원화 시세가 없는 코인이다.
     * getTickers 는 상장폐지된 마켓이 하나만 섞여도 404 로 전체가 거절되므로, 보유·관심·목표가처럼 저장해 둔 코인은 이걸로 조회한다.
     */
    fun getKrwTickers(): Map<String, UpbitTickerRes> = getAllTickers("KRW")

    /** BTC·USDT 마켓 전체 시세 (BTC-XXX, USDT-XXX → 시세). 원화 마켓에 없는 코인의 가격을 추산할 때 쓴다 */
    fun getCoinMarketTickers(): Map<String, UpbitTickerRes> = getAllTickers("BTC,USDT")

    private fun getAllTickers(quoteCurrencies: String): Map<String, UpbitTickerRes> {
        try {
            val res = upbitWebClient.get()
                .uri("/v1/ticker/all?quote_currencies=$quoteCurrencies")
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.UPBIT); throw UpbitApiException() })
                .bodyToMono(object : ParameterizedTypeReference<List<UpbitTickerRes>>() {})
                .block()

            // 전체 시세가 비는 일은 없다. 빈 목록으로 넘기면 모든 코인이 시세 없는 코인으로 보인다
            if (res.isNullOrEmpty()) {
                log.apiResponseError(ApiProvider.UPBIT) { "api=getAllTickers, 시세 없음, quoteCurrencies=$quoteCurrencies" }
                throw UpbitApiException()
            }
            return res.mapNotNull { t -> t.market?.let { it to t } }.toMap()
        } catch (e: InvestFeedException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.UPBIT) { "api=getAllTickers, quoteCurrencies=$quoteCurrencies" }
            throw ExternalApiFailureException(e)
        }
    }
}
