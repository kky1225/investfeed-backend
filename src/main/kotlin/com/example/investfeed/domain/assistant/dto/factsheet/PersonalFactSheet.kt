package com.example.investfeed.domain.assistant.dto.factsheet

data class HoldingFact(
    val code: String,
    val name: String,
    val link: String? = null,
    val dayRate: Double? = null,
    val dayChange: Double? = null,
    val totalRate: Double? = null,
    val eval: Double? = null,
    val curPrc: Double? = null,
    val evalProfit: Double? = null,
    val qty: Double? = null,        // 보유 수량
    val purPrice: Double? = null,   // 평단
    val noQuote: Boolean = false,   // 원화 시세가 없는 코인. 가격은 "-" 로 두고 합계에서 뺀다
    val estimated: Boolean = false, // 원화 마켓에 없어 BTC·USDT 마켓 가격으로 추산한 코인
    val tradedAt: Long? = null,     // 추산한 코인의 마지막 거래 시각(epoch ms)
    val purCurrency: String? = null, // 원화가 아닌 돈으로 산 코인의 매입 화폐(BTC·USDT). totalRate 가 이 화폐 기준이다
)

/** 총 수익률(%). 손익을 아는 종목의 원금으로만 나눈다 (BTC·USDT 로 산 코인은 원화 원금을 알 수 없다) */
fun List<HoldingFact>.profitRate(): Double? {
    val rated = mapNotNull { h -> h.eval?.let { e -> h.evalProfit?.let { p -> e to p } } }
    val purAmt = rated.sumOf { (eval, profit) -> eval - profit }
    return if (purAmt > 0) rated.sumOf { (_, profit) -> profit } / purAmt * 100 else null
}

data class BrokerHoldingsFact(
    val brokerName: String,
    val currency: String,
    val eval: Double,
    val dayChange: Double?,
    val dayRate: Double?,
    val totalRate: Double?,
    val items: List<HoldingFact>,
    val failed: Boolean = false,
)

data class RealizedFact(val monthTotalWon: Long, val byBroker: List<Pair<String, Long>>)

data class PersonalFactSheet(
    val memberId: Long,
    val krBrokers: List<BrokerHoldingsFact>? = null,
    val realized: RealizedFact? = null,
    val usBrokers: List<BrokerHoldingsFact>? = null,
    val usdKrw: Double? = null,
    val coinExchanges: List<BrokerHoldingsFact>? = null,
) {
    fun krAssetDayRate(): Double? = assetDayRate(krBrokers)
    fun usAssetDayRate(): Double? = assetDayRate(usBrokers)
    fun krDayChangeWon(): Long? = krBrokers?.filter { !it.failed }?.mapNotNull { it.dayChange }?.takeIf { it.isNotEmpty() }?.sum()?.let { Math.round(it) }
    fun usDayChangeUsd(): Double? = usBrokers?.filter { !it.failed }?.mapNotNull { it.dayChange }?.takeIf { it.isNotEmpty() }?.sum()

    private fun assetDayRate(brokers: List<BrokerHoldingsFact>?): Double? {
        val ok = brokers?.filter { !it.failed } ?: return null
        if (ok.isEmpty()) return null
        val eval = ok.sumOf { it.eval }
        val change = ok.mapNotNull { it.dayChange }.sum()
        val base = eval - change
        return if (base > 0) change / base * 100 else null
    }

    fun allItems(brokers: List<BrokerHoldingsFact>?): List<HoldingFact> = brokers.orEmpty().filter { !it.failed }.flatMap { it.items }
}
