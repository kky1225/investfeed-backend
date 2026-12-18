package com.example.investfeed.kiwoom.order.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.ExternalApiArea
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.kiwoom.annotation.KiwoomMockToken
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.BuyOrderException
import com.example.investfeed.kiwoom.exception.CancelOrderException
import com.example.investfeed.kiwoom.exception.KiwoomApiException
import com.example.investfeed.kiwoom.exception.OrderResultUnknownException
import com.example.investfeed.kiwoom.exception.PendingOrderException
import com.example.investfeed.kiwoom.exception.SellOrderException
import com.example.investfeed.kiwoom.order.dto.req.KiwoomCancelOrderReq
import com.example.investfeed.kiwoom.order.dto.req.KiwoomOrderReq
import com.example.investfeed.kiwoom.order.dto.req.KiwoomPendingOrderReq
import com.example.investfeed.kiwoom.order.dto.res.KiwoomCancelOrderRes
import com.example.investfeed.kiwoom.order.dto.res.KiwoomOrderRes
import com.example.investfeed.kiwoom.order.dto.res.KiwoomPendingOrderRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono

@Service
class KiwoomOrderClient(
    @param:Value("\${kiwoom.mock-url}")
    private val MOCK_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient,
) {
    private val log = KotlinLogging.logger {}

    @KiwoomMockToken
    fun placeBuyOrder(req: KiwoomOrderReq): KiwoomOrderRes {
        val accessToken = authClient.getCurrentAccessTokenMock()
        try {
            val res = kiwoomWebClient.post()
                .uri("$MOCK_URL/api/dostk/ordr")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "kt10000")
                .bodyValue(req)
                .retrieve()
                .onStatus({ it.is4xxClientError }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                // 5xx·302 는 접수 여부를 알 수 없어 주문 내역을 확인하게 한다
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw OrderResultUnknownException() })
                .bodyToMono<KiwoomOrderRes>()
                .block()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM, ExternalApiArea.ORDER) { "api=placeBuyOrder, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw BuyOrderException()
            }
            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: BuyOrderException) {
            throw e
        } catch (e: OrderResultUnknownException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.ORDER) { "api=placeBuyOrder" }
            throw OrderResultUnknownException(e)
        }
    }

    @KiwoomMockToken
    fun placeSellOrder(req: KiwoomOrderReq): KiwoomOrderRes {
        val accessToken = authClient.getCurrentAccessTokenMock()
        try {
            val res = kiwoomWebClient.post()
                .uri("$MOCK_URL/api/dostk/ordr")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "kt10001")
                .bodyValue(req)
                .retrieve()
                .onStatus({ it.is4xxClientError }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                // 5xx·302 는 접수 여부를 알 수 없어 주문 내역을 확인하게 한다
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw OrderResultUnknownException() })
                .bodyToMono<KiwoomOrderRes>()
                .block()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM, ExternalApiArea.ORDER) { "api=placeSellOrder, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw SellOrderException()
            }
            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: SellOrderException) {
            throw e
        } catch (e: OrderResultUnknownException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.ORDER) { "api=placeSellOrder" }
            throw OrderResultUnknownException(e)
        }
    }

    @KiwoomMockToken
    fun cancelOrder(req: KiwoomCancelOrderReq): KiwoomCancelOrderRes {
        val accessToken = authClient.getCurrentAccessTokenMock()
        try {
            val res = kiwoomWebClient.post()
                .uri("$MOCK_URL/api/dostk/ordr")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "kt10003")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono<KiwoomCancelOrderRes>()
                .block()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM, ExternalApiArea.ORDER) { "api=cancelOrder, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw CancelOrderException()
            }
            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: CancelOrderException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.ORDER) { "api=cancelOrder" }
            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomMockToken
    fun pendingOrders(req: KiwoomPendingOrderReq): KiwoomPendingOrderRes {
        val accessToken = authClient.getCurrentAccessTokenMock()
        try {
            val res = kiwoomWebClient.post()
                .uri("$MOCK_URL/api/dostk/acnt")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10075")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono<KiwoomPendingOrderRes>()
                .block()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=pendingOrders, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw PendingOrderException()
            }
            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: PendingOrderException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=pendingOrders" }
            throw ExternalApiFailureException(e)
        }
    }
}