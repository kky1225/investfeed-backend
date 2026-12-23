package com.example.investfeed.domain.marketindex.dto.res

import java.time.LocalDateTime

data class MarketIndexRes(
    val type: String,
    val name: String,
    val price: String,
    val changeAmount: String,
    val changeRate: String,
    val delayStatus: String,
    val updatedAt: LocalDateTime,
    val source: String? = null,   // 화면·브리핑에 적을 출처. CME 정식 시세가 아닌 WTI·국제 금만 채운다
)
