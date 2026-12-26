package com.example.investfeed.domain.us.stock.service

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.holding.dto.res.HoldingItem
import com.example.investfeed.global.constant.RedisKeyPrefix
import com.example.investfeed.toss.auth.service.TossAuthClient
import com.example.investfeed.toss.market.client.TossMarketClient
import com.example.investfeed.toss.market.dto.res.TossMarketSession
import com.example.investfeed.toss.market.dto.res.TossUsMarketCalendar
import com.example.investfeed.toss.market.dto.res.TossUsMarketDay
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

    /** 휴장일을 뺀 거래일 하루 */
    private data class TradingDay(val date: LocalDate, val day: TossUsMarketDay)

    /** 정규장 공식 종가와 그 전 거래일 종가 (전일 종가는 신규 상장 등으로 없을 수 있다) */
    private data class RegularClose(val close: Double, val prevClose: Double?)

    /**
     * 실시간 등락률 기준 종가 묶음 (키 = 키움 티커).
     * settled: 종가가 확정된 뒤 받은 값인지, until: 다음 정규장이 끝나 기준이 바뀌는 시각
     */
    data class StreamBase(val baseDate: LocalDate, val settled: Boolean, val until: Instant?, val closes: Map<String, Double>) {
        fun isExpired(now: Instant): Boolean = until != null && !now.isBefore(until)
    }

    /**
     * 종목 상세·비서 시세 카드의 장 이름과 기준. 애프터마켓은 다음 데이마켓이 열릴 때까지 이어진다 (주말·휴장 포함).
     * session: 정규장이면 null. regularChange: 방금 끝난 정규장의 등락 (애프터마켓에만)
     */
    data class QuoteSession(val session: ExtSession?, val baseDate: LocalDate, val regularClose: Double, val regularChange: RegularChange?) {
        val label: String get() = session?.label ?: "정규장"
    }

    data class RegularChange(val amount: Double, val rate: Double)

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
        private val AFTER_SETTLE: Duration = Duration.ofMinutes(30)   // 장 마감 직후엔 일봉 종가 확정 전일 수 있어 오래 저장하지 않는다
        private val UNSETTLED_TTL: Duration = Duration.ofSeconds(110) // 확정 전 종가. 화면 주기 조회(1분)마다 종목 수만큼 부르지 않게, 실시간 기준 갱신(매분)에는 2분마다 새로 받게
        private const val UNSETTLED_SUFFIX = ":unsettled"             // 확정 전 종가를 확정된 값으로 읽지 않게 키를 나눈다
        private const val MISSING = "-"
        private const val CLOSE_SEPARATOR = ","   // Redis 값 "종가,전일종가" (전일 종가가 없으면 "종가,")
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
        return SessionBase(current.session, current.baseDate, closesOf(tickers, current.baseDate, current.cacheable))
    }

    suspend fun withSessionBase(items: List<HoldingItem>): List<HoldingItem> {
        val base = currentBases(items.mapNotNull { it.usStkCd }) ?: return items
        return items.map { item ->
            item.usStkCd?.let { item.copy(sessionLabel = base.session.label, regularClose = base.closes[it]) } ?: item
        }
    }

    /**
     * 화면 등락률(실시간·첫 시세) 기준: 마지막으로 끝난 정규장의 공식 종가 (2026-12-27).
     * 정규장에는 전 거래일 종가, 마감 뒤 애프터마켓부터 주말·휴장을 지나 다음 정규장까지는 그 정규장 종가다.
     * 토스 연동 회원 문맥에서만 부른다 (그 회원 토큰으로 받는다). 장 운영 정보나 토스 종목코드가 없으면 null
     */
    suspend fun streamBase(tickers: Collection<String>): StreamBase? {
        if (usBrokerSymbolService.tossSymbolsMissing()) return null   // 실시간이 키움이면 첫 시세도 키움 기준
        val now = Instant.now()
        val days = tradingDays(now)
        val i = days.indexOfLast { it.closedBy(now) }
        if (i < 0) return null

        val settled = days[i].settledBy(now)
        return StreamBase(
            baseDate = days[i].date, settled = settled,
            until = days.getOrNull(i + 1)?.day?.regularMarket?.end(),
            closes = closesOf(tickers, days[i].date, settled),
        )
    }

    /** 하루 수익(브리핑·비서 내 계좌) 기준: 거래일(데이마켓 시작 ~ 애프터마켓 종료) 내내 직전 거래일 정규장 종가. 휴장이면 빈 맵 */
    private suspend fun dayCloses(tickers: Collection<String>): Map<String, Double> {
        if (usBrokerSymbolService.tossSymbolsMissing()) return emptyMap()
        val now = Instant.now()
        val days = tradingDays(now)
        val i = days.indexOfLast { d -> d.start()?.isAfter(now) == false }
        if (i < 1) return emptyMap()
        return closesOf(tickers, days[i - 1].date, cacheable = true)
    }

    /**
     * 종목 상세·비서 시세 카드 위쪽의 장 이름과 기준 종가. 토스 연동 회원만, 장 사이 공백이면 null.
     * 알림·보유종목이 쓰는 currentBases 와 달리 애프터마켓이 끝난 뒤에도 다음 데이마켓 전까지 애프터마켓으로 본다
     */
    suspend fun quoteSession(stkCd: String): QuoteSession? {
        val loginId = tossAuthClient.currentLoginIdOrNull() ?: return null
        if (!tossAuthClient.hasApiKey(loginId)) return null
        if (usBrokerSymbolService.tossSymbolsMissing()) return null

        val now = Instant.now()
        val days = tradingDays(now)
        val i = days.indexOfLast { it.closedBy(now) }
        if (i < 0) return null
        val next = days.getOrNull(i + 1)
        val session = when {
            next == null || next.start()?.isAfter(now) == true -> ExtSession.AFTER
            next.day.dayMarket.contains(now) -> ExtSession.DAY
            next.day.preMarket.contains(now) -> ExtSession.PRE
            next.day.regularMarket.contains(now) -> null
            else -> return null
        }

        val ticker = stkCd.removeSuffix("_US").trim()
        val tossSymbol = usBrokerSymbolService.symbols(UsBrokerSymbolService.TOSS, listOf(ticker))[ticker]
        val regular = regularClose(ticker, tossSymbol, days[i].date, days[i].settledBy(now)) ?: return null
        return QuoteSession(
            session, days[i].date, regular.close,
            regularChange = regular.prevClose?.takeIf { session == ExtSession.AFTER }
                ?.let { RegularChange(regular.close - it, (regular.close / it - 1) * 100) },
        )
    }

    /**
     * 화면 첫 시세의 전일대비를 토스 실시간과 같은 기준(streamBase)으로 다시 계산한다. 키 = 입력 종목코드.
     * 키움 등락률은 데이·프리마켓에 직전 정규장 하루 등락률이라, 첫 체결이 오기 전까지 실시간 값과 달라 보인다.
     * 토스 연동 회원 문맥에서만 값이 있다 (미연동·기준 종가 없음이면 빈 맵).
     * 부가 보정이라 실패해도 화면·비서 응답을 막지 않고 빈 맵으로 키움 값을 쓰게 한다
     */
    suspend fun streamPriceChanges(prices: Map<String, Double?>): Map<String, PriceChange> =
        priceChanges(prices) { streamBase(it)?.closes.orEmpty() }

    /** 하루 수익용 전일대비. 애프터마켓에도 어제 종가 대비라 정규장 성과가 남는다. 그 밖은 streamPriceChanges 와 같다 */
    suspend fun dayPriceChanges(prices: Map<String, Double?>): Map<String, PriceChange> =
        priceChanges(prices) { dayCloses(it) }

    private suspend fun priceChanges(
        prices: Map<String, Double?>,
        baseCloses: suspend (tickers: List<String>) -> Map<String, Double>,
    ): Map<String, PriceChange> = try {
        val loginId = tossAuthClient.currentLoginIdOrNull()
        val valid = prices.filterValues { it != null && it > 0 }.mapValues { it.value!! }
        if (loginId == null || valid.isEmpty() || !tossAuthClient.hasApiKey(loginId)) {
            emptyMap()
        } else {
            val closes = baseCloses(valid.keys.map { it.removeSuffix("_US").trim() })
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

    /** 오늘 앞뒤 거래일 (날짜순, 휴장일 제외). 장 운영 정보를 못 받으면 빈 목록 */
    private suspend fun tradingDays(now: Instant): List<TradingDay> {
        val cal = calendar(now) ?: return emptyList()
        return listOfNotNull(cal.previousBusinessDay, cal.today, cal.nextBusinessDay).mapNotNull { day ->
            val date = day.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
            TradingDay(date, day).takeIf { it.start() != null }
        }
    }

    private fun TradingDay.start(): Instant? =
        listOfNotNull(day.dayMarket, day.preMarket, day.regularMarket, day.afterMarket).mapNotNull { it.start() }.minOrNull()

    private fun TradingDay.closedBy(now: Instant): Boolean = day.regularMarket?.end()?.isAfter(now) == false

    private fun TradingDay.settledBy(now: Instant): Boolean = day.regularMarket?.end()?.plus(AFTER_SETTLE)?.isAfter(now) == false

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

    /** 종목별 정규장 종가를 병렬로 받는다 (처음 한 번만 토스 호출, 이후 Redis). 못 구한 종목은 빠진다 */
    private suspend fun closesOf(tickers: Collection<String>, date: LocalDate, cacheable: Boolean): Map<String, Double> {
        val tossSymbols = usBrokerSymbolService.symbols(UsBrokerSymbolService.TOSS, tickers)
        return coroutineScope {
            tickers.distinct().map { t -> async { regularClose(t, tossSymbols[t], date, cacheable)?.let { t to it.close } } }.awaitAll()
        }.filterNotNull().toMap()
    }

    /** ticker: 키움 티커 (Redis 키), tossSymbol: 토스 종목코드. 토스에 없는 종목(null)이면 부르지 않는다. cacheable: 종가 확정 여부 */
    private suspend fun regularClose(ticker: String, tossSymbol: String?, date: LocalDate, cacheable: Boolean): RegularClose? {
        if (tossSymbol == null) return null
        val key = "$PREFIX$ticker:$date" + if (cacheable) "" else UNSETTLED_SUFFIX
        redisTemplate.opsForValue().get(key)?.let { saved ->
            if (saved == MISSING) return null
            decodeClose(saved)?.let { return it }   // 전일 종가 없이 저장된 예전 값이면 다시 받는다
        }

        val candles = try {
            tossMarketClient.dailyCandles(tossSymbol, CANDLE_COUNT).result?.candles.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "토스 일봉 조회 실패: $ticker" }
            return null   // 호출 실패는 저장하지 않고 다음에 다시 묻는다
        }
        // 일봉은 최신순이라 그날 바로 다음 봉이 전 거래일이다
        val i = candles.indexOfFirst { c -> c.timestamp?.let { ts -> runCatching { OffsetDateTime.parse(ts).atZoneSameInstant(NY).toLocalDate() }.getOrNull() } == date }
        fun closeAt(index: Int): Double? = candles.getOrNull(index)?.closePrice?.toDoubleOrNull()?.takeIf { it > 0 }
        val regular = if (i < 0) null else closeAt(i)?.let { RegularClose(it, closeAt(i + 1)) }

        val ttl = when {
            !cacheable -> UNSETTLED_TTL
            regular == null -> MISSING_TTL
            else -> CLOSE_TTL
        }
        redisTemplate.opsForValue().set(key, regular?.let { "${it.close}$CLOSE_SEPARATOR${it.prevClose ?: ""}" } ?: MISSING, ttl)
        return regular
    }

    private fun decodeClose(saved: String): RegularClose? {
        if (CLOSE_SEPARATOR !in saved) return null
        val close = saved.substringBefore(CLOSE_SEPARATOR).toDoubleOrNull() ?: return null
        return RegularClose(close, saved.substringAfter(CLOSE_SEPARATOR).toDoubleOrNull())
    }

    private fun TossMarketSession.start(): Instant? = startTime?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
    private fun TossMarketSession.end(): Instant? = endTime?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    private fun TossMarketSession?.contains(now: Instant): Boolean {
        val s = this?.start() ?: return false
        val e = this.end() ?: return false
        return !now.isBefore(s) && now.isBefore(e)
    }
}
