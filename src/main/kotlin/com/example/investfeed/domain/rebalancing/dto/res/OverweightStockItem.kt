package com.example.investfeed.domain.rebalancing.dto.res

data class OverweightStockItem(
    val stkCd: String,
    val stkNm: String,
    val brokerName: String,
    val currentRatio: Double,
    val maxRatio: Int,
    val curPrc: Double,
    val evltAmt: Long,
    val sellQuantity: Long,
    val sellAmount: Long,
    val estimated: Boolean = false, // 원화 마켓에 없어 추산한 가격으로 계산한 코인
)