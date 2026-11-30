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
        private val CLASS_SHARE = Regex("^([A-Z]+)([a-z])$")        // 키움 BRKb → 토스 BRK.B
        private val PREFERRED_SHARE = Regex("^([A-Z]+)_p([a-z])$")  // 키움 MS_pa → 토스 MS-A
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
     * 그 증권사 코드 → 티커 (symbols 의 반대). 토스 보유종목처럼 증권사가 준 코드를 서비스 종목 키로 바꿀 때 쓴다.
     * 행에 없는 코드는 그대로 둔다 (증권사가 실제로 준 값이라 버리지 않는다. 행이 생기면 다음 조회부터 바뀐다)
     */
    fun tickers(brokerName: String, brokerSymbols: Collection<String>): Map<String, String> {
        val distinct = brokerSymbols.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val rows = usStockBrokerSymbolRepository.findByBrokerIdAndSymbolIn(broker(brokerName).id, distinct).groupBy { it.symbol }
        return distinct.associateWith { s -> rows[s]?.first()?.stkCd ?: s }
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
     * 키움 코드별 토스 코드. 키움 코드를 토스 표기로 바꿔(toTossSymbol) 토스 목록에 그 코드가 있을 때만 짝으로 쓴다.
     * 맞는 게 없는 종목은 결과에 없다 (그 종목은 토스 연동 회원도 키움 실시간으로 받는다).
     * 토스 코드 하나에 키움 코드가 둘 이상 맞으면 어느 쪽인지 모르니 모두 뺀다. 토스 목록을 받지 못하면 예외 (스케줄러 계정의 토스 토큰으로 부른다)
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

        val matched = kiwoomCodes.distinct()
            .mapNotNull { kiwoom -> toTossSymbol(kiwoom).takeIf { it in tossSymbols }?.let { kiwoom to it } }
            .groupBy({ (_, toss) -> toss }, { (kiwoom, _) -> kiwoom })
            .filterValues { it.size == 1 }
            .entries.associate { (toss, kiwoom) -> kiwoom.single() to toss }

        // 목록은 왔는데 하나도 안 맞으면 (코드 형식이 바뀐 경우 등) 조회 실패로 보고 기존 토스 행을 지우지 않는다
        return matched.also { check(it.isNotEmpty()) { "토스 종목코드와 맞는 종목이 없음" } }
    }

    /**
     * 키움 표기 → 토스 표기. 표기만 다른 두 형식만 바꾸고 나머지는 같은 코드로 본다 (2026-11-30 실측: 이 규칙으로 11,039종목)
     * - 클래스 주식: 소문자 접미 → 점 + 대문자 (BRKb → BRK.B)
     * - 밑줄형 우선주: _p + 소문자 → 대시 + 대문자 (MS_pa → MS-A)
     * 기호를 지우고 비교하는 식의 느슨한 맞춤은 하지 않는다 (MS-A 와 MSA 처럼 다른 회사가 같은 값이 된다)
     */
    private fun toTossSymbol(kiwoomCode: String): String =
        PREFERRED_SHARE.matchEntire(kiwoomCode)?.let { "${it.groupValues[1]}-${it.groupValues[2].uppercase()}" }
            ?: CLASS_SHARE.matchEntire(kiwoomCode)?.let { "${it.groupValues[1]}.${it.groupValues[2].uppercase()}" }
            ?: kiwoomCode

    private fun row(master: UsStockMaster, broker: Broker, symbol: String) =
        UsStockBrokerSymbol(stexTp = master.stexTp, stkCd = master.stkCd, broker = broker, symbol = symbol)

    private fun broker(name: String): Broker =
        brokerRepository.findByName(name) ?: error("증권사 정보 없음: $name")
}
