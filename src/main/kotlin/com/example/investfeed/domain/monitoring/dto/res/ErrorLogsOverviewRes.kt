package com.example.investfeed.domain.monitoring.dto.res

import org.springframework.data.domain.Page

/** 묶음 목록을 볼 때는 groups, 한 묶음을 열었을 때는 logs·groupUnacknowledgedCount 만 채운다 */
data class ErrorLogsOverviewRes(
    val groups: Page<ErrorLogGroupRes>?,
    val logs: Page<ErrorLogRes>?,
    /** 연 묶음의 미확인 건수 (기간·키워드 필터와 무관하게 보관 전체 기준) */
    val groupUnacknowledgedCount: Long?,
    val unackCount: UnacknowledgedCountRes,
)
