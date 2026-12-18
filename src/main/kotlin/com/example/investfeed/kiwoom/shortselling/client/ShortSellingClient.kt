package com.example.investfeed.kiwoom.shortselling.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.kiwoom.annotation.KiwoomToken
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.KiwoomApiException
import com.example.investfeed.kiwoom.exception.ShortSellingException
import com.example.investfeed.kiwoom.shortselling.dto.req.KiwoomStockShortSellingReq
import com.example.investfeed.kiwoom.shortselling.dto.res.KiwoomStockShortSellingRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import kotlin.coroutines.cancellation.CancellationException
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Component
class ShortSellingClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient,
) {
    private val log = KotlinLogging.logger {}
    private final val SHORT_SELLING_URL = "/api/dostk/shsa"

    @KiwoomToken
    suspend fun stockShortSelling(
        req: KiwoomStockShortSellingReq
    ): KiwoomStockShortSellingRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + SHORT_SELLING_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10014")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockShortSellingRes>()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockShortSelling, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw ShortSellingException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: ShortSellingException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockShortSelling" }

            throw ExternalApiFailureException(e)
        }
    }
}