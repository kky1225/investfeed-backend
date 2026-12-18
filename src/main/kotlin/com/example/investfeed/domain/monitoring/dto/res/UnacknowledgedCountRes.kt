package com.example.investfeed.domain.monitoring.dto.res

data class UnacknowledgedCountRes(
    val schedulerLogs: Long,
    /** 미확인 건이 남은 에러 로그 묶음 수 (건수 아님) */
    val errorLogs: Long,
)
