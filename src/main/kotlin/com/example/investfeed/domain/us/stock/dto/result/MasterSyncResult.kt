package com.example.investfeed.domain.us.stock.dto.result

/** 미국 종목 마스터 적재 결과 (스케줄 기록에 붙인다) */
data class MasterSyncResult(val count: Int, val toss: TossSymbolSyncResult) {
    val summary: String get() = "${count}건 (토스 ${toss.summary})"
}

/** 토스 종목코드 적재 결과. matched: 토스 코드를 맞춘 종목 수, failed: 토스 목록을 받지 못한 경우 (토스 행은 그대로) */
data class TossSymbolSyncResult(val matched: Int, val failed: Boolean) {
    val summary: String get() = if (failed) "조회 실패, 토스 행 변경 없음" else "${matched}건"
}
