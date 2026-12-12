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
            KIWOOM_HOST -> when {
                request.attribute(ALERT_LANE_ATTR).isPresent -> kiwoomAlertRules(host, authHash, request)
                else -> kiwoomRules(host, authHash, request, kiwoomIntervalMs(request))
            }
            KIWOOM_MOCK_HOST -> kiwoomRules(host, authHash, request, props.kiwoomMockIntervalMs)
            FRED_HOST -> listOf(RateLimitRule("fred", props.fredIntervalMs))
            UPBIT_HOST -> listOf(RateLimitRule("upbit:${upbitGroup(path)}", props.upbitIntervalMs))
            TOSS_HOST -> tossRule(authHash, path)?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }
    }

    private fun kiwoomIntervalMs(request: ClientRequest): Long =
        when (request.headers().getFirst("api-id")) {
            in KIWOOM_ACCOUNT_API_IDS -> props.kiwoomAccountIntervalMs
            in KIWOOM_QUOTE_API_IDS -> props.kiwoomQuoteIntervalMs
            else -> props.kiwoomIntervalMs
        }

    private fun kiwoomRules(host: String, authHash: Int, request: ClientRequest, intervalMs: Long): List<RateLimitRule> {
        val apiId = request.headers().getFirst("api-id") ?: request.url().path
        val rules = mutableListOf(RateLimitRule("$host:$authHash:$apiId", intervalMs))
        if (props.kiwoomPerTokenIntervalMs > 0) {
            rules += RateLimitRule("$host:$authHash", props.kiwoomPerTokenIntervalMs)
        }
        return rules
    }

    // 알림 호출은 공용 규칙(TR 한도·토큰 전체)을 그대로 지키고, 알림끼리만 더 긴 간격을 둔다.
    // 알림은 종목마다 차례로 부르므로 화면 호출이 알림 때문에 기다리는 시간은 슬롯 하나분을 넘지 않는다
    private fun kiwoomAlertRules(host: String, authHash: Int, request: ClientRequest): List<RateLimitRule> {
        val apiId = request.headers().getFirst("api-id") ?: request.url().path
        return kiwoomRules(host, authHash, request, kiwoomIntervalMs(request)) +
            RateLimitRule("$host:$authHash:$apiId:alert", props.kiwoomAlertIntervalMs)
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
        // 이 요청 속성이 있으면 알림 전용 간격(kiwoom-alert-interval-ms)으로 줄을 세운다
        const val ALERT_LANE_ATTR = "rateLimit.alertLane"

        private const val KIWOOM_HOST = "api.kiwoom.com"
        private const val KIWOOM_MOCK_HOST = "mockapi.kiwoom.com"
        // 국내주식 계좌 TR: 2026-11-12 18시부터 TR당 초당 1회 (키움 공지). 쓰지 않는 TR 도 공지 목록대로 둔다
        private val KIWOOM_ACCOUNT_API_IDS = setOf(
            "kt00001", "kt00002", "kt00003", "kt00004", "kt00005", "kt00007", "kt00008", "kt00009", "kt00013",
            "kt00015", "kt00016", "kt00017", "kt00018",
            "kt50020", "kt50021", "kt50030", "kt50031", "kt50032", "kt50075",
        )
        // 국내주식 시세·차트 TR: 2026-12-09 18~22시 이후 TR당 초당 3회로 임시 조정 (키움 공지, 원복은 추후 공지). 쓰지 않는 TR 도 공지 목록대로 둔다
        private val KIWOOM_QUOTE_API_IDS = setOf(
            "ka10004", "ka10005", "ka10006", "ka10007", "ka10011", "ka10044", "ka10045", "ka10046", "ka10047",
            "ka10060", "ka10063", "ka10064", "ka10066", "ka10078", "ka10079", "ka10080", "ka10081", "ka10082",
            "ka10083", "ka10086", "ka10094",
            "ka11079", "ka11080", "ka11081", "ka11082", "ka11083", "ka11094",
            "ka20004", "ka20005", "ka20006", "ka20007", "ka20008", "ka20019",
            "ka50010", "ka50012", "ka50079", "ka50080", "ka50081", "ka50082", "ka50083", "ka50087", "ka50091",
            "ka50092", "ka50100", "ka50101",
            "ka90005", "ka90006", "ka90007", "ka90008", "ka90010", "ka90013",
        )
        private const val FRED_HOST = "api.stlouisfed.org"
        private const val UPBIT_HOST = "api.upbit.com"
        private const val TOSS_HOST = "openapi.tossinvest.com"
    }
}
