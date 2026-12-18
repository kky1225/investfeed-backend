package com.example.investfeed.toss.exchangerate.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.toss.annotation.TossToken
import com.example.investfeed.toss.auth.service.TossAuthClient
import com.example.investfeed.toss.exception.TossApiException
import com.example.investfeed.toss.exception.TossExchangeRateException
import com.example.investfeed.toss.exchangerate.dto.res.TossExchangeRateRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import kotlin.coroutines.cancellation.CancellationException
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Service
class TossExchangeRateClient(
    @param:Value("\${toss.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("tossWebClient")
    private val tossWebClient: WebClient,
    private val tossAuthClient: TossAuthClient,
) {
    private val log = KotlinLogging.logger {}

    @TossToken
    suspend fun getRate(baseCurrency: String, quoteCurrency: String): TossExchangeRateRes? {
        val accessToken = tossAuthClient.getCurrentAccessToken()

        try {
            val res = tossWebClient.get()
                .uri("$DEFAULT_URL/api/v1/exchange-rate?baseCurrency=$baseCurrency&quoteCurrency=$quoteCurrency")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.TOSS); throw TossApiException() })
                .awaitBodyOrNull<TossExchangeRateRes>()

            if (res?.result == null) {
                log.apiResponseError(ApiProvider.TOSS) { "api=getRate, base=$baseCurrency, quote=$quoteCurrency" }
                throw TossExchangeRateException()
            }
            return res
        } catch (e: TossApiException) {
            throw e
        } catch (e: TossExchangeRateException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.TOSS) { "api=getRate, base=$baseCurrency, quote=$quoteCurrency" }
            throw ExternalApiFailureException(e)
        }
    }
}
