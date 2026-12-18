package com.example.investfeed.domain.monitoring.dto.req

import java.time.LocalDate

/**
 * 에러 로그 탭 조회. loggerName·fingerprint 가 없으면 묶음 목록, 있으면 그 묶음의 개별 건 목록.
 * acknowledged=false 는 묶음 목록에서 "미확인 건이 남은 묶음만"(날짜·키워드 필터와 무관하게 보관 전체 기준) 으로 쓴다 (개별 건 목록에는 적용하지 않아 묶음 횟수와 건수가 맞는다).
 * acknowledged=true 는 지원하지 않는다 (무시)
 */
data class ErrorLogsReq(
    val acknowledged: Boolean? = null,
    val fromDate: LocalDate? = null,
    val toDate: LocalDate? = null,
    val messageKeyword: String? = null,
    val loggerName: String? = null,
    val fingerprint: String? = null,
    val page: Int = 0,
    val size: Int = 50,
)
