package com.example.investfeed.domain.holding.service

import com.example.investfeed.common.util.toPriceText
import com.example.investfeed.domain.crypto.service.CoinQuote
import com.example.investfeed.domain.crypto.service.CoinQuoteService
import com.example.investfeed.domain.holding.dto.req.CryptoManualHoldingCreateReq
import com.example.investfeed.domain.holding.dto.req.CryptoManualHoldingUpdateReq
import com.example.investfeed.domain.holding.dto.req.HoldingReorderReq
import com.example.investfeed.domain.holding.dto.res.ManualHoldingItem
import com.example.investfeed.domain.holding.dto.res.ManualHoldingListRes
import com.example.investfeed.domain.holding.entity.BrokerType
import com.example.investfeed.domain.holding.entity.MemberHolding
import com.example.investfeed.domain.holding.repository.MemberBrokerRepository
import com.example.investfeed.domain.holding.repository.MemberHoldingRepository
import com.example.investfeed.domain.security.CustomUserDetails
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.LocalDateTime

@Service
class CryptoManualHoldingService(
    private val memberHoldingRepository: MemberHoldingRepository,
    private val memberBrokerRepository: MemberBrokerRepository,
    private val coinQuoteService: CoinQuoteService,
    private val cryptoHoldingSettingService: CryptoHoldingSettingService,
) {
    fun listCryptoManualHoldings(brokerId: Long): ManualHoldingListRes {
        val memberId = getMemberId()
        val memberBroker = memberBrokerRepository.findByMemberIdAndId(memberId, brokerId)
            ?: throw IllegalArgumentException("거래소를 찾을 수 없습니다.")

        if (memberBroker.broker.type != BrokerType.MANUAL) {
            throw IllegalArgumentException("수동 입력 거래소가 아닙니다.")
        }

        val holdings = memberHoldingRepository.findByMemberIdAndBrokerIdOrderByDisplayOrderAsc(memberId, memberBroker.broker.id)
        val estimateEnabled = cryptoHoldingSettingService.isEstimateEnabled(memberId)

        if (holdings.isEmpty()) {
            return ManualHoldingListRes(balance = memberBroker.balance, holdings = emptyList(), estimateEnabled = estimateEnabled)
        }

        val quotes = coinQuoteService.getQuotes(holdings.map { it.stkCd }, estimateEnabled)

        return ManualHoldingListRes(
            balance = memberBroker.balance,
            holdings = holdings.map { toItem(it, quotes[it.stkCd]) },
            estimateEnabled = estimateEnabled
        )
    }

    @Transactional
    fun createCryptoManualHolding(req: CryptoManualHoldingCreateReq): ManualHoldingItem {
        val memberId = getMemberId()
        val memberBroker = memberBrokerRepository.findByMemberIdAndId(memberId, req.brokerId)
            ?: throw IllegalArgumentException("거래소를 찾을 수 없습니다.")

        if (memberBroker.broker.type != BrokerType.MANUAL) {
            throw IllegalArgumentException("수동 입력 거래소가 아닙니다.")
        }

        val nextOrder = memberHoldingRepository.findMaxDisplayOrder(memberId, memberBroker.broker.id) + 1

        val holding = memberHoldingRepository.save(
            MemberHolding(
                memberId = memberId,
                stkCd = req.stkCd,
                stkNm = req.stkNm,
                broker = memberBroker.broker,
                purPrice = req.purPrice,
                quantity = req.quantity,
                purAmt = req.purAmt,
                displayOrder = nextOrder,
                updatedAt = LocalDateTime.now()
            )
        )

        return toItem(holding, getQuote(memberId, holding.stkCd))
    }

    @Transactional
    fun updateCryptoManualHolding(holdingId: Long, req: CryptoManualHoldingUpdateReq): ManualHoldingItem {
        val memberId = getMemberId()
        val holding = memberHoldingRepository.findByMemberIdAndId(memberId, holdingId)
            ?: throw IllegalArgumentException("보유코인을 찾을 수 없습니다.")

        holding.purPrice = req.purPrice
        holding.quantity = req.quantity
        holding.purAmt = req.purAmt
        holding.updatedAt = LocalDateTime.now()

        return toItem(holding, getQuote(memberId, holding.stkCd))
    }

    @Transactional
    fun deleteCryptoManualHolding(holdingId: Long) {
        val memberId = getMemberId()
        val holding = memberHoldingRepository.findByMemberIdAndId(memberId, holdingId)
            ?: throw IllegalArgumentException("보유코인을 찾을 수 없습니다.")

        memberHoldingRepository.delete(holding)
    }

    @Transactional
    fun reorderCryptoManualHoldings(req: HoldingReorderReq) {
        val memberId = getMemberId()
        req.orderedIds.forEachIndexed { index, holdingId ->
            val holding = memberHoldingRepository.findByMemberIdAndId(memberId, holdingId)
                ?: throw IllegalArgumentException("보유코인을 찾을 수 없습니다.")
            holding.displayOrder = index
        }
    }

    @Transactional
    fun updateBalance(memberBrokerId: Long, balance: Long): Long {
        val memberId = getMemberId()
        val memberBroker = memberBrokerRepository.findByMemberIdAndId(memberId, memberBrokerId)
            ?: throw IllegalArgumentException("거래소를 찾을 수 없습니다.")
        memberBroker.balance = balance
        return memberBroker.balance
    }

    private fun getQuote(memberId: Long, stkCd: String): CoinQuote? =
        coinQuoteService.getQuotes(listOf(stkCd), cryptoHoldingSettingService.isEstimateEnabled(memberId))[stkCd]

    private fun toItem(holding: MemberHolding, quote: CoinQuote?) = ManualHoldingItem(
        id = holding.id,
        stkCd = holding.stkCd,
        stkNm = holding.stkNm,
        purPrice = holding.purPrice ?: BigDecimal.ZERO,
        quantity = holding.quantity ?: BigDecimal.ZERO,
        purAmt = holding.purAmt ?: 0,
        curPrc = quote?.price?.toPriceText() ?: "0",
        fluRt = quote?.changeRate?.let { String.format("%.2f", it * 100) } ?: "0",
        basePric = quote?.prevClose?.toPriceText() ?: "0",
        noQuote = quote == null,
        noMarket = quote == null && coinQuoteService.findMarket(holding.stkCd) == null,
        estimated = quote?.estimated ?: false,
        tradedAt = quote?.tradedAt,
    )

    private fun getMemberId(): Long {
        val userDetails = SecurityContextHolder.getContext().authentication?.principal as? CustomUserDetails
        return userDetails?.member?.id ?: throw IllegalStateException("인증 정보를 찾을 수 없습니다.")
    }
}
