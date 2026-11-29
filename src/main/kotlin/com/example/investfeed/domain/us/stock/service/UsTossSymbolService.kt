package com.example.investfeed.domain.us.stock.service

import com.example.investfeed.domain.us.stock.repository.UsStockMasterRepository
import com.example.investfeed.toss.market.client.TossMarketClient
import kotlinx.coroutines.runBlocking
import org.springframework.stereotype.Service

/**
 * 키움 미국 종목코드 ↔ 토스 종목코드.
 * 키움은 클래스 주식을 BRKb 처럼 적고 토스는 다른 표기를 쓴다. 키움 코드를 토스에 그대로 보내면 404 가 난다.
 * 종목 마스터 적재 때 토스 전체 종목 목록과 맞춰 us_stock_master.toss_symbol 에 저장하고, 토스를 부르는 곳은 그 값을 쓴다.
 */
@Service
class UsTossSymbolService(
    private val tossMarketClient: TossMarketClient,
    private val usStockMasterRepository: UsStockMasterRepository,
) {
    companion object {
        private val MARKETS = listOf("NYSE", "NASDAQ", "AMEX", "US_ETC")
        private val REQUIRED_MARKETS = setOf("NYSE", "NASDAQ")
    }

    /**
     * 키움 코드별 토스 코드. 토스 목록에 같은 코드가 있으면 그대로, 없으면 기호를 빼고 대문자로 맞춰 하나만 맞을 때 쓴다.
     * 맞는 게 없는 종목은 결과에 없다. 토스 목록을 받지 못하면 예외 (스케줄러 계정의 토스 토큰으로 부른다)
     */
    fun matchAll(kiwoomCodes: Collection<String>): Map<String, String> {
        val tossSymbols = runBlocking {
            MARKETS.flatMap { market ->
                val symbols = tossMarketClient.listedStocks(market).result.orEmpty().mapNotNull { it.symbol }
                // 큰 거래소가 비어 오면 조회 실패로 본다 (그대로 쓰면 그 거래소 종목의 토스 코드가 전부 지워진다)
                check(symbols.isNotEmpty() || market !in REQUIRED_MARKETS) { "토스 전체 종목 목록이 비어 있음: market=$market" }
                symbols
            }
        }.toSet()

        val codes = kiwoomCodes.distinct()
        val exact = codes.filter { it in tossSymbols }.associateWith { it }
        // 정확히 맞은 토스 코드는 다른 키움 코드에 다시 주지 않는다 (ABCW 와 ABCw 가 같은 코드를 받지 않게)
        val byNormalized = (tossSymbols - exact.values.toSet()).groupBy(::normalize)
            .filterValues { it.size == 1 }
            .mapValues { it.value.single() }
        val normalized = codes.filter { it !in exact }
            .groupBy(::normalize)
            .filterValues { it.size == 1 }   // 키움 쪽도 정규화 결과가 하나일 때만
            .mapNotNull { (key, sameCodes) -> byNormalized[key]?.let { sameCodes.single() to it } }
            .toMap()

        return exact + normalized
    }

    /**
     * 티커 → 토스 코드. 키움 마스터에 있는데 토스 코드가 없는 종목은 결과에 없다 (토스를 부르지 않는다).
     * 마스터에 없는 티커는 그대로 쓴다 (토스 보유종목처럼 이미 토스 코드로 들어온 값)
     */
    fun tossSymbols(tickers: Collection<String>): Map<String, String> {
        val distinct = tickers.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val masters = usStockMasterRepository.findByStkCdIn(distinct).groupBy { it.stkCd }
        return distinct.mapNotNull { t ->
            val rows = masters[t] ?: return@mapNotNull t to t
            rows.firstNotNullOfOrNull { it.tossSymbol }?.let { t to it }
        }.toMap()
    }

    private fun normalize(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }
}
