package com.example.investfeed.global.ratelimit

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

@Component
class RateLimitProperties(
    @param:Value("\${external-api.rate-limit.kiwoom-interval-ms:200}")
    val kiwoomIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.kiwoom-account-interval-ms:1100}")
    val kiwoomAccountIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.kiwoom-quote-interval-ms:370}")
    val kiwoomQuoteIntervalMs: Long,
    // 알림 스케줄러의 키움 호출끼리의 간격. 공용 간격(kiwoom-interval-ms)과 함께 적용돼 화면 호출 간격은 그대로다
    @param:Value("\${external-api.rate-limit.kiwoom-alert-interval-ms:500}")
    val kiwoomAlertIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.kiwoom-mock-interval-ms:1000}")
    val kiwoomMockIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.kiwoom-per-token-interval-ms:0}")
    val kiwoomPerTokenIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.fred-interval-ms:600}")
    val fredIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.upbit-interval-ms:100}")
    val upbitIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.toss-account-interval-ms:1000}")
    val tossAccountIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.toss-asset-interval-ms:200}")
    val tossAssetIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.toss-market-info-interval-ms:334}")
    val tossMarketInfoIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.toss-market-data-chart-interval-ms:50}")
    val tossMarketDataChartIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.toss-auth-interval-ms:200}")
    val tossAuthIntervalMs: Long,
    // STOCK_ALL 그룹 한도는 공식 명세에 숫자가 없다. 하루 몇 번만 부르므로 넉넉히 1초 간격
    @param:Value("\${external-api.rate-limit.toss-stock-all-interval-ms:1000}")
    val tossStockAllIntervalMs: Long,
    @param:Value("\${external-api.rate-limit.log-delays-over-ms:0}")
    val logDelaysOverMs: Long,
    @param:Value("\${external-api.rate-limit.toss-429-max-retry:1}")
    val toss429MaxRetry: Int,
)
