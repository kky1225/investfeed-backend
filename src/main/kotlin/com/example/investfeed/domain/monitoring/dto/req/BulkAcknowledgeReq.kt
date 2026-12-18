package com.example.investfeed.domain.monitoring.dto.req

import jakarta.validation.constraints.Size

data class BulkAcknowledgeReq(
    @field:Size(max = 500)
    val note: String? = null,
    val ids: List<Long>? = null,
    /** 에러 로그 전용: 둘 다 있으면 그 묶음의 미확인 건 전부를 확인한다 (ids 보다 우선) */
    val loggerName: String? = null,
    val fingerprint: String? = null,
)
