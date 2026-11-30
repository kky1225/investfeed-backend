package com.example.investfeed.domain.us.stock.service

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.holding.entity.Broker
import com.example.investfeed.domain.holding.repository.BrokerRepository
import com.example.investfeed.domain.us.stock.dto.result.TossSymbolSyncResult
import com.example.investfeed.domain.us.stock.entity.UsStockBrokerSymbol
import com.example.investfeed.domain.us.stock.entity.UsStockMaster
import com.example.investfeed.domain.us.stock.repository.UsStockBrokerSymbolRepository
import com.example.investfeed.toss.market.client.TossMarketClient
import kotlinx.coroutines.runBlocking
import mu.KotlinLogging
import org.springframework.stereotype.Service

/**
 * 미국 종목의 증권사별 종목코드 (us_stock_broker_symbol).
 * 서비스 종목 키(stk_cd, 지금은 키움 표기)를 그 증권사 API 에 보낼 코드로 바꾼다. 키움 BRKb 를 토스에 그대로 보내면 404 가 난다.
 */
@Service
class UsBrokerSymbolService(
    private val tossMarketClient: TossMarketClient,
    private val brokerRepository: BrokerRepository,
    private val usStockBrokerSymbolRepository: UsStockBrokerSymbolRepository,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        const val KIWOOM = "키움증권"
        const val TOSS = "토스증권"
        private val TOSS_MARKETS = listOf("NYSE", "NASDAQ", "AMEX", "US_ETC")
        private val TOSS_REQUIRED_MARKETS = setOf("NYSE", "NASDAQ")
    }

    /**
     * 티커 → 그 증권사 코드. 마스터에 있는 종목인데 그 증권사 행이 없으면 결과에 없다 (그 증권사를 부르지 않는다).
     * 행이 하나도 없는 티커는 그대로 쓴다 (토스 보유종목처럼 이미 그 증권사 코드로 들어온 값)
     */
    fun symbols(brokerName: String, tickers: Collection<String>): Map<String, String> {
        val distinct = tickers.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val broker = broker(brokerName)
        val rows = usStockBrokerSymbolRepository.findByBrokerIdAndStkCdIn(broker.id, distinct).groupBy { it.stkCd }
        val known = usStockBrokerSymbolRepository.findByBrokerIdAndStkCdIn(broker(KIWOOM).id, distinct).map { it.stkCd }.toSet()
        return distinct.mapNotNull { t ->
            rows[t]?.first()?.let { t to it.symbol } ?: (t to t).takeIf { t !in known }
        }.toMap()
    }

    /**
     * 마스터 적재 때 부른다 (같은 트랜잭션). 키움 행은 마스터와 함께 매번 바꾸고, 토스 행은 토스 목록을 받은 날만 바꾼다.
     * 받지 못한 날은 토스 행을 건드리지 않는다 (받은 적이 없으면 비어 있고, 그동안 토스 쪽 조회는 하지 않는다)
     */
    fun replaceSymbols(masters: List<UsStockMaster>): TossSymbolSyncResult {
        val kiwoom = broker(KIWOOM)
        usStockBrokerSymbolRepository.deleteAllByBrokerId(kiwoom.id)
        usStockBrokerSymbolRepository.saveAll(masters.map { row(it, kiwoom, it.stkCd) })

        val toss = broker(TOSS)
        val matched = try {
            matchToss(masters.map { it.stkCd })
        } catch (e: Exception) {
            log.failure(e) { "토스 종목코드 적재 실패" }   // 목록 조회 실패 또는 맞는 종목 0건 (사유는 예외 메시지)
            return TossSymbolSyncResult(matched = 0, failed = true)
        }

        usStockBrokerSymbolRepository.deleteAllByBrokerId(toss.id)
        val tossRows = masters.mapNotNull { m -> matched[m.stkCd]?.let { row(m, toss, it) } }
        usStockBrokerSymbolRepository.saveAll(tossRows)
        return TossSymbolSyncResult(matched = tossRows.size, failed = false)
    }

    /**
     * 토스 목록을 한 번도 받지 못했는지 (테이블을 새로 만들었거나 그 뒤 조회가 계속 실패한 경우).
     * 기동 시 다시 적재할지, 토스 연동 회원의 미국 시세를 토스 대신 키움으로 받을지 판단한다
     */
    fun tossSymbolsMissing(): Boolean = !usStockBrokerSymbolRepository.existsByBrokerId(broker(TOSS).id)

    /**
     * 키움 코드별 토스 코드. 토스 목록에 같은 코드가 있으면 그대로, 없으면 기호를 빼고 대문자로 맞춰 하나만 맞을 때 쓴다.
     * 맞는 게 없는 종목은 결과에 없다. 토스 목록을 받지 못하면 예외 (스케줄러 계정의 토스 토큰으로 부른다)
     */
    private fun matchToss(kiwoomCodes: Collection<String>): Map<String, String> {
        val tossSymbols = runBlocking {
            TOSS_MARKETS.flatMap { market ->
                val symbols = tossMarketClient.listedStocks(market).result.orEmpty().mapNotNull { it.symbol }
                // 큰 거래소가 비어 오면 조회 실패로 본다 (그대로 쓰면 그 거래소 종목의 토스 코드가 전부 지워진다)
                check(symbols.isNotEmpty() || market !in TOSS_REQUIRED_MARKETS) { "토스 전체 종목 목록이 비어 있음: market=$market" }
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

        // 목록은 왔는데 하나도 안 맞으면 (코드 형식이 바뀐 경우 등) 조회 실패로 보고 기존 토스 행을 지우지 않는다
        return (exact + normalized).also { check(it.isNotEmpty()) { "토스 종목코드와 맞는 종목이 없음" } }
    }

    private fun row(master: UsStockMaster, broker: Broker, symbol: String) =
        UsStockBrokerSymbol(stexTp = master.stexTp, stkCd = master.stkCd, broker = broker, symbol = symbol)

    private fun broker(name: String): Broker =
        brokerRepository.findByName(name) ?: error("증권사 정보 없음: $name")

    private fun normalize(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }
}
