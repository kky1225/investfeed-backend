package com.example.investfeed.global.ratelimit

import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.ClientRequest

data class RateLimitRule(val key: String, val intervalMs: Long)

@Component
class RateLimitPolicy(
    private val props: RateLimitProperties,
) {

    fun resolve(request: ClientRequest): List<RateLimitRule> {
        val url = request.url()
        val host = url.host ?: return emptyList()
        val path = url.path ?: ""
        val authHash = request.headers().getFirst(HttpHeaders.AUTHORIZATION)?.hashCode() ?: 0

        return when (host) {
            KIWOOM_HOST -> kiwoomRules(host, authHash, request, kiwoomIntervalMs(request))
            KIWOOM_MOCK_HOST -> kiwoomRules(host, authHash, request, props.kiwoomMockIntervalMs)
            FRED_HOST -> listOf(RateLimitRule("fred", props.fredIntervalMs))
            UPBIT_HOST -> listOf(RateLimitRule("upbit:${upbitGroup(path)}", props.upbitIntervalMs))
            TOSS_HOST -> tossRule(authHash, path)?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }
    }

    private fun kiwoomIntervalMs(request: ClientRequest): Long =
        if (request.headers().getFirst("api-id") in KIWOOM_ACCOUNT_API_IDS) props.kiwoomAccountIntervalMs else props.kiwoomIntervalMs

    private fun kiwoomRules(host: String, authHash: Int, request: ClientRequest, intervalMs: Long): List<RateLimitRule> {
        val apiId = request.headers().getFirst("api-id") ?: request.url().path
        val rules = mutableListOf(RateLimitRule("$host:$authHash:$apiId", intervalMs))
        if (props.kiwoomPerTokenIntervalMs > 0) {
            rules += RateLimitRule("$host:$authHash", props.kiwoomPerTokenIntervalMs)
        }
        return rules
    }

    private fun upbitGroup(path: String): String =
        path.removePrefix("/v1/").substringBefore('/').ifBlank { "default" }

    private fun tossRule(authHash: Int, path: String): RateLimitRule? {
        val (group, interval) = when {
            path.startsWith("/oauth2/") -> "AUTH" to props.tossAuthIntervalMs
            path.startsWith("/api/v1/accounts") -> "ACCOUNT" to props.tossAccountIntervalMs
            path.startsWith("/api/v1/holdings") || path.startsWith("/api/v1/buying-power") -> "ASSET" to props.tossAssetIntervalMs
            path.startsWith("/api/v1/exchange-rate") || path.startsWith("/api/v1/market-calendar") -> "MARKET_INFO" to props.tossMarketInfoIntervalMs
            path.startsWith("/api/v1/candles") -> "MARKET_DATA_CHART" to props.tossMarketDataChartIntervalMs
            path.startsWith("/api/v1/stocks/all") -> "STOCK_ALL" to props.tossStockAllIntervalMs
            else -> return null
        }
        return RateLimitRule("toss:$authHash:$group", interval)
    }

    companion object {
        private const val KIWOOM_HOST = "api.kiwoom.com"
        private const val KIWOOM_MOCK_HOST = "mockapi.kiwoom.com"
        // 국내주식 계좌 TR: 2026-11-12 18시부터 TR당 초당 1회 (키움 공지). 쓰지 않는 TR 도 공지 목록대로 둔다
        private val KIWOOM_ACCOUNT_API_IDS = setOf(
            "kt00001", "kt00002", "kt00003", "kt00004", "kt00005", "kt00007", "kt00008", "kt00009", "kt00013",
            "kt00015", "kt00016", "kt00017", "kt00018",
            "kt50020", "kt50021", "kt50030", "kt50031", "kt50032", "kt50075",
        )
        private const val FRED_HOST = "api.stlouisfed.org"
        private const val UPBIT_HOST = "api.upbit.com"
        private const val TOSS_HOST = "openapi.tossinvest.com"
    }
}
