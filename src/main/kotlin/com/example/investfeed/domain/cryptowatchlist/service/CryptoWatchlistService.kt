package com.example.investfeed.domain.cryptowatchlist.service

import com.example.investfeed.domain.crypto.service.CoinQuoteService
import com.example.investfeed.domain.cryptowatchlist.dto.req.*
import com.example.investfeed.domain.cryptowatchlist.dto.res.CryptoWatchlistGroupRes
import com.example.investfeed.domain.cryptowatchlist.dto.res.CryptoWatchlistItemRes
import com.example.investfeed.domain.cryptowatchlist.entity.CryptoWatchlistGroup
import com.example.investfeed.domain.cryptowatchlist.entity.CryptoWatchlistItem
import com.example.investfeed.domain.cryptowatchlist.repository.CryptoWatchlistGroupRepository
import com.example.investfeed.domain.cryptowatchlist.repository.CryptoWatchlistItemRepository
import com.example.investfeed.upbit.websocket.client.CryptoStreamClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
class CryptoWatchlistService(
    private val groupRepository: CryptoWatchlistGroupRepository,
    private val itemRepository: CryptoWatchlistItemRepository,
    private val coinQuoteService: CoinQuoteService,
    private val cryptoStreamClient: CryptoStreamClient,
) {

    @Transactional(readOnly = true)
    fun getGroups(memberId: Long): List<CryptoWatchlistGroupRes> {
        return groupRepository.findByMemberIdOrderByDisplayOrderAsc(memberId)
            .map { CryptoWatchlistGroupRes(it.id, it.groupNm, it.displayOrder) }
    }

    fun createGroup(memberId: Long, req: CreateCryptoGroupReq): CryptoWatchlistGroupRes {
        val nextOrder = groupRepository.countByMemberId(memberId)
        val group = groupRepository.save(
            CryptoWatchlistGroup(
                memberId = memberId,
                groupNm = req.groupNm,
                displayOrder = nextOrder
            )
        )
        return CryptoWatchlistGroupRes(group.id, group.groupNm, group.displayOrder)
    }

    fun updateGroup(memberId: Long, groupId: Long, req: UpdateCryptoGroupReq) {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }
        group.groupNm = req.groupNm
    }

    fun deleteGroup(memberId: Long, groupId: Long) {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }
        itemRepository.deleteAllByGroupId(groupId)
        groupRepository.delete(group)
    }

    fun reorderGroups(memberId: Long, req: ReorderCryptoGroupsReq) {
        req.orderedIds.forEachIndexed { index, groupId ->
            val group = groupRepository.findById(groupId)
                .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
            require(group.memberId == memberId) { "접근 권한이 없습니다." }
            group.displayOrder = index
        }
    }

    @Transactional(readOnly = true)
    fun getItems(memberId: Long, groupId: Long): List<CryptoWatchlistItemRes> {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }

        val items = itemRepository.findByGroupIdOrderByDisplayOrderAsc(groupId)
            .map { CryptoWatchlistItemRes(it.id, it.market, it.koreanName) }

        if (items.isEmpty()) return items

        // 합계가 없는 화면이라 추산 금액 포함 설정과 상관없이 추산 가격을 보여 준다
        val quotes = coinQuoteService.getQuotes(items.map { it.market }, estimate = true)
        items.forEach { item ->
            val quote = quotes[item.market] ?: return@forEach
            item.tradePrice = quote.price
            item.signedChangeRate = quote.changeRate
            item.change = quote.change
            item.estimated = quote.estimated
            item.tradedAt = quote.tradedAt
        }

        return items
    }

    fun addItem(memberId: Long, groupId: Long, req: AddCryptoItemReq): CryptoWatchlistItemRes {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }
        require(!itemRepository.existsByGroupIdAndMarket(groupId, req.market)) { "이미 추가된 코인입니다." }

        val nextOrder = itemRepository.countByGroupId(groupId)
        val item = itemRepository.save(
            CryptoWatchlistItem(
                groupId = groupId,
                market = req.market,
                koreanName = req.koreanName,
                displayOrder = nextOrder
            )
        )
        return CryptoWatchlistItemRes(item.id, item.market, item.koreanName)
    }

    fun removeItem(memberId: Long, groupId: Long, itemId: Long) {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }
        itemRepository.deleteById(itemId)
    }

    fun reorderItems(memberId: Long, groupId: Long, req: ReorderCryptoItemsReq) {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }

        req.orderedIds.forEachIndexed { index, itemId ->
            val item = itemRepository.findById(itemId)
                .orElseThrow { IllegalArgumentException("코인을 찾을 수 없습니다.") }
            item.displayOrder = index
        }
    }

    fun streamItems(memberId: Long, groupId: Long) {
        val group = groupRepository.findById(groupId)
            .orElseThrow { IllegalArgumentException("그룹을 찾을 수 없습니다.") }
        require(group.memberId == memberId) { "접근 권한이 없습니다." }

        // 원화 마켓에 없는 코인은 원화 실시간 시세가 없다. 그런 코인만 구독하면 다른 화면이 쓰던 연결까지 받을 것 없는 연결로 바뀐다
        val tradeMarkets = coinQuoteService.listTradeMarkets().map { it.market }.toSet()
        val markets = itemRepository.findByGroupIdOrderByDisplayOrderAsc(groupId)
            .map { it.market }
            .filter { it in tradeMarkets }
        if (markets.isNotEmpty()) {
            cryptoStreamClient.cryptoListStream(markets)
        }
    }
}
