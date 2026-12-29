package com.example.investfeed.domain.holding.dto.res

import com.example.investfeed.domain.goal.dto.res.InvestmentGoalRes
import com.example.investfeed.domain.realizedpnl.dto.res.RealizedPnlDashboardItem

data class AssetDashboardRes(
    val totalAsset: Long,
    val totalEvltAmt: Long,
    val totalPurAmt: Long,
    val totalEvltPl: Long,
    val totalPrftRt: String,
    val totalCash: Long,
    val totalCashKrw: Long,
    val totalCashUsd: String? = null,
    val stockSummary: AssetGroupSummary,
    val cryptoSummary: AssetGroupSummary,
    val brokerSummaries: List<BrokerSummaryItem>,
    var realizedPnl: RealizedPnlDashboardItem? = null,
    var goals: List<InvestmentGoalRes>? = null,
)

data class AssetGroupSummary(
    val evltAmt: Long,
    val purAmt: Long,
    val evltPl: Long,
    val prftRt: String,
    val cash: Long,
    val cashKrw: Long,
    val cashUsd: String? = null,
    val ratio: String,
    val holdings: List<UnifiedHoldingItem>,
)

data class BrokerSummaryItem(
    val brokerName: String,
    val market: String,
    val type: String,
    val evltAmt: Long,
    val purAmt: Long,
    val evltPl: Long,
    val prftRt: String,
    val cash: Long,
    val cashKrw: Long,
    val cashUsd: String? = null,
    val holdingCount: Int,
    val holdings: List<BrokerHoldingItem>,
)

data class BrokerHoldingItem(
    val stkCd: String,
    val curPrc: String,
    val purAmt: Long,
    val quantity: Double,
    val noQuote: Boolean = false, // 원화 시세가 없는 코인 (HoldingItem.noQuote 와 같음)
    val estimated: Boolean = false, // 추산한 코인 (HoldingItem.estimated 와 같음)
    val purCurrency: String? = null, // 원화가 아닌 매입 화폐. 값이 있으면 purAmt 는 0 이고 손익 계산에서 뺀다
)

data class UnifiedHoldingItem(
    val stkCd: String,
    val stkNm: String,
    val curPrc: String,
    val purAmt: Long,
    val evltAmt: Long,
    val evltPl: Long,
    val prftRt: String,
    val possRt: String,
    val brokerName: String,
    val noQuote: Boolean = false, // 원화 시세가 없는 코인 (HoldingItem.noQuote 와 같음)
    val estimated: Boolean = false, // 추산한 코인 (HoldingItem.estimated 와 같음)
    val tradedAt: Long? = null, // 추산한 코인의 마지막 거래 시각(epoch ms)
    val purCurrency: String? = null, // 원화가 아닌 매입 화폐. 값이 있으면 purAmt·evltPl 은 0, prftRt 는 이 화폐 기준
)
