package com.example.investfeed.domain.stock.dto.res

/** 차트 수급 지표의 일별 순매수 금액 한 페이지. 최신→과거 순 */
data class StockInvestorFlowRes(
    val flows: List<StockInvestorFlow>,
    val nextCursor: String?,    // 이 값으로 다시 조회하면 그 이전 구간을 받는다. null 이면 더 받을 과거가 없다
)
