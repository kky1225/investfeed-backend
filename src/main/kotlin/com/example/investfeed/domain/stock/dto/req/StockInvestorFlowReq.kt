package com.example.investfeed.domain.stock.dto.req

import jakarta.validation.constraints.Pattern

data class StockInvestorFlowReq(
    // 앞선 응답의 nextCursor(yyyyMMdd). 없으면 오늘부터
    @field:Pattern(regexp = "^\\d{8}$", message = "조회 일자를 yyyyMMdd 형식으로 입력해주세요.")
    var cursor: String? = null,
)
