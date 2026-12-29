package com.example.investfeed.domain.holding.service

import com.example.investfeed.common.util.toPriceText
import com.example.investfeed.domain.auth.repository.MemberApiKeyRepository
import com.example.investfeed.domain.holding.dto.req.HoldingReorderReq
import com.example.investfeed.domain.holding.dto.req.HoldingStreamReq
import com.example.investfeed.domain.holding.dto.res.HoldingItem
import com.example.investfeed.domain.holding.dto.res.HoldingListRes
import com.example.investfeed.domain.holding.repository.BrokerRepository
import com.example.investfeed.domain.holding.repository.MemberHoldingRepository
import com.example.investfeed.domain.security.CustomUserDetails
import com.example.investfeed.upbit.holding.client.CryptoHoldingClient
import com.example.investfeed.upbit.market.client.MarketClient
import com.example.investfeed.upbit.ticker.client.TickerClient
import com.example.investfeed.upbit.websocket.client.CryptoStreamClient
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class CryptoHoldingService(
    private val cryptoHoldingClient: CryptoHoldingClient,
    private val cryptoStreamClient: CryptoStreamClient,
    private val tickerClient: TickerClient,
    private val marketClient: MarketClient,
    private val memberHoldingSyncService: MemberHoldingSyncService,
    private val brokerRepository: BrokerRepository,
    private val memberHoldingRepository: MemberHoldingRepository,
    private val memberApiKeyRepository: MemberApiKeyRepository,
) {

    fun listCryptoHoldings(): HoldingListRes {
        val loginId = getLoginId() ?: throw IllegalStateException("인증 정보를 찾을 수 없습니다.")
        val memberId = getMemberId() ?: throw IllegalStateException("인증 정보를 찾을 수 없습니다.")

        val upbitBroker = brokerRepository.findByName("업비트")
            ?: throw IllegalArgumentException("업비트 거래소를 찾을 수 없습니다.")

        val apiKey = memberApiKeyRepository.findByMemberLoginIdAndBrokerId(loginId, upbitBroker.id)
            ?: throw IllegalArgumentException("업비트 API Key가 등록되지 않았습니다.")

        val accounts = cryptoHoldingClient.getAccounts(apiKey.appKey, apiKey.secretKey)

        // KRW 잔액과 코인 보유 분리
        val krwAccount = accounts.firstOrNull { it.currency == "KRW" }
        val coinAccounts = accounts.filter { it.currency != "KRW" && it.unit_currency == "KRW" }

        if (coinAccounts.isEmpty()) {
            // DB 동기화 (전부 매도된 경우)
            memberHoldingSyncService.sync(memberId, emptyList(), upbitBroker)

            return HoldingListRes(
                totPurAmt = "0",
                totEvltAmt = "0",
                totEvltPl = "0",
                totPrftRt = "0",
                balance = krwAccount?.balance ?: "0",
                holdingList = emptyList()
            )
        }

        val coinNames = marketClient.getCoinNames()
        val tickerMap = tickerClient.getKrwTickers()

        var totPurAmt = 0.0
        var totEvltAmt = 0.0

        val holdingList = coinAccounts.mapNotNull { account ->
            val currency = account.currency ?: return@mapNotNull null
            val market = "KRW-$currency"
            val ticker = tickerMap[market]
            val noQuote = ticker?.trade_price == null

            val balance = account.balance?.toDoubleOrNull() ?: 0.0
            val locked = account.locked?.toDoubleOrNull() ?: 0.0
            val totalQty = balance + locked
            val avgBuyPrice = account.avg_buy_price?.toDoubleOrNull() ?: 0.0
            val curPrice = ticker?.trade_price ?: 0.0
            val prevClosePrice = ticker?.prev_closing_price ?: 0.0

            val purAmt = avgBuyPrice * totalQty
            val evltAmt = curPrice * totalQty
            // 시세가 없으면 가치를 알 수 없으므로 손익을 내지 않고 원금도 합계에서 뺀다
            val evltPl = if (noQuote) 0.0 else evltAmt - purAmt
            val prftRt = if (purAmt > 0) (evltPl / purAmt) * 100 else 0.0

            if (!noQuote) {
                totPurAmt += purAmt
                totEvltAmt += evltAmt
            }

            HoldingItem(
                stkCd = market,
                stkNm = currency, // 저장된 이름으로 아래에서 바꾼다
                curPrc = curPrice.toPriceText(),
                // 평균 단가는 나눗셈 값이라 소수가 길다. 100원 이상은 원 단위로 적는다
                purPric = if (avgBuyPrice >= 100) avgBuyPrice.toLong().toString() else avgBuyPrice.toPriceText(),
                purAmt = purAmt.toLong().toString(),
                evltAmt = evltAmt.toLong().toString(),
                evltvPrft = evltPl.toLong().toString(),
                prftRt = if (noQuote) "-" else String.format("%.2f", prftRt),
                rmndQty = String.format("%.8f", totalQty),
                possRt = "0",
                predClosePric = prevClosePrice.toPriceText(),
                noQuote = noQuote,
            )
        }

        // 보유 비중 계산
        val holdingListWithPossRt = holdingList.map { item ->
            val evltAmt = item.evltAmt.toDoubleOrNull() ?: 0.0
            val possRt = if (totEvltAmt > 0) (evltAmt / totEvltAmt) * 100 else 0.0
            item.copy(possRt = String.format("%.2f", possRt))
        }

        val totEvltPl = totEvltAmt - totPurAmt
        val totPrftRt = if (totPurAmt > 0) (totEvltPl / totPurAmt) * 100 else 0.0

        // DB 동기화
        memberHoldingSyncService.syncCoins(
            memberId = memberId,
            currencies = coinAccounts.mapNotNull { it.currency },
            coinNames = coinNames,
            broker = upbitBroker
        )

        // 사용자 정렬 순서 반영
        val memberHoldings = memberHoldingRepository.findByMemberIdAndBrokerIdOrderByDisplayOrderAsc(memberId, upbitBroker.id)
        val holdingMap = holdingListWithPossRt.associateBy { it.stkCd }
        val sortedHoldingList = memberHoldings.mapNotNull { mh ->
            holdingMap[mh.stkCd]?.copy(id = mh.id, stkNm = mh.stkNm)
        }

        return HoldingListRes(
            totPurAmt = totPurAmt.toLong().toString(),
            totEvltAmt = totEvltAmt.toLong().toString(),
            totEvltPl = totEvltPl.toLong().toString(),
            totPrftRt = String.format("%.2f", totPrftRt),
            balance = krwAccount?.balance ?: "0",
            holdingList = sortedHoldingList
        )
    }

    fun streamCryptoHoldings(req: HoldingStreamReq) {
        cryptoStreamClient.cryptoListStream(req.items)
    }

    @Transactional
    fun reorderCryptoHoldings(req: HoldingReorderReq) {
        val memberId = getMemberId() ?: throw IllegalStateException("인증 정보를 찾을 수 없습니다.")
        req.orderedIds.forEachIndexed { index, holdingId ->
            val holding = memberHoldingRepository.findByMemberIdAndId(memberId, holdingId)
                ?: throw IllegalArgumentException("보유코인을 찾을 수 없습니다.")
            holding.displayOrder = index
        }
    }

    private fun getLoginId(): String? {
        val userDetails = SecurityContextHolder.getContext().authentication?.principal as? CustomUserDetails
        return userDetails?.username
    }

    private fun getMemberId(): Long? {
        val userDetails = SecurityContextHolder.getContext().authentication?.principal as? CustomUserDetails
        return userDetails?.member?.id
    }
}
