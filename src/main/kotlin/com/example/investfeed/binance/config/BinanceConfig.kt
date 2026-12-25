package com.example.investfeed.binance.config

import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.global.config.ExternalWebClientFactory
import com.example.investfeed.global.ratelimit.BinanceRetryFilter
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import java.time.Duration

@Component
class BinanceConfig(
    @param:Value("\${binance.futures-url}")
    private val futuresUrl: String,
    private val externalWebClientFactory: ExternalWebClientFactory,
    private val binanceRetryFilter: BinanceRetryFilter,
) {

    @Bean
    fun binanceFuturesWebClient(): WebClient = externalWebClientFactory.create(
        provider = ApiProvider.BINANCE,
        baseUrl = futuresUrl,
        headers = mapOf("Accept" to "application/json"),
        responseTimeout = Duration.ofSeconds(5),   // 1분마다 도는 수집에서 최대 4건을 차례로 부른다
        innerFilters = listOf(binanceRetryFilter),
    )
}
