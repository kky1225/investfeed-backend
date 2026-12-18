package com.example.investfeed.kiwoom.holding.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.kiwoom.annotation.KiwoomToken
import com.example.investfeed.kiwoom.holding.dto.req.KiwoomDepositReq
import com.example.investfeed.kiwoom.holding.dto.req.KiwoomHoldingReq
import com.example.investfeed.kiwoom.holding.dto.res.KiwoomDepositRes
import com.example.investfeed.kiwoom.holding.dto.res.KiwoomHoldingRes
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.DepositException
import com.example.investfeed.kiwoom.exception.HoldingListException
import com.example.investfeed.kiwoom.exception.KiwoomApiException
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import kotlin.coroutines.cancellation.CancellationException
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Service
class HoldingClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient,
) {
    private val log = KotlinLogging.logger {}

    @KiwoomToken
    suspend fun holdingList(
        req: KiwoomHoldingReq
    ): KiwoomHoldingRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/api/dostk/acnt")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "kt00018")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomHoldingRes>()

            if (res == null || res.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=holdingList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw HoldingListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: HoldingListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=holdingList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun deposit(
        req: KiwoomDepositReq
    ): KiwoomDepositRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/api/dostk/acnt")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "kt00001")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomDepositRes>()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=deposit, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw DepositException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: DepositException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=deposit" }

            throw ExternalApiFailureException(e)
        }
    }
}
