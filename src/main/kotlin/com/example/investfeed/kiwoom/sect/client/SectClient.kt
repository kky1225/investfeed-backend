package com.example.investfeed.kiwoom.sect.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.kiwoom.annotation.KiwoomToken
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.*
import com.example.investfeed.kiwoom.sect.dto.req.*
import com.example.investfeed.kiwoom.sect.dto.res.*
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.toEntity
import org.springframework.web.reactive.function.client.awaitExchangeOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Service
class SectClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient,
) {
    private val log = KotlinLogging.logger {}
    private final val SECT_URL = "/api/dostk/sect"

    @KiwoomToken
    suspend fun sectInvestor(
        req: KiwoomSectInvestorReq
    ): KiwoomSectInvestorRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + SECT_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10051")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomSectInvestorRes>()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=sectInvestor, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw SectInvestorException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: SectInvestorException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=sectInvestor" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun sectPriceNow(
        req: KiwoomSectPriceNowReq
    ): KiwoomSectPriceNowRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + SECT_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka20001")
                .bodyValue(req)
                .awaitExchangeOrNull<KiwoomSectPriceNowRes> { res ->
                    // 본문을 직접 읽어 예외에 상태 코드가 남지 않으므로 302 같은 이동 응답도 여기서 거른다
                    if (!res.statusCode().is2xxSuccessful) {
                        res.logHttpError(ApiProvider.KIWOOM)
                        throw KiwoomApiException()
                    }

                    res.awaitBodyOrNull<KiwoomSectPriceNowRes>()
                }

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=sectPriceNow, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw SectPriceNowException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: SectPriceNowException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=sectPriceNow" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun sectPrice(
        req: KiwoomSectPriceReq
    ): KiwoomSectPriceRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val inds_stkpc = mutableListOf<KiwoomSectPrice>()
            var contYn = "N"
            var nextKey = ""
            var returnCode = 0
            var returnMsg = ""

            while(true) {
                val entity = kiwoomWebClient.post()
                    .uri(DEFAULT_URL + SECT_URL)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                    .header("api-id", "ka20002")
                    .header("cont-yn", contYn)
                    .header("next-key", nextKey)
                    .bodyValue(req)
                    .retrieve()
                    .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                    .toEntity<KiwoomSectPriceRes>().awaitSingleOrNull()

                if (entity?.body?.return_code != 0) {
                    log.apiResponseError(ApiProvider.KIWOOM) { "api=sectPrice, return_code=${entity?.body?.return_code}, return_msg=${entity?.body?.return_msg}, req=$req" }
                    throw SectPriceException()
                }

                entity.body?.let { returnCode = it.return_code }
                entity.body?.let { returnMsg = it.return_msg }

                entity.body?.inds_stkpc?.forEach { inds_stkpc.add(it) }

                contYn = entity.headers?.getFirst("cont-yn") ?: "N"
                nextKey = entity.headers?.getFirst("next-key") ?: ""

                if (contYn == "N") {
                    break;
                }

            }

            return KiwoomSectPriceRes(
                return_code = returnCode,
                return_msg = returnMsg,
                inds_stkpc = inds_stkpc
            )
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: SectPriceException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=sectPrice" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun sectIndexList(
        req: KiwoomSectIndexReq
    ): KiwoomSectIndexRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + SECT_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka20003")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomSectIndexRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=sectIndexList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw SectIndexListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: SectIndexListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=sectIndexList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun sectIndexDailyList(
        req: KiwoomSectIndexDailyReq
    ): KiwoomSectIndexDailyRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + SECT_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka20009")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomSectIndexDailyRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=sectIndexDailyList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw SectIndexDailyListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: SectIndexDailyListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=sectIndexDailyList" }

            throw ExternalApiFailureException(e)
        }
    }
}