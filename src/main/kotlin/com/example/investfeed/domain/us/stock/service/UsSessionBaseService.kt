package com.example.investfeed.domain.us.stock.service

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.holding.dto.res.HoldingItem
import com.example.investfeed.global.constant.RedisKeyPrefix
import com.example.investfeed.toss.auth.service.TossAuthClient
import com.example.investfeed.toss.market.client.TossMarketClient
import com.example.investfeed.toss.market.dto.res.TossMarketSession
import com.example.investfeed.toss.market.dto.res.TossUsMarketCalendar
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import mu.KotlinLogging
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.coroutines.cancellation.CancellationException

@Service
class UsSessionBaseService(
    private val tossAuthClient: TossAuthClient,
    private val tossMarketClient: TossMarketClient,
    private val usBrokerSymbolService: UsBrokerSymbolService,
    private val redisTemplate: RedisTemplate<String, String>,
) {
    private val log = KotlinLogging.logger {}

    enum class ExtSession(val label: String) { DAY("데이마켓"), PRE("프리마켓"), AFTER("애프터마켓") }

    data class SessionBase(val session: ExtSession, val baseDate: LocalDate, val closes: Map<String, Double>)

    private data class CurrentSession(val session: ExtSession, val baseDate: LocalDate, val cacheable: Boolean)

    /** 전일대비 (키움 미국 실시간 체결가 FE 와 같은 부호 포함 문자열): 현재가·전일대비·등락율·전일대비기호 */
    data class PriceChange(val curPrc: String, val predPre: String, val fluRt: String, val predPreSig: String) {
        companion object {
            fun of(cur: Double, prevClose: Double): PriceChange {
                val diff = cur - prevClose
                val sign = when {
                    diff > 0 -> "+"
                    diff < 0 -> "-"
                    else -> ""
                }
                return PriceChange(
                    curPrc = sign + fmt(cur, 4),
                    predPre = sign + fmt(abs(diff), 4),
                    fluRt = sign + fmt(abs(diff / prevClose * 100), 2),
                    predPreSig = when { diff > 0 -> "2"; diff < 0 -> "5"; else -> "3" },
                )
            }

            private fun fmt(v: Double, scale: Int): String = String.format(Locale.US, "%.${scale}f", v)
        }
    }

    companion object {
        private val NY: ZoneId = ZoneId.of("America/New_York")
        private val PREFIX = RedisKeyPrefix.US_REGULAR_CLOSE.prefix
        private val CALENDAR_TTL: Duration = Duration.ofMinutes(10)   // 장 운영 정보는 회원과 무관해 공유
        private val CLOSE_TTL: Duration = Duration.ofDays(3)          // 공식 종가는 바뀌지 않는다
        private val MISSING_TTL: Duration = Duration.ofHours(1)       // 토스에 없는 종목은 잠시 다시 묻지 않는다
        private val AFTER_SETTLE: Duration = Duration.ofMinutes(30)   // 장 마감 직후엔 일봉 종가 확정 전일 수 있어 저장하지 않는다
        private const val MISSING = "-"
        private const val CANDLE_COUNT = 3
    }

    @Volatile
    private var calendarCache: Pair<Instant, TossUsMarketCalendar>? = null

    /** 토스 연동 회원만. 미연동·정규장·휴장이면 null. 종목별 기준 종가는 병렬로 받는다 (처음 한 번만 토스 호출, 이후 Redis) */
    suspend fun currentBases(stkCds: Collection<String>): SessionBase? {
        val loginId = tossAuthClient.currentLoginIdOrNull() ?: return null
        if (!tossAuthClient.hasApiKey(loginId)) return null
        if (usBrokerSymbolService.tossSymbolsMissing()) return null   // 실시간도 키움으로 받는 동안은 미연동 회원과 같게
        // _US 접미어만 뗀다. BAC_pe 같은 우선주 티커의 밑줄은 종목코드의 일부다
        val tickers = stkCds.map { it.removeSuffix("_US").trim() }.filter { it.isNotBlank() }.distinct()
        if (tickers.isEmpty()) return null

        val current = currentSession() ?: return null
        val tossSymbols = usBrokerSymbolService.symbols(UsBrokerSymbolService.TOSS, tickers)
        val closes = coroutineScope {
            tickers.map { t -> async { regularClose(t, tossSymbols[t], current.baseDate, current.cacheable)?.let { t to it } } }.awaitAll()
        }.filterNotNull().toMap()
        return SessionBase(current.session, current.baseDate, closes)
    }

    suspend fun withSessionBase(items: List<HoldingItem>): List<HoldingItem> {
        val base = currentBases(items.mapNotNull { it.usStkCd }) ?: return items
        return items.map { item ->
            item.usStkCd?.let { item.copy(sessionLabel = base.session.label, regularClose = base.closes[it]) } ?: item
        }
    }

    /**
     * 토스 실시간 전일대비 기준 종가. 거래일(데이마켓 시작 ~ 애프터마켓 종료)마다 직전 영업일 정규장 종가를 쓴다.
     * 토스 연동 회원 문맥에서만 부른다 (그 회원 토큰으로 받는다)
     */
    suspend fun streamCloses(tickers: Collection<String>): Map<String, Double> {
        if (usBrokerSymbolService.tossSymbolsMissing()) return emptyMap()   // 실시간이 키움이면 첫 시세도 키움 기준
        val now = Instant.now()
        val cal = calendar(now) ?: return emptyMap()
        val days = listOfNotNull(cal.previousBusinessDay, cal.today, cal.nextBusinessDay).mapNotNull { day ->
            val date = day.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
            val start = listOfNotNull(day.dayMarket, day.preMarket, day.regularMarket, day.afterMarket).mapNotNull { it.start() }.minOrNull()
                ?: return@mapNotNull null   // 휴장일
            date to start
        }
        val i = days.indexOfLast { (_, start) -> !start.isAfter(now) }
        if (i < 1) return emptyMap()
        val baseDate = days[i - 1].first

        val tossSymbols = usBrokerSymbolService.symbols(UsBrokerSymbolService.TOSS, tickers)
        return coroutineScope {
            tickers.distinct().map { t -> async { regularClose(t, tossSymbols[t], baseDate, cacheable = true)?.let { t to it } } }.awaitAll()
        }.filterNotNull().toMap()
    }

    /**
     * 화면 첫 시세의 전일대비를 토스 실시간과 같은 기준(streamCloses)으로 다시 계산한다. 키 = 입력 종목코드.
     * 키움 등락률은 데이·프리마켓에 직전 정규장 하루 등락률이라, 첫 체결이 오기 전까지 실시간 값과 달라 보인다.
     * 토스 연동 회원 문맥에서만 값이 있다 (미연동·기준 종가 없음이면 빈 맵).
     * 부가 보정이라 실패해도 화면·비서 응답을 막지 않고 빈 맵으로 키움 값을 쓰게 한다
     */
    suspend fun streamPriceChanges(prices: Map<String, Double?>): Map<String, PriceChange> = try {
        val loginId = tossAuthClient.currentLoginIdOrNull()
        val valid = prices.filterValues { it != null && it > 0 }.mapValues { it.value!! }
        if (loginId == null || valid.isEmpty() || !tossAuthClient.hasApiKey(loginId)) {
            emptyMap()
        } else {
            val closes = streamCloses(valid.keys.map { it.removeSuffix("_US").trim() })
            valid.mapNotNull { (stkCd, cur) ->
                closes[stkCd.removeSuffix("_US").trim()]?.let { stkCd to PriceChange.of(cur, it) }
            }.toMap()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.failure(e) { "미국 토스 기준 등락률 계산 실패" }
        emptyMap()
    }

    private suspend fun currentSession(now: Instant = Instant.now()): CurrentSession? {
        val cal = calendar(now) ?: return null
        val days = listOfNotNull(cal.previousBusinessDay, cal.today, cal.nextBusinessDay)
        days.forEachIndexed { i, day ->
            val date = day.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@forEachIndexed
            val prevDate = days.getOrNull(i - 1)?.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            when {
                day.afterMarket.contains(now) -> {
                    val settled = day.afterMarket?.start()?.plus(AFTER_SETTLE)?.isBefore(now) == true
                    return CurrentSession(ExtSession.AFTER, date, settled)
                }
                day.dayMarket.contains(now) -> return prevDate?.let { CurrentSession(ExtSession.DAY, it, true) }
                day.preMarket.contains(now) -> return prevDate?.let { CurrentSession(ExtSession.PRE, it, true) }
            }
        }
        return null
    }

    private suspend fun calendar(now: Instant): TossUsMarketCalendar? {
        calendarCache?.let { (at, cal) -> if (at.plus(CALENDAR_TTL).isAfter(now)) return cal }
        return try {
            tossMarketClient.usMarketCalendar().result?.also { calendarCache = now to it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "토스 미국 장 운영 정보 조회 실패" }
            null
        }
    }

    /** ticker: 키움 티커 (Redis 키), tossSymbol: 토스 종목코드. 토스에 없는 종목(null)이면 부르지 않는다 */
    private suspend fun regularClose(ticker: String, tossSymbol: String?, date: LocalDate, cacheable: Boolean): Double? {
        if (tossSymbol == null) return null
        val key = "$PREFIX$ticker:$date"
        redisTemplate.opsForValue().get(key)?.let { return if (it == MISSING) null else it.toDoubleOrNull() }

        val candles = try {
            tossMarketClient.dailyCandles(tossSymbol, CANDLE_COUNT).result?.candles.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "토스 일봉 조회 실패: $ticker" }
            return null   // 호출 실패는 저장하지 않고 다음에 다시 묻는다
        }
        val close = candles
            .firstOrNull { c -> c.timestamp?.let { ts -> runCatching { OffsetDateTime.parse(ts).atZoneSameInstant(NY).toLocalDate() }.getOrNull() } == date }
            ?.closePrice?.toDoubleOrNull()
            ?.takeIf { it > 0 }

        if (cacheable) redisTemplate.opsForValue().set(key, close?.toString() ?: MISSING, if (close == null) MISSING_TTL else CLOSE_TTL)
        return close
    }

    private fun TossMarketSession.start(): Instant? = startTime?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
    private fun TossMarketSession.end(): Instant? = endTime?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    private fun TossMarketSession?.contains(now: Instant): Boolean {
        val s = this?.start() ?: return false
        val e = this.end() ?: return false
        return !now.isBefore(s) && now.isBefore(e)
    }
}
