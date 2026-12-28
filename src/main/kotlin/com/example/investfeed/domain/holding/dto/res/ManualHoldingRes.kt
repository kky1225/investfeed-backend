package com.example.investfeed.domain.holding.dto.res

data class ManualHoldingListRes(
    val balance: Long = 0, // 계좌 잔액(예수금)
    val holdings: List<ManualHoldingItem>
)

data class ManualHoldingItem(
    val id: Long,
    val stkCd: String,
    val stkNm: String,
    val purPrice: Long,
    val quantity: Long,
    val purAmt: Long,
    val curPrc: String,
    val fluRt: String,
    val basePric: String,
    val noQuote: Boolean = false, // 원화 시세가 없는 코인 (HoldingItem.noQuote 와 같음)
)
