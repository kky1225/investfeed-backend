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
}
