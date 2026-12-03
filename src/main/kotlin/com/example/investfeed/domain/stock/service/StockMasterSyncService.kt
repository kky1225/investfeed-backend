package com.example.investfeed.domain.stock.service

import com.example.investfeed.domain.stock.dto.req.StockInfoListReq
import com.example.investfeed.domain.stock.entity.StockMaster
import com.example.investfeed.domain.stock.repository.StockMasterRepository
import com.example.investfeed.kiwoom.stock.client.StockClient
import com.example.investfeed.toss.market.client.TossMarketClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import kotlinx.coroutines.runBlocking

@Service
class StockMasterSyncService(
    private val stockClient: StockClient,
    private val stockMasterRepository: StockMasterRepository,
    private val tossMarketClient: TossMarketClient,
) {

    companion object {
        // 0:코스피, 10:코스닥, 8:ETF, 60:ETN
        private val MARKET_TYPES = listOf("0", "10", "8", "60")
        private val TOSS_KR_MARKETS = listOf("KOSPI", "KOSDAQ")
    }

    /** 키움 국내 목록으로 마스터를 새로 넣는다. ISIN 은 종목코드별로 이전 값을 이어받는다 (채우는 건 [refreshIsins]) */
    @Transactional
    fun syncAll(): Int {
        val isinByCode = stockMasterRepository.findAll().mapNotNull { m -> m.isin?.let { m.stkCd to it } }.toMap()
        val masters = MARKET_TYPES
            .flatMap { mrktTp ->
                (runBlocking { stockClient.stockInfoList(StockInfoListReq(mrkt_tp = mrktTp)) }.list ?: emptyList())
                    .map { mrktTp to it }
            }
            .distinctBy { (_, item) -> item.code }
            .mapNotNull { (mrktTp, item) ->
                val code = item.code ?: return@mapNotNull null
                val name = item.name ?: return@mapNotNull null
                StockMaster(
                    stkCd = code,
                    stkNm = name,
                    mrktTp = mrktTp,
                    mrktNm = if (item.marketName == "거래소") "코스피" else item.marketName,
                    upNm = item.upName,
                    isin = isinByCode[code],
                )
            }

        stockMasterRepository.deleteAllInBatch()
        stockMasterRepository.saveAll(masters)

        return masters.size
    }

    /**
     * 토스 국내 전체 종목 목록(KOSPI·KOSDAQ)의 ISIN 을 종목코드가 같은 마스터 행에 채우고, 토스 목록과 맞은 행 수를 돌려준다.
     * 국내는 토스와 키움 종목코드가 같다. 토스 목록에 없는 종목(키움에만 있는 ETN 등)은 ISIN 을 비운다.
     * 한 시장이라도 받지 못하거나 비어 오거나 마스터와 하나도 맞지 않으면 예외 — 저장된 ISIN 은 그대로 둔다.
     * 토스 키는 SecurityContext 의 계정 것을 쓴다 (스케줄러 계정)
     */
    fun refreshIsins(): Int {
        val isinByCode = runBlocking {
            TOSS_KR_MARKETS.flatMap { market ->
                val pairs = tossMarketClient.listedStocks(market).result.orEmpty()
                    .mapNotNull { s -> s.symbol?.takeIf { it.isNotBlank() }?.let { code -> s.isinCode?.takeIf { it.isNotBlank() }?.let { code to it } } }
                check(pairs.isNotEmpty()) { "토스 국내 전체 종목 목록이 비어 있음: market=$market" }
                pairs
            }
        }.toMap()

        val masters = stockMasterRepository.findAll()
        val matched = masters.count { it.stkCd in isinByCode }
        check(matched > 0) { "토스 국내 종목 목록이 종목 마스터와 하나도 맞지 않음" }

        // 토스 목록에 없는 종목은 남아 있던 ISIN 을 비운다
        val changed = masters.filter { it.isin != isinByCode[it.stkCd] }
        changed.forEach { it.isin = isinByCode[it.stkCd] }
        stockMasterRepository.saveAll(changed)
        return matched
    }
}
