package com.example.investfeed.domain.holding.dto.req

import jakarta.validation.constraints.NotNull

data class CryptoHoldingSettingReq(
    // null 을 허용하지 않으면 값이 빠진 요청이 false 로 읽혀 꺼진다
    @field:NotNull(message = "추산 금액 포함 여부를 입력해 주세요.")
    val estimateEnabled: Boolean?,
)
