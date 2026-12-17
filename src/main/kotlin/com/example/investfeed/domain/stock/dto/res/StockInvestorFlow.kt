package com.example.investfeed.domain.stock.dto.res

/** 하루의 순매수 금액(원). 순매수 수량 × 그날 종가라 수급 표(수량)와 같은 날의 값이다. 순매도면 음수 */
data class StockInvestorFlow(
    val dt: String,             // 일자 yyyyMMdd
    val frgnrInvsrAmt: Long,    // 외국인
    val orgnAmt: Long,          // 기관계 (종목 상세 투자자별 표의 기관계와 같은 값)
)
