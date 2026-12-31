package com.example.investfeed.domain.holding.service

import com.example.investfeed.domain.holding.dto.res.*
import com.example.investfeed.domain.holding.entity.BrokerType
import com.example.investfeed.domain.holding.entity.MarketType
import com.example.investfeed.domain.holding.repository.MemberBrokerRepository
import com.example.investfeed.domain.security.CustomUserDetails
import org.springframework.security.core.context.SecurityContextHolder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.springframework.stereotype.Service
import kotlin.math.roundToLong

@Service
class AssetDashboardService(
    private val memberBrokerRepository: MemberBrokerRepository,
    private val holdingService: HoldingService,
    private val tossHoldingService: TossHoldingService,
    private val cryptoHoldingService: CryptoHoldingService,
    private val manualHoldingService: ManualHoldingService,
    private val cryptoManualHoldingService: CryptoManualHoldingService,
) {

    fun getAssetDashboard(): AssetDashboardRes {
        val memberId = getMemberId()
        val allBrokers = memberBrokerRepository.findByMemberIdOrderByOrderIndex(memberId)

        val stockBrokers = allBrokers.filter { it.broker.market == MarketType.STOCK }
        val cryptoBrokers = allBrokers.filter { it.broker.market == MarketType.CRYPTO }

        val apiResponses: Map<Long, HoldingListRes> = runBlocking {
            stockBrokers.filter { it.broker.type == BrokerType.API }
                .map { broker ->
                    async {
                        broker.id to when (broker.broker.name) {
                            "토스증권" -> tossHoldingService.listTossHoldingsSuspend()
                            else -> holdingService.listHoldingsSuspend()
                        }
                    }
                }
                .awaitAll()
                .toMap()
        }

        val stockHoldings = mutableListOf<UnifiedHoldingItem>()
        var stockEvltAmt = 0L
        var stockPurAmt = 0L
        var stockCash = 0L
        var stockCashKrw = 0L
        var stockCashUsd = 0.0
        var stockHasUsd = false
        val brokerSummaries = mutableListOf<BrokerSummaryItem>()

        for (broker in stockBrokers) {
            var bEvltAmt = 0L
            var bPurAmt = 0L
            var bCash = 0L
            var bCashKrw = 0L
            var bCashUsd = 0.0
            var bHasUsd = false
            var bHoldingCount = 0
            val bHoldings = mutableListOf<BrokerHoldingItem>()

            if (broker.broker.type == BrokerType.API) {
                val responses = listOf(apiResponses.getValue(broker.id))

                bEvltAmt = responses.sumOf { it.totEvltAmt.toLongOrNull() ?: 0 }
                bPurAmt = responses.sumOf { it.totPurAmt.toLongOrNull() ?: 0 }
                bCashKrw = responses.sumOf { it.balance.toLongOrNull() ?: 0 }
                bCashUsd = responses.sumOf { it.balanceUsd?.toDoubleOrNull() ?: 0.0 }
                bHasUsd = responses.any { it.balanceUsd != null }
                bCash = bCashKrw + responses.sumOf { it.balanceUsdKrw?.toLongOrNull() ?: 0 }
                stockCashKrw += bCashKrw
                stockCashUsd += bCashUsd
                if (bHasUsd) stockHasUsd = true
                val allHoldings = responses.flatMap { it.holdingList }
                bHoldingCount = allHoldings.size
                stockEvltAmt += bEvltAmt
                stockPurAmt += bPurAmt
                stockCash += bCash
                stockHoldings.addAll(allHoldings.map { item ->
                    bHoldings.add(BrokerHoldingItem(
                        stkCd = item.stkCd,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt.toLongOrNull() ?: 0,
                        quantity = item.rmndQty.toDoubleOrNull() ?: 0.0,
                    ))
                    UnifiedHoldingItem(
                        stkCd = item.stkCd,
                        stkNm = item.stkNm,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt.toLongOrNull() ?: 0,
                        evltAmt = item.evltAmt.toLongOrNull() ?: 0,
                        evltPl = item.evltvPrft.toLongOrNull() ?: 0,
                        prftRt = item.prftRt,
                        possRt = "0",
                        brokerName = broker.broker.name,
                    )
                })
            } else {
                val res = manualHoldingService.listManualHoldings(broker.id)
                bCash = res.balance
                bCashKrw = res.balance // 수동 계좌는 원화만 입력받는다
                stockCash += bCash
                stockCashKrw += bCash
                bHoldingCount = res.holdings.size
                for (item in res.holdings) {
                    val evltAmt = (item.curPrc.toLongOrNull() ?: 0) * item.quantity.toLong()
                    val evltPl = evltAmt - item.purAmt
                    val prftRt = if (item.purAmt > 0) evltPl.toDouble() / item.purAmt * 100 else 0.0
                    bEvltAmt += evltAmt
                    bPurAmt += item.purAmt
                    stockEvltAmt += evltAmt
                    stockPurAmt += item.purAmt
                    bHoldings.add(BrokerHoldingItem(
                        stkCd = item.stkCd,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt,
                        quantity = item.quantity.toDouble(),
                    ))
                    stockHoldings.add(UnifiedHoldingItem(
                        stkCd = item.stkCd,
                        stkNm = item.stkNm,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt,
                        evltAmt = evltAmt,
                        evltPl = evltPl,
                        prftRt = String.format("%.2f", prftRt),
                        possRt = "0",
                        brokerName = broker.broker.name,
                    ))
                }
            }

            val bEvltPl = bEvltAmt - bPurAmt
            brokerSummaries.add(BrokerSummaryItem(
                brokerName = broker.broker.name,
                market = broker.broker.market.name,
                type = broker.broker.type.name,
                evltAmt = bEvltAmt,
                purAmt = bPurAmt,
                evltPl = bEvltPl,
                prftRt = if (bPurAmt > 0) String.format("%.2f", bEvltPl.toDouble() / bPurAmt * 100) else "0",
                cash = bCash,
                cashKrw = bCashKrw,
                cashUsd = if (bHasUsd) String.format("%.2f", bCashUsd) else null,
                holdingCount = bHoldingCount,
                holdings = bHoldings,
            ))
        }

        val cryptoHoldings = mutableListOf<UnifiedHoldingItem>()
        var cryptoEvltAmt = 0L
        var cryptoPurAmt = 0L
        var cryptoEvltPl = 0L // BTC·USDT 로 산 코인은 평가금액에만 있고 원금·손익에는 없어, 평가금액 - 원금으로 구하지 않는다
        var cryptoCash = 0L

        for (broker in cryptoBrokers) {
            var bEvltAmt = 0L
            var bPurAmt = 0L
            var bEvltPl = 0L
            var bCash = 0L
            var bHoldingCount = 0
            val bHoldings = mutableListOf<BrokerHoldingItem>()

            if (broker.broker.type == BrokerType.API) {
                val res = cryptoHoldingService.listCryptoHoldings()
                bEvltAmt = res.totEvltAmt.toDoubleOrNull()?.toLong() ?: 0
                bPurAmt = res.totPurAmt.toDoubleOrNull()?.toLong() ?: 0
                bEvltPl = res.totEvltPl.toLongOrNull() ?: 0
                bCash = res.balance.toDoubleOrNull()?.toLong() ?: 0
                bHoldingCount = res.holdingList.size
                cryptoEvltAmt += bEvltAmt
                cryptoPurAmt += bPurAmt
                cryptoCash += bCash
                cryptoHoldings.addAll(res.holdingList.map { item ->
                    bHoldings.add(BrokerHoldingItem(
                        stkCd = item.stkCd,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt.toLongOrNull() ?: 0,
                        quantity = item.rmndQty.toDoubleOrNull() ?: 0.0,
                        noQuote = item.noQuote,
                        estimated = item.estimated,
                        purCurrency = item.purCurrency,
                    ))
                    UnifiedHoldingItem(
                        stkCd = item.stkCd,
                        stkNm = item.stkNm,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt.toLongOrNull() ?: 0,
                        evltAmt = item.evltAmt.toLongOrNull() ?: 0,
                        evltPl = item.evltvPrft.toLongOrNull() ?: 0,
                        prftRt = item.prftRt,
                        possRt = "0",
                        brokerName = broker.broker.name,
                        noQuote = item.noQuote,
                        estimated = item.estimated,
                        tradedAt = item.tradedAt,
                        purCurrency = item.purCurrency,
                    )
                })
            } else {
                val res = cryptoManualHoldingService.listCryptoManualHoldings(broker.id)
                bCash = res.balance
                cryptoCash += bCash
                bHoldingCount = res.holdings.size
                for (item in res.holdings) {
                    val evltAmt = ((item.curPrc.toDoubleOrNull() ?: 0.0) * item.quantity.toDouble()).roundToLong()
                    val evltPl = if (item.noQuote) 0L else evltAmt - item.purAmt
                    val prftRt = if (item.purAmt > 0) evltPl.toDouble() / item.purAmt * 100 else 0.0
                    // 시세 없는 코인은 원금도 합계에서 뺀다 (연동 보유와 같은 기준)
                    if (!item.noQuote) {
                        bEvltAmt += evltAmt
                        bPurAmt += item.purAmt
                        bEvltPl += evltPl
                        cryptoEvltAmt += evltAmt
                        cryptoPurAmt += item.purAmt
                    }
                    bHoldings.add(BrokerHoldingItem(
                        stkCd = item.stkCd,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt,
                        quantity = item.quantity.toDouble(),
                        noQuote = item.noQuote,
                        estimated = item.estimated,
                    ))
                    cryptoHoldings.add(UnifiedHoldingItem(
                        stkCd = item.stkCd,
                        stkNm = item.stkNm,
                        curPrc = item.curPrc,
                        purAmt = item.purAmt,
                        evltAmt = evltAmt,
                        evltPl = evltPl,
                        prftRt = if (item.noQuote) "-" else String.format("%.2f", prftRt),
                        possRt = "0",
                        brokerName = broker.broker.name,
                        noQuote = item.noQuote,
                        estimated = item.estimated,
                        tradedAt = item.tradedAt,
                    ))
                }
            }

            cryptoEvltPl += bEvltPl
            brokerSummaries.add(BrokerSummaryItem(
                brokerName = broker.broker.name,
                market = broker.broker.market.name,
                type = broker.broker.type.name,
                evltAmt = bEvltAmt,
                purAmt = bPurAmt,
                evltPl = bEvltPl,
                prftRt = if (bPurAmt > 0) String.format("%.2f", bEvltPl.toDouble() / bPurAmt * 100) else "0",
                cash = bCash,
                cashKrw = bCash,
                holdingCount = bHoldingCount,
                holdings = bHoldings,
            ))
        }

        recalcPossRt(stockHoldings, stockEvltAmt)
        recalcPossRt(cryptoHoldings, cryptoEvltAmt)

        val totalEvltAmt = stockEvltAmt + cryptoEvltAmt
        val totalPurAmt = stockPurAmt + cryptoPurAmt
        val totalCash = stockCash + cryptoCash
        val usdCashLabel = if (stockHasUsd) String.format("%.2f", stockCashUsd) else null
        val stockEvltPl = stockEvltAmt - stockPurAmt
        val totalEvltPl = stockEvltPl + cryptoEvltPl
        val totalPrftRt = if (totalPurAmt > 0) String.format("%.2f", totalEvltPl.toDouble() / totalPurAmt * 100) else "0"
        val totalAsset = totalEvltAmt + totalCash

        val stockTotal = stockEvltAmt + stockCash
        val cryptoTotal = cryptoEvltAmt + cryptoCash
        val stockRatio = if (totalAsset > 0) String.format("%.1f", stockTotal.toDouble() / totalAsset * 100) else "0"
        val cryptoRatio = if (totalAsset > 0) String.format("%.1f", cryptoTotal.toDouble() / totalAsset * 100) else "0"

        return AssetDashboardRes(
            totalAsset = totalAsset,
            totalEvltAmt = totalEvltAmt,
            totalPurAmt = totalPurAmt,
            totalEvltPl = totalEvltPl,
            totalPrftRt = totalPrftRt,
            totalCash = totalCash,
            totalCashKrw = stockCashKrw + cryptoCash,
            totalCashUsd = usdCashLabel,
            stockSummary = AssetGroupSummary(
                evltAmt = stockEvltAmt,
                purAmt = stockPurAmt,
                evltPl = stockEvltPl,
                prftRt = if (stockPurAmt > 0) String.format("%.2f", stockEvltPl.toDouble() / stockPurAmt * 100) else "0",
                cash = stockCash,
                cashKrw = stockCashKrw,
                cashUsd = usdCashLabel,
                ratio = stockRatio,
                holdings = stockHoldings,
            ),
            cryptoSummary = AssetGroupSummary(
                evltAmt = cryptoEvltAmt,
                purAmt = cryptoPurAmt,
                evltPl = cryptoEvltPl,
                prftRt = if (cryptoPurAmt > 0) String.format("%.2f", cryptoEvltPl.toDouble() / cryptoPurAmt * 100) else "0",
                cash = cryptoCash,
                cashKrw = cryptoCash, // 코인 계좌는 원화만
                ratio = cryptoRatio,
                holdings = cryptoHoldings,
            ),
            brokerSummaries = brokerSummaries,
        )
    }

    private fun recalcPossRt(holdings: MutableList<UnifiedHoldingItem>, totalEvltAmt: Long) {
        if (totalEvltAmt <= 0) return
        for (i in holdings.indices) {
            val ratio = holdings[i].evltAmt.toDouble() / totalEvltAmt * 100
            holdings[i] = holdings[i].copy(possRt = String.format("%.2f", ratio))
        }
    }

    private fun getMemberId(): Long {
        val userDetails = SecurityContextHolder.getContext().authentication?.principal as? CustomUserDetails
        return userDetails?.member?.id ?: throw IllegalStateException("인증 정보를 찾을 수 없습니다.")
    }
}
