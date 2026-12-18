package com.example.investfeed.kiwoom.stock.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.domain.monitoring.service.ApiCallCounterService
import com.example.investfeed.domain.stock.dto.req.StockInfoListReq
import com.example.investfeed.domain.stock.dto.req.StockJumpListReq
import com.example.investfeed.domain.stock.dto.req.StockNewPriceListReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockTradeDailyListReq
import com.example.investfeed.domain.stock.dto.res.StockInfoListRes
import com.example.investfeed.domain.stock.dto.res.StockJumpListRes
import com.example.investfeed.domain.stock.dto.res.StockNewPriceListRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockTradeDailyRes
import com.example.investfeed.kiwoom.annotation.KiwoomToken
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.exception.*
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomNewHighLowReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomSectCodeListReq
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomSectCodeListRes
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomDefaultStockInfoReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInfoReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInterestReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInvestorReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockViListReq
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockDefaultInfoRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockInfoRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomNewHighLowRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockInterestRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockInvestorRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockViListRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import com.example.investfeed.kiwoom.support.withQuotaRetry
import kotlin.coroutines.cancellation.CancellationException
import org.springframework.web.reactive.function.client.awaitBodyOrNull

@Component
class StockClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val authClient: AuthClient,
    private val apiCallCounterService: ApiCallCounterService,
) {
    private val log = KotlinLogging.logger {}
    private val recordQuotaRetry = { apiCallCounterService.recordRetry(ApiProvider.KIWOOM, failureRecorded = true) }
    private final val STOCK_URL = "/api/dostk/stkinfo"
    private final val STOCK_INTEREST_MAX_CODES = 100

    @KiwoomToken
    suspend fun stockInfoList(
        req: StockInfoListReq
    ): StockInfoListRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = withQuotaRetry("ka10099", { it.return_code }, onRetry = recordQuotaRetry) { kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10099")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<StockInfoListRes>() }

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockInfoList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockInfoListException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: StockInfoListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockInfoList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockDefaultInfo(
        req: KiwoomDefaultStockInfoReq
    ): KiwoomStockDefaultInfoRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = withQuotaRetry("ka10001", { it.return_code }, onRetry = recordQuotaRetry) { kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10001")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockDefaultInfoRes>() }

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockDefaultInfo, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockDefaultInfoException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockDefaultInfoException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockDefaultInfo" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun viList(
        req: KiwoomStockViListReq
    ): KiwoomStockViListRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10054")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockViListRes>()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=viList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockViListException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: StockViListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=viList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockInfo(
        req: KiwoomStockInfoReq
    ): KiwoomStockInfoRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10100")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockInfoRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockInfo, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockInfoException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockInfoException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockInfo" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockInvestor(
        req: KiwoomStockInvestorReq
    ): KiwoomStockInvestorRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = withQuotaRetry("ka10059", { it.return_code }, onRetry = recordQuotaRetry) { kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10059")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockInvestorRes>() }

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockInvestor, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockInvestorException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockInvestorException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockInvestor" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockTradeDailyList(
        req: KiwoomStockTradeDailyListReq
    ): KiwoomStockTradeDailyRes? {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10015")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockTradeDailyRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockTradeDailyList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockTradeDailyListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockTradeDailyListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockTradeDailyList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockJumpList(
        req: StockJumpListReq
    ): StockJumpListRes? {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10019")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<StockJumpListRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockJumpList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockJumpListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockJumpListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockJumpList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockNewPriceList(
        req: StockNewPriceListReq
    ): StockNewPriceListRes? {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10016")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<StockNewPriceListRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockNewPriceList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockNewPriceListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockNewPriceListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockNewPriceList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun sectCodeList(
        req: KiwoomSectCodeListReq
    ): KiwoomSectCodeListRes? {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10101")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomSectCodeListRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=sectCodeList, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw SectCodeListException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: SectCodeListException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=sectCodeList" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun stockInterest(
        req: KiwoomStockInterestReq
    ): KiwoomStockInterestRes {
        val codes = req.stk_cd.split("|").filter { it.isNotBlank() }
        if (codes.size <= STOCK_INTEREST_MAX_CODES) return stockInterestChunk(req)

        val results = codes.chunked(STOCK_INTEREST_MAX_CODES)
            .map { chunk -> stockInterestChunk(KiwoomStockInterestReq(stk_cd = chunk.joinToString("|"))) }
        return KiwoomStockInterestRes(
            return_code = 0,
            return_msg = results.last().return_msg,
            atn_stk_infr = results.flatMap { it.atn_stk_infr.orEmpty() },
        )
    }

    private suspend fun stockInterestChunk(
        req: KiwoomStockInterestReq
    ): KiwoomStockInterestRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10095")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomStockInterestRes>()

            if(res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockInterest, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw StockInterestException()
            }

            return res
        }catch (e: KiwoomApiException) {
            throw e
        }catch (e: StockInterestException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=stockInterest" }

            throw ExternalApiFailureException(e)
        }
    }

    @KiwoomToken
    suspend fun newHighLow(
        req: KiwoomNewHighLowReq
    ): KiwoomNewHighLowRes {
        val accessToken = authClient.getCurrentAccessToken()

        try {
            val res = kiwoomWebClient.post()
                .uri(DEFAULT_URL + STOCK_URL)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header("api-id", "ka10016")
                .bodyValue(req)
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .awaitBodyOrNull<KiwoomNewHighLowRes>()

            if (res?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=newHighLow, return_code=${res?.return_code}, return_msg=${res?.return_msg}, req=$req" }
                throw NewHighLowException()
            }

            return res
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: NewHighLowException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM) { "api=newHighLow" }
            throw ExternalApiFailureException(e)
        }
    }
}