package com.example.investfeed.upbit.market.client

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.exception.InvestFeedException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.upbit.exception.UpbitApiException
import com.example.investfeed.upbit.market.dto.res.UpbitMarketRes
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.ParameterizedTypeReference
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient

@Service
class MarketClient(
    @Qualifier("upbitWebClient")
    private val upbitWebClient: WebClient,
) {
    private val log = KotlinLogging.logger {}

    private var cachedMarkets: List<UpbitMarketRes> = emptyList()
    private var cacheTimestamp: Long = 0
    private val cacheDuration = 60 * 60 * 1000L // 1시간 캐시

    fun getMarketAll(): List<UpbitMarketRes> {
        val now = System.currentTimeMillis()
        if (cachedMarkets.isNotEmpty() && (now - cacheTimestamp) < cacheDuration) {
            return cachedMarkets
        }

        try {
            val res = upbitWebClient.get()
                .uri("/v1/market/all?is_details=true")
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.UPBIT); throw UpbitApiException() })
                .bodyToMono(object : ParameterizedTypeReference<List<UpbitMarketRes>>() {})
                .block()

            // 마켓 목록이 비는 일은 없다. 빈 목록으로 넘기면 동기화가 모든 코인을 걸러내 저장된 보유 코인을 지운다
            if (res.isNullOrEmpty()) {
                log.apiResponseError(ApiProvider.UPBIT) { "api=getMarketAll, 마켓 목록 없음" }
                throw UpbitApiException()
            }

            cachedMarkets = res
            cacheTimestamp = now
            return cachedMarkets
        } catch (e: InvestFeedException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.UPBIT) { "api=getMarketAll" }
            throw ExternalApiFailureException(e)
        }
    }

    /**
     * KRW 마켓만 필터링하여 반환
     */
    fun getKrwMarkets(): List<UpbitMarketRes> {
        return getMarketAll().filter { it.market.startsWith("KRW-") }
    }

    /** 코인 기호 → 한글명. BTC·USDT 마켓에만 있는 코인도 들어 있다 */
    fun getCoinNames(): Map<String, String> =
        getMarketAll().associate { it.market.substringAfter('-') to it.korean_name }
}
