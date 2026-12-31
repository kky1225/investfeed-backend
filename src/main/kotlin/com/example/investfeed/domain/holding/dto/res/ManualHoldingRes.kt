package com.example.investfeed.domain.holding.dto.res

import java.math.BigDecimal

data class ManualHoldingListRes(
    val balance: Long = 0, // 계좌 잔액(예수금)
    val holdings: List<ManualHoldingItem>,
    val estimateEnabled: Boolean? = null, // 추산 금액 포함 설정. 코인 보유만 값 존재
)

data class ManualHoldingItem(
    val id: Long,
    val stkCd: String,
    val stkNm: String,
    val purPrice: BigDecimal, // 주식은 정수, 코인은 소수 8자리까지 (quantity 도 같음)
    val quantity: BigDecimal,
    val purAmt: Long,
    val curPrc: String,
    val fluRt: String,
    val basePric: String,
    val noQuote: Boolean = false, // 원화 시세가 없는 코인 (HoldingItem.noQuote 와 같음)
    val noMarket: Boolean = false, // 어느 마켓에도 없는 코인 (HoldingItem.noMarket 과 같음)
    val estimated: Boolean = false, // 추산한 코인 (HoldingItem.estimated 와 같음)
    val tradedAt: Long? = null, // 추산한 코인의 마지막 거래 시각(epoch ms)
)
