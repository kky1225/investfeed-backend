package com.example.investfeed.kiwoom.investor.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.kiwoom.annotation.KiwoomToken
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.*
import com.example.investfeed.kiwoom.investor.dto.req.KiwoomInvestorTradeDayReq
import com.example.investfeed.kiwoom.investor.dto.req.KiwoomInvestorTradeOrganizeReq
import com.example.investfeed.kiwoom.investor.dto.req.KiwoomInvestorTradeRankListReq
import com.example.investfeed.kiwoom.investor.dto.res.KiwoomInvestorTradeDayRes
import com.example.investfeed.kiwoom.investor.dto.res.InvestorTradeOrganizeRes
import com.example.investfeed.kiwoom.investor.dto.res.InvestorTradeRankListRes
import com.example.investfeed.kiwoom.investor.dto.res.KiwoomGoldInvestorRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import kotlin.coroutines.cancellation.CancellationException
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Service
class InvestorClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient
) {
    private val log = KotlinLogging.logger {}

    @KiwoomToken
    suspend fun investorTradeDay(
        req: KiwoomInvestorTradeDayReq
    ): KiwoomInvestorTradeDayRes? {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/api/dostk/stkinfo")
                .header("Authorization", "Bearer $accessToken")
                .header("api-id", "ka10058")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomInvestorTradeDayRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=investorTradeDay, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw InvestorTradeDayException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: InvestorTradeDayException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=investorTradeDay" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun investorTradeOrganize(
        req: KiwoomInvestorTradeOrganizeReq
    ): InvestorTradeOrganizeRes? {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/api/dostk/stkinfo")
                .header("Authorization", "Bearer $accessToken")
                .header("api-id", "ka10061")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<InvestorTradeOrganizeRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=investorTradeOrganize, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw InvestorTradeOrganizeException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: InvestorTradeOrganizeException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=investorTradeOrganize" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun investorTradeRankList(
        req: KiwoomInvestorTradeRankListReq
    ): InvestorTradeRankListRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/api/dostk/frgnistt")
                .header("Authorization", "Bearer $accessToken")
                .header("api-id", "ka10131")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<InvestorTradeRankListRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=investorTradeRankList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw InvestorTradeRankListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: InvestorTradeRankListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=investorTradeRankList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun goldInvestor(): KiwoomGoldInvestorRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/api/dostk/frgnistt")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka52301")
                .bodyValue("{}")
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomGoldInvestorRes>()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=goldInvestor, return_code=${res?.return_code}, return_msg=${res?.return_msg}" }
                throw GoldInvestorException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: GoldInvestorException) {
            throw e;
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=goldInvestor" }

            throw ExternalApiFailureException(e)
        }
    }
}