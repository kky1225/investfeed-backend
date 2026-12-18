package com.example.investfeed.feargreed.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.feargreed.dto.res.FearGreedApiRes
import com.example.investfeed.feargreed.exception.FearGreedApiException
import com.example.investfeed.feargreed.exception.FearGreedResponseException
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono

@Service
class FearGreedClient(
    @Qualifier("fearGreedWebClient")
    private val fearGreedWebClient: WebClient,
) {
    private val log = KotlinLogging.logger {}

    fun getFearGreedIndex(limit: Int = 30): FearGreedApiRes {
        try {
            val res = fearGreedWebClient.get()
                .uri { it.path("/fng/").queryParam("limit", limit).build() }
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.FEAR_GREED); throw FearGreedApiException() })
                .bodyToMono<FearGreedApiRes>()
                .block()

            if (res?.data == null) {
                log.apiResponseError(ApiProvider.FEAR_GREED) { "api=getFearGreedIndex, limit=$limit" }
                throw FearGreedResponseException()
            }

            return res
        } catch (e: FearGreedApiException) {
            throw e
        } catch (e: FearGreedResponseException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.FEAR_GREED) { "api=getFearGreedIndex, limit=$limit" }

            throw ExternalApiFailureException(e)
        }
    }
}
