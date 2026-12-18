package com.example.investfeed.domain.monitoring.dto.res

import com.example.investfeed.domain.monitoring.repository.ErrorLogGroupQuery
import java.time.LocalDateTime

/**
 * 에러 로그 묶음 1행. 처음·마지막·횟수는 화면 필터(날짜·키워드) 안의 건만으로 센 값,
 * 미확인 건수·확인 상태는 필터와 무관하게 보관 전체 기준.
 * 묶음을 열거나 확인할 때 loggerName·fingerprint 를 그대로 돌려보낸다
 */
data class ErrorLogGroupRes(
    val loggerName: String,
    val fingerprint: String,
    /** 묶음의 가장 최근 건 메시지 */
    val message: String?,
    val schedulerName: String?,
    val firstOccurredAt: LocalDateTime,
    val lastOccurredAt: LocalDateTime,
    val count: Long,
    val unacknowledgedCount: Long,
    /** 미확인 건이 하나도 없으면 true */
    val acknowledged: Boolean,
) {
    companion object {
        fun from(row: ErrorLogGroupQuery.GroupRow) = ErrorLogGroupRes(
            loggerName = row.loggerName,
            fingerprint = row.fingerprint,
            message = row.message,
            schedulerName = row.schedulerName,
            firstOccurredAt = row.firstOccurredAt,
            lastOccurredAt = row.lastOccurredAt,
            count = row.count,
            unacknowledgedCount = row.unacknowledgedCount,
            acknowledged = row.unacknowledgedCount == 0L,
        )
    }
}
