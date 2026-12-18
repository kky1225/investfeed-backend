package com.example.investfeed.toss.holding.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.toss.annotation.TossToken
import com.example.investfeed.toss.auth.service.TossAuthClient
import com.example.investfeed.toss.exception.TossApiException
import com.example.investfeed.toss.exception.TossHoldingListException
import com.example.investfeed.toss.holding.dto.res.TossHoldingRes
import com.example.investfeed.toss.holding.dto.res.TossHoldingResult
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import kotlin.coroutines.cancellation.CancellationException
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Service
class TossHoldingClient(
    @param:Value("\${toss.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("tossWebClient")
    private val tossWebClient: WebClient,
    private val tossAuthClient: TossAuthClient,
) {
    private val log = KotlinLogging.logger {}

    @TossToken
    suspend fun getHoldings(accountSeq: Long): TossHoldingResult? {
        val accessToken = tossAuthClient.getCurrentAccessToken()

        try {
            val res = tossWebClient.get()
                .uri("$DEFAULT_URL/api/v1/holdings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("X-Tossinvest-Account", accountSeq.toString())
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.TOSS); throw TossApiException() })
                .awaitBodyOrNull<TossHoldingRes>()

            return res?.result ?: run {
                log.apiResponseError(ApiProvider.TOSS) { "api=getHoldings" }
                throw TossHoldingListException()
            }
        } catch (e: TossApiException) {
            throw e
        } catch (e: TossHoldingListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.TOSS) { "api=getHoldings" }
            throw ExternalApiFailureException(e)
        }
    }
}
