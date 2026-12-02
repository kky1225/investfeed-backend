package com.example.investfeed.domain.dividend.service

import com.example.investfeed.domain.dividend.client.EtfDividendClient
import com.example.investfeed.domain.dividend.client.StockDividendClient
import com.example.investfeed.domain.dividend.client.dto.DividendApiItem
import com.example.investfeed.domain.dividend.dto.res.StockDividendRes
import com.example.investfeed.domain.dividend.entity.StockDividend
import com.example.investfeed.domain.dividend.repository.StockDividendRepository
import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.stock.repository.StockMasterRepository
import com.example.investfeed.global.constant.RedisKeyPrefix
import com.example.investfeed.toss.market.client.TossMarketClient
import kotlinx.coroutines.runBlocking
import mu.KotlinLogging
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

@Service
class StockDividendService(
    private val stockDividendClient: StockDividendClient,
    private val etfDividendClient: EtfDividendClient,
    private val stockDividendRepository: StockDividendRepository,
    private val redisTemplate: RedisTemplate<String, String>,
    private val tossMarketClient: TossMarketClient,
    private val stockMasterRepository: StockMasterRepository,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        private val TOSS_KR_MARKETS = listOf("KOSPI", "KOSDAQ")
        private const val COMMON_SHARE_KCD = "0101"   // 배당 API 증권종목종류코드: 보통주
    }

    private val NUM_OF_ROWS = 5000
    private val YEARS_TO_KEEP = 6
    private val DISPLAY_YEAR_COUNT = 5
    private val TYPE_STOCK = "STOCK"
    private val TYPE_ETF = "ETF"
    private val MARKET_CODE_ETF = "8"

    private val FETCH_RUNNING = "RUNNING"
    private val FETCH_DONE = "DONE"
    private val FETCH_FAILED = "FAILED"
    private val FETCH_RUNNING_TTL: Duration = Duration.ofMinutes(1)   // 외부 응답 대기(최대 20초)보다 길게
    private val FETCH_FAILED_TTL: Duration = Duration.ofMinutes(10)

    /**
     * 결과 요약을 돌려준다 (성공 로그는 SchedulerLogService.execute 가 남김).
     * 토스 국내 전체 종목 목록을 받지 못하면 예외로 그날 적재를 하지 않는다 (다음 날 6년치를 다시 받으므로 하루 늦어질 뿐이다).
     * 배당 API 페이지를 전부 받은 뒤 저장하므로, 페이지가 하나라도 실패해도 그날은 저장하지 않는다.
     * 토스 키는 SecurityContext 의 계정 것을 쓴다 (스케줄러 계정)
     */
    fun collectDailyDividends(): String {
        val today = today()
        val minDvdnBasDt = minDvdnBasDt()
        val codes = StockCodeResolver(tossCodesByIsin(), stockMasterRepository.findAllStkCds().toSet())
        val existing = stockDividendRepository
            .findByTypeAndDvdnBasDtGreaterThanEqual(TYPE_STOCK, minDvdnBasDt)
            .associateBy { keyOf(it.stkCd, it.dvdnBasDt, it.scrsItmsKcd) }

        var pageNo = 1
        var totalPages = 1
        val recentItems = mutableListOf<DividendApiItem>()

        while (pageNo <= totalPages) {
            val (items, totalCount) = stockDividendClient.getDividendInfo(pageNo = pageNo, numOfRows = NUM_OF_ROWS)
            if (pageNo == 1) {
                totalPages = (totalCount + NUM_OF_ROWS - 1) / NUM_OF_ROWS
            }
            if (items.isEmpty()) break

            recentItems += items.filter { (it.dvdnBasDt ?: "") >= minDvdnBasDt }
            pageNo++
        }

        // 목록은 왔는데 배당 ISIN 과 하나도 안 맞으면 목록 형식이 바뀐 것으로 보고 저장하지 않는다 (전체 페이지를 받은 뒤 판정)
        check(recentItems.isEmpty() || recentItems.any { codes.inToss(it.isinCd) }) { "토스 국내 종목 목록이 배당 ISIN 과 하나도 맞지 않음" }
        val result = saveStockItems(recentItems, today, existing, codes)

        return "${totalPages}페이지 조회, 새로 ${result.inserted}건 저장, ${result.updated}건 갱신, 토스 목록에 없어 제외 ${codes.excludedCount}종목"
    }

    /** 토스 국내 전체 종목의 ISIN → 종목코드. 한 시장이라도 실패하거나 비어 오면 예외 (그 시장 배당이 전부 빠지지 않게) */
    private fun tossCodesByIsin(): Map<String, String> = runBlocking {
        TOSS_KR_MARKETS.flatMap { market ->
            val pairs = tossMarketClient.listedStocks(market).result.orEmpty()
                .mapNotNull { s -> s.isinCode?.takeIf { it.isNotBlank() }?.let { isin -> s.symbol?.takeIf { it.isNotBlank() }?.let { isin to it } } }
            check(pairs.isNotEmpty()) { "토스 국내 전체 종목 목록이 비어 있음: market=$market" }
            pairs
        }.toMap()
    }

    /**
     * 배당 ISIN → 서비스 종목코드(키움). ISIN 을 잘라 쓰면 구형 우선주(KR7005931001 → 005931, 실제 005935)와
     * 해외기업 KDR(KR8...)이 틀리므로 토스 목록으로 찾는다. 국내는 토스와 키움 종목코드가 같다.
     * 토스 목록에 없으면 보통주만 ISIN 가운데 6자리를 쓰고, 그 코드가 키움 종목 마스터에 있을 때만 쓴다 (나머지는 저장하지 않음)
     */
    private class StockCodeResolver(
        private val tossCodes: Map<String, String>,
        private val masterCodes: Set<String>,
    ) {
        private val excluded = mutableSetOf<String>()
        val excludedCount: Int get() = excluded.size

        fun inToss(isinCd: String?): Boolean = isinCd != null && isinCd in tossCodes

        fun resolve(item: DividendApiItem): String? {
            val isinCd = item.isinCd?.takeIf { it.isNotBlank() } ?: return null
            tossCodes[isinCd]?.let { return it }
            val fallback = isinCd.takeIf { item.scrsItmsKcd == COMMON_SHARE_KCD && it.length >= 9 }
                ?.substring(3, 9)
                ?.takeIf { it in masterCodes }
            if (fallback == null) excluded.add(isinCd)
            return fallback
        }
    }

    /** 외부에서 받은 ETF 분배금 중 새 것만 저장하고, 저장에 실패한 건수를 돌려준다 */
    private suspend fun collectEtfDividends(stkCd: String): Int {
        val today = today()
        val minDvdnBasDt = minDvdnBasDt()
        val existingDates = stockDividendRepository
            .findDvdnBasDtsByStkCdAndType(stkCd, TYPE_ETF)
            .toMutableSet()

        val items = etfDividendClient.getDividendInfo(stkCd)
        var failed = 0

        items.forEach { item ->
            try {
                val dvdnBasDt = item.date?.replace("-", "") ?: return@forEach
                if (dvdnBasDt < minDvdnBasDt) return@forEach
                if (!existingDates.add(dvdnBasDt)) return@forEach // 이미 존재 → skip

                stockDividendRepository.save(
                    StockDividend(
                        stkCd = stkCd,
                        type = TYPE_ETF,
                        basDt = today,
                        createdDt = today,
                        dvdnBasDt = dvdnBasDt,
                        stckGenrDvdnAmt = item.amount?.toString(),
                        stckDvdnRcdNm = "분배금",
                    )
                )
            } catch (e: Exception) {
                failed++
                log.failure(e) { "ETF 분배금 저장 실패: stkCd=$stkCd, date=${item.date}" }
            }
        }
        return failed
    }

    suspend fun getDividendList(stkCd: String, marketCode: String? = null): List<StockDividendRes> {
        val cleanStkCd = stkCd.substringBefore("_")

        // marketCode가 8이면 ETF → 볼 때 외부에서 받아 온다 (성공은 하루 1회, 실패는 10분 뒤 재시도)
        if (marketCode == MARKET_CODE_ETF) {
            refreshEtfDividendsIfDue(cleanStkCd)
        }

        val minDvdnBasDt = minDvdnBasDt()
        val dividends = stockDividendRepository.findByStkCdAndDvdnBasDtGreaterThanEqualAndStckDvdnRcdNmNotOrderByDvdnBasDtDesc(
            stkCd = cleanStkCd,
            dvdnBasDt = minDvdnBasDt,
            stckDvdnRcdNm = "무배당",
        )

        val recentYears = dividends
            .mapNotNull { it.dvdnBasDt?.substring(0, 4) }
            .distinct()
            .sortedDescending()
            .take(DISPLAY_YEAR_COUNT)
            .toSet()

        return dividends
            .filter { it.dvdnBasDt?.substring(0, 4) in recentYears }
            .map { it.toRes() }
    }

    private data class SaveResult(val inserted: Int, val updated: Int)

    /**
     * 새 배당은 저장하고, 이미 있는 배당은 내용이 바뀌었을 때만 API 값으로 갱신한다 (금액이 정해지기 전 0원으로 저장된 배당 등).
     * API 의 basDt 는 같은 배당도 매일 바뀌므로 비교하지 않고 갱신할 때만 함께 바꾸며, 처음 저장한 날(createdDt)은 그대로 둔다.
     * 한 응답에 같은 배당이 여러 행이면 basDt 가 가장 늦은 행(같으면 금액이 있는 행)을 쓴다
     */
    private fun saveStockItems(
        items: List<DividendApiItem>,
        today: String,
        existing: Map<String, StockDividend>,
        codes: StockCodeResolver,
    ): SaveResult {
        val latestByKey = items
            .mapNotNull { item -> codes.resolve(item)?.let { stkCd -> stkCd to item } }
            .groupBy { (stkCd, item) -> keyOf(stkCd, item.dvdnBasDt, item.scrsItmsKcd) }
            .mapValues { (_, rows) -> rows.maxWith(compareBy({ it.second.basDt ?: "" }, { it.second.hasAmount() })) }

        var inserted = 0
        var updated = 0
        latestByKey.forEach { (key, row) ->
            val (stkCd, item) = row
            try {
                val old = existing[key]
                if (old == null) {
                    stockDividendRepository.save(item.toEntity(stkCd, createdDt = today))
                    inserted++
                } else {
                    val new = item.toEntity(stkCd, createdDt = old.createdDt, id = old.id)
                    if (new.content() != old.content()) {
                        stockDividendRepository.save(new)
                        updated++
                    }
                }
            } catch (e: Exception) {
                log.failure(e) { "배당 정보 저장 실패: isinCd=${item.isinCd}" }
            }
        }
        return SaveResult(inserted, updated)
    }

    private fun keyOf(stkCd: String, dvdnBasDt: String?, scrsItmsKcd: String?) = "$stkCd|${dvdnBasDt ?: ""}|${scrsItmsKcd ?: ""}"

    private fun DividendApiItem.hasAmount() = stckGenrDvdnAmt?.toBigDecimalOrNull()?.let { it.signum() != 0 } == true

    /** id 를 주면 그 행을 갱신한다 (save 가 merge) */
    private fun DividendApiItem.toEntity(stkCd: String, createdDt: String?, id: Long = 0) = StockDividend(
        id = id,
        stkCd = stkCd,
        type = TYPE_STOCK,
        basDt = basDt ?: "",
        createdDt = createdDt,
        crno = crno,
        isinCd = isinCd,
        stckIssuCmpyNm = stckIssuCmpyNm,
        isinCdNm = isinCdNm,
        scrsItmsKcd = scrsItmsKcd,
        scrsItmsKcdNm = scrsItmsKcdNm,
        stckParPrc = stckParPrc,
        stckStacMd = stckStacMd,
        dvdnBasDt = dvdnBasDt,
        cashDvdnPayDt = cashDvdnPayDt,
        stckHndvDt = stckHndvDt,
        stckDvdnRcd = stckDvdnRcd,
        stckDvdnRcdNm = stckDvdnRcdNm,
        stckGenrDvdnAmt = stckGenrDvdnAmt,
        stckGrdnDvdnAmt = stckGrdnDvdnAmt,
        stckGenrCashDvdnRt = stckGenrCashDvdnRt,
        stckGenrDvdnRt = stckGenrDvdnRt,
        cashGrdnDvdnRt = cashGrdnDvdnRt,
        stckGrdnDvdnRt = stckGrdnDvdnRt,
    )

    /** 갱신 여부를 가르는 내용 항목 (id·type·basDt·createdDt 제외) */
    private fun StockDividend.content() = listOf(
        stkCd, crno, isinCd, stckIssuCmpyNm, isinCdNm, scrsItmsKcd, scrsItmsKcdNm, stckParPrc, stckStacMd,
        dvdnBasDt, cashDvdnPayDt, stckHndvDt, stckDvdnRcd, stckDvdnRcdNm,
        stckGenrDvdnAmt, stckGrdnDvdnAmt, stckGenrCashDvdnRt, stckGenrDvdnRt, cashGrdnDvdnRt, stckGrdnDvdnRt,
    )

    /**
     * ETF 분배금을 외부에서 받아 저장한다. 새 분배금이 없어도 성공하면 그날은 다시 부르지 않고,
     * 실패하면 10분 동안 부르지 않는다. 실패해도 화면은 막지 않고 이미 저장된 분배금으로 응답한다.
     * 키를 먼저 잡아 같은 종목 요청이 동시에 들어와도 외부 호출은 한 번만 나간다
     */
    private suspend fun refreshEtfDividendsIfDue(stkCd: String) {
        val key = "${RedisKeyPrefix.ETF_DIVIDEND_FETCH.prefix}$stkCd"
        val ops = redisTemplate.opsForValue()
        if (ops.setIfAbsent(key, FETCH_RUNNING, FETCH_RUNNING_TTL) != true) return

        val failedSaves = try {
            collectEtfDividends(stkCd)
        } catch (e: CancellationException) {
            redisTemplate.delete(key)   // 요청이 끊겨 중단된 것은 실패로 치지 않는다
            throw e
        } catch (e: Exception) {
            log.failure(e) { "ETF 분배금 수집 실패, 저장된 분배금으로 응답: stkCd=$stkCd" }
            ops.set(key, FETCH_FAILED, FETCH_FAILED_TTL)
            return
        }
        // 일부라도 저장하지 못했으면 그날 다시 받을 수 있게 실패로 둔다
        if (failedSaves > 0) ops.set(key, FETCH_FAILED, FETCH_FAILED_TTL) else ops.set(key, FETCH_DONE, untilMidnight())
    }

    private fun untilMidnight(): Duration {
        val now = LocalDateTime.now()
        return Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).coerceAtLeast(Duration.ofSeconds(1))
    }

    private fun today() = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
    private fun minDvdnBasDt() = LocalDate.now().minusYears(YEARS_TO_KEEP.toLong())
        .format(DateTimeFormatter.ofPattern("yyyyMMdd"))

    private fun StockDividend.toRes() = StockDividendRes(
        dvdnBasDt = dvdnBasDt,
        stckDvdnRcdNm = stckDvdnRcdNm,
        stckGenrDvdnAmt = stckGenrDvdnAmt,
        cashDvdnPayDt = cashDvdnPayDt,
    )
}
