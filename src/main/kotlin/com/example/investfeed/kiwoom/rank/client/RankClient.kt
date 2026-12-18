package com.example.investfeed.kiwoom.rank.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.kiwoom.annotation.KiwoomToken
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.*
import com.example.investfeed.kiwoom.rank.dto.req.*
import com.example.investfeed.kiwoom.rank.dto.res.*
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.toEntity

@Component
class RankClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient,
) {
    private val log = KotlinLogging.logger {}
    private final val RANK_URL = "/api/dostk/rkinfo"

    @KiwoomToken
    fun stockTradeValueList(
        req: KiwoomStockTradeValueListReq
    ): KiwoomStockTradeValueListRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + RANK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10032")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono(KiwoomStockTradeValueListRes::class.java)
                .block()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockTradeValueList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockTradeValueListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockTradeValueListException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockTradeValueList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    fun stockTradeVolumeList(
        req: KiwoomStockTradeVolumeListReq
    ): KiwoomStockTradeVolumeListRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + RANK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10030")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono(KiwoomStockTradeVolumeListRes::class.java)
                .block()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockTradeVolumeList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockTradeVolumeListException()
            }

            return res
        }catch(e: KiwoomApiException){
            throw e
        }catch(e: StockTradeVolumeListException){
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockTradeVolumeList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    fun stockSurgeTradeVolumeList(
        req: KiwoomSurgeTradeVolumeListReq
    ): KiwoomSurgeTradeVolumeListRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + RANK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10023")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono(KiwoomSurgeTradeVolumeListRes::class.java)
                .block()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockSurgeTradeVolumeList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockSurgeTradeVolumeListException()
            }

            return res
        }catch(e: KiwoomApiException){
            throw e
        }catch(e: StockSurgeTradeVolumeListException){
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockSurgeTradeVolumeList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    fun investorTradeDaily(
        req: KiwoomInvestorTradeDailyReq
    ): KiwoomInvestorTradeDailyRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + RANK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10065")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono(KiwoomInvestorTradeDailyRes::class.java)
                .block()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=investorTradeDaily, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw InvestorTradeDailyException()
            }

            return res
        } catch(e: KiwoomApiException){
            throw e
        } catch(e: InvestorTradeDailyException){
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=investorTradeDaily" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    fun investorTrade(
        req: KiwoomInvestorTradeReq
    ): KiwoomInvestorTradeRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            var frgnr_orgn_trde_upper = mutableListOf<KiwoomInvestorTrade>()
            var contYn = "N"
            var nextKey = ""
            var returnCode = 0
            var returnMsg = ""

            while(true) {
                val entity = kiwoomWebClient.post()
                    .uri(DEFAULT_URL + RANK_URL)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                    .header("api-id", "ka90009")
                    .header("cont-yn", contYn)
                    .header("next-key", nextKey)
                    .bodyValue(req)
                    .retrieve()
                    .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                    .toEntity<KiwoomInvestorTradeRes>()
                    .block()

                if (entity?.body?.return_code != 0) {
                    log.apiResponseError(ApiProvider.KIWOOM) { "api=investorTrade, return_code=${entity?.body?.return_code}, return_msg=${entity?.body?.return_msg}, req=$req" }
                    throw InvestorTradeException()
                }

                entity.body?.let { returnCode = it.return_code }
                entity.body?.let { returnMsg = it.return_msg }

                entity.body?.frgnr_orgn_trde_upper?.forEach { frgnr_orgn_trde_upper.add(it) }

                contYn = entity.headers?.getFirst("cont-yn") ?: "N"
                nextKey = entity.headers?.getFirst("next-key") ?: ""

                if (contYn == "N") {
                    break
                }
            }

            return KiwoomInvestorTradeRes(
                return_code = returnCode,
                return_msg = returnMsg,
                frgnr_orgn_trde_upper = frgnr_orgn_trde_upper
            )
        } catch(e: KiwoomApiException){
            throw e
        } catch(e: InvestorTradeException){
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=investorTrade" }

            throw ExternalApiFailureException(e)
        }
    }
}