package com.example.investfeed.domain.calendar.service

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.calendar.dto.res.*
import com.example.investfeed.domain.calendar.entity.CalendarEventEntity
import com.example.investfeed.domain.calendar.repository.CalendarEventRepository
import com.example.investfeed.ecos.client.EcosClient
import com.example.investfeed.fred.client.FredClient
import com.example.investfeed.fred.dto.res.FredObservation
import com.example.investfeed.global.constant.RedisKeyPrefix
import com.example.investfeed.global.holiday.HolidayService
import com.example.investfeed.global.holiday.KrMarketSessionService
import com.example.investfeed.global.holiday.KrSession
import com.example.investfeed.global.holiday.MarketHolidayRepository
import com.fasterxml.jackson.databind.ObjectMapper
import mu.KotlinLogging
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import com.example.investfeed.domain.calendar.dto.req.ManualCalendarEventReq
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToLong

@Service
class EconomicCalendarService(
    private val ecosClient: EcosClient,
    private val fredClient: FredClient,
    private val marketHolidayRepository: MarketHolidayRepository,
    private val calendarEventRepository: CalendarEventRepository,
    private val redisTemplate: StringRedisTemplate,
    private val objectMapper: ObjectMapper,
    private val calendarFreezeWriter: CalendarFreezeWriter,
    private val officialReleaseService: OfficialReleaseService,
    private val krMarketSessionService: KrMarketSessionService,
) {
    private val log = KotlinLogging.logger {}
    private val CACHE_PREFIX = RedisKeyPrefix.ECONOMIC_CALENDAR.prefix
    private val CACHE_TTL = 24L * 60L
    private val FREEZE_GRACE_MONTHS = 1L

    // 전년동월비 일정 이름 "2026-10 소비자물가지수(전년동월비)" → 관측연도·월·지표명
    private val YOY_EVENT_NAME = Regex("""^(\d{4})-(\d{2}) (.+\(전년동월비\))$""")

    // 발표 기관이 집계하지 않은 관측월 (지표명 → yyyy-MM). BLS 2025-10 셧다운. 근원 PCE(BEA)는 2025-10 값이 있어 제외
    private val UNCOLLECTED_MONTHS = mapOf("소비자물가지수(전년동월비)" to setOf("2025-10"))

    // 전년비 시리즈 → 같은 지표의 계절조정 시리즈 (공식 전월비 산출용). 전년비를 낼 수 없는 달에만 쓴다
    private val MOM_FALLBACK_SERIES = mapOf("CPIAUCNS" to "CPIAUCSL")
    private val DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    data class KrIndicatorDef(val tableCode: String, val itemCode: String, val name: String, val unit: String, val frequency: String, val computeYoY: Boolean = false)
    data class UsIndicatorDef(val seriesId: String, val name: String, val unit: String, val frequency: String = "M")
    data class FredReleaseSeries(val name: String, val seriesId: String, val unit: String)

    companion object {
        val KR_INDICATORS = listOf(
            KrIndicatorDef("722Y001", "0101000", "기준금리", "%", "D"),
            KrIndicatorDef("901Y009", "0", "소비자물가지수(전년동월비)", "%", "M", computeYoY = true),
            KrIndicatorDef("200Y102", "10111", "GDP 성장률", "%", "Q"),
            KrIndicatorDef("731Y003", "0000003", "원/달러 환율", "원", "D"),
        )

        val US_INDICATORS = listOf(
            UsIndicatorDef("DFEDTARU", "미국 기준금리", "%", "D"),
            UsIndicatorDef("CPIAUCNS", "소비자물가지수(전년동월비)", "%", "M"),
            UsIndicatorDef("A191RL1Q225SBEA", "GDP 성장률", "%", "Q"),
            UsIndicatorDef("UNRATE", "실업률", "%", "M"),
            UsIndicatorDef("PAYEMS", "비농업 신규고용", "천 명", "M"),
            UsIndicatorDef("ICSA", "신규 실업수당 청구건수", "건", "W"),
            UsIndicatorDef("PCEPILFE", "근원 PCE 물가지수(전년동월비)", "%", "M"),
            UsIndicatorDef("PPIFIS", "생산자물가지수(전월비)", "%", "M"),
            UsIndicatorDef("T10Y2Y", "장단기 금리차", "%", "D"),
        )

        // 직전 관측일이 아니라 "값이 마지막으로 바뀐 시점"과 비교해야 인상/인하폭이 유지된다.
        val STEP_INDICATOR_CODES = setOf("DFEDTARU", "722Y001")

        // 한국 CPI 발표 일정 이름의 기준월 접두어 (예: "2026-08 소비자물가지수(전년동월비)")
        private val KR_CPI_NAME_PREFIX = Regex("^(\\d{4})-(\\d{2}) ")

        // 한국 GDP 발표 일정 이름의 기준 분기 접두어 (예: "2026Q2 GDP")
        private val GDP_QUARTER_PREFIX = Regex("^\\d{4}Q[1-4]")

        // 발표 전에도 API 에 값이 있어 발표 당일엔 공식 보도자료로 확인해야 하는 이벤트 (OfficialReleaseService)
        private val OFFICIAL_RELEASE_TYPES = setOf("RATE_DECISION", "GDP_RELEASE", "US_RATE_DECISION")

        // 응답에만 쓰는 출처: API 반영 전이라 공식 보도자료 값을 보여 주는 중 (DB 의 source 는 MANUAL 그대로). 발표 알림의 정정 판정이 이 값을 본다
        const val SOURCE_PRESS = "PRESS"

        // GDP 추정치(속보/잠정/확정) 발표일 판정용 — 실질 GDP 수준은 추정치 발표마다 값이 바뀌어 vintage 가 빠짐없이 생긴다
        const val GDP_ESTIMATE_VINTAGE_SERIES = "GDPC1"

        // FRED units=pc1 (전년동월비 %) 적용 대상 시리즈
        val FRED_PC1_SERIES = setOf("CPIAUCNS", "PCEPILFE")
        // FRED units=chg (전월 대비 증감) 적용 대상 시리즈 — level 대신 MoM 증감 표시
        val FRED_CHG_SERIES = setOf("PAYEMS")
        // FRED units=pch (전월 대비 %) 적용 대상 시리즈 — PPI 는 미국 발표 헤드라인이 계절조정 전월비라 그에 맞춘다 (2026-10-16)
        val FRED_PCH_SERIES = setOf("PPIFIS")

        // FRED release_id → 캘린더에 표시할 시리즈 목록 (한 릴리즈가 여러 지표 포함 가능)
        val FRED_RELEASE_SERIES = mapOf(
            50 to listOf(
                FredReleaseSeries("비농업고용", "PAYEMS", "천 명"),
                FredReleaseSeries("실업률", "UNRATE", "%"),
            ),
            10 to listOf(FredReleaseSeries("소비자물가지수(전년동월비)", "CPIAUCNS", "%")),
            53 to listOf(FredReleaseSeries("GDP 성장률", "A191RL1Q225SBEA", "%")),
            54 to listOf(FredReleaseSeries("근원 PCE 물가지수(전년동월비)", "PCEPILFE", "%")),
            46 to listOf(FredReleaseSeries("생산자물가지수(전월비)", "PPIFIS", "%")),
            180 to listOf(FredReleaseSeries("신규 실업수당", "ICSA", "건")),
        )
        // 주간 릴리즈(매주 표시)
        val FRED_WEEKLY_RELEASES = setOf(180)

        // 히스토리 차트용: 시리즈 → release_id (realtime 기반 발표일 매핑)
        val FRED_SERIES_RELEASE_ID = mapOf(
            "CPIAUCNS" to 10,
            "A191RL1Q225SBEA" to 53,
            "UNRATE" to 50,
            "PAYEMS" to 50,
            "PCEPILFE" to 54,
            "PPIFIS" to 46,
            "ICSA" to 180,
        )

        fun formatEventValue(raw: String?, unit: String): String? {
            if (raw.isNullOrBlank()) return null
            val num = raw.toDoubleOrNull() ?: return raw
            val nf = java.text.NumberFormat.getInstance(java.util.Locale.US).apply { maximumFractionDigits = 4 }
            val localized = nf.format(num)
            return when (unit) {
                "%" -> "$localized%"
                "천 명" -> "${localized}K"
                "원", "건", "" -> "$localized$unit"
                else -> "$localized $unit"
            }
        }
    }

    fun isCacheWarm(): Boolean {
        val now = YearMonth.now()
        val key = "${CACHE_PREFIX}events:${now.year}:${now.monthValue}"
        return redisTemplate.hasKey(key)
    }

    /**
     * 4개월분(현재 기준 -1 ~ +2) 이벤트 + 지표 카드를 외부 API 에서 가져와 Redis 에 저장한다.
     * 스케줄러가 30분 주기로 호출하여 Redis 를 항상 warm 상태로 유지한다.
     *
     * 범위: freeze 유예 기간(FREEZE_GRACE_MONTHS) 내 과거 + 현재 + 미래 2개월
     * 예) 4월 기준 → 3월, 4월, 5월, 6월
     */
    fun syncCurrentData() {
        val now = YearMonth.now()
        val updatedAt = LocalDateTime.now().format(DATETIME_FMT)

        // 지표 카드 갱신
        runCatching {
            val indicators = fetchIndicators()
            cacheIndicators("${CACHE_PREFIX}indicators", indicators.copy(lastUpdated = updatedAt))
        }.onFailure { log.failure(it) { "일정 동기화 - 지표 카드 갱신 실패" } }

        // 이벤트 갱신 (현재 -FREEZE_GRACE_MONTHS ~ +2)
        // release_dates 는 월별 반복 조회 대신 전 구간을 릴리즈당 1회로 통합 조회해 재사용한다.
        val prefetchedReleaseDates = prefetchReleaseDates(now.minusMonths(FREEZE_GRACE_MONTHS), now.plusMonths(2))

        for (offset in -FREEZE_GRACE_MONTHS..2L) {
            val target = now.plusMonths(offset)
            runCatching {
                val events = fetchApiEvents(target.year, target.monthValue, prefetchedReleaseDates)
                val result = CalendarEventsRes(events = events.sortedBy { it.date }, lastUpdated = updatedAt)
                cacheEvents("${CACHE_PREFIX}events:${target.year}:${target.monthValue}", result)
            }.onFailure { log.failure(it) { "일정 동기화 - ${target.year}-${target.monthValue} 이벤트 갱신 실패" } }
        }
    }

    /**
     * 동기화 대상 전 구간(from ~ to)의 release 발표일을 릴리즈당 1회 통합 조회한다.
     *
     * FRED /fred/release/dates 는 realtime range 를 넓혀도 결과가 월별 조회 결과의 합집합과
     * 일치하므로, 월 단위 반복 호출(릴리즈수 x 개월수)을 릴리즈수 만큼으로 줄일 수 있다.
     * 실제 사용은 fetchFredEvents 가 월 구간으로 잘라서 한다.
     *
     * 반환 map 에 없는 releaseId 는 fetchFredEvents 가 기존 월 단위 조회로 폴백하므로,
     * 통합 조회가 실패해도 결과와 실패 시 거동이 기존과 동일하게 유지된다.
     */
    private fun prefetchReleaseDates(from: YearMonth, to: YearMonth): Map<Int, List<String>> {
        val start = from.atDay(1).format(DATE_FMT)
        val end = to.atEndOfMonth().format(DATE_FMT)

        return FRED_RELEASE_SERIES.keys.mapNotNull { releaseId ->
            runCatching {
                val dates = fredClient.getReleaseDatesByReleaseId(
                    releaseId = releaseId,
                    realtimeStart = start,
                    realtimeEnd = end,
                    sortOrder = "asc",
                    includeReleaseDatesWithNoData = true,
                ).release_dates?.mapNotNull { it.date } ?: return@runCatching null
                releaseId to dates
            }.onFailure {
                log.failure(it) { "release_dates 통합 조회 실패 - 월 단위 조회로 폴백 (releaseId=$releaseId)" }
            }.getOrNull()
        }.toMap()
    }

    // ==================================================================================
    // 지표 카드 (최신 값 + 전기 대비 변동)
    // ==================================================================================

    fun listIndicators(): EconomicIndicatorsRes {
        val cacheKey = "${CACHE_PREFIX}indicators"
        redisTemplate.opsForValue().get(cacheKey)?.let {
            runCatching { return objectMapper.readValue(it, EconomicIndicatorsRes::class.java) }
        }
        val updatedAt = LocalDateTime.now().format(DATETIME_FMT)
        return fetchIndicators().copy(lastUpdated = updatedAt).also { cacheIndicators(cacheKey, it) }
    }

    private fun cacheIndicators(key: String, res: EconomicIndicatorsRes) {
        runCatching {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(res), CACHE_TTL, TimeUnit.MINUTES)
        }.onFailure { log.failure(it) { "지표 캐시 저장 실패" } }
    }

    private fun fetchIndicators(): EconomicIndicatorsRes {
        val indicators = mutableListOf<EconomicIndicator>()
        indicators.addAll(fetchKrIndicators())
        indicators.addAll(fetchUsIndicators())
        return EconomicIndicatorsRes(indicators = indicators)
    }

    private fun fetchKrIndicators(): List<EconomicIndicator> {
        val today = LocalDate.now()
        return KR_INDICATORS.map { def ->
            // YoY 계산 지표는 13개월 전 지수도 필요 → 과거 범위를 2년 이상 확보
            val rangeStart = if (def.computeYoY) today.minusMonths(25) else today.minusYears(1)
            val (startDate, endDate) = ecosRange(def.frequency, rangeStart, today)
            val maxRows = if (def.frequency == "D") 300 else 100
            val rows = ecosClient.getStatistics(def.tableCode, def.frequency, startDate, endDate, def.itemCode, maxRows = maxRows)
                ?.statisticSearch?.row
                ?: throw IllegalStateException("ECOS 응답이 비어있습니다: ${def.name}")
            if (rows.isEmpty()) throw IllegalStateException("ECOS 데이터가 없습니다: ${def.name}")

            if (def.computeYoY) {
                val yoyPoints = indexToYoY(rows)
                if (yoyPoints.isEmpty()) throw IllegalStateException("YoY 계산 결과 없음: ${def.name}")
                val latest = yoyPoints.last()
                val prev = yoyPoints.getOrNull(yoyPoints.size - 2)
                val change = computeChange(latest.value, prev?.value, def.unit)
                EconomicIndicator(
                    code = def.tableCode, name = def.name, country = "KR",
                    latestValue = latest.value, latestDate = latest.date,
                    unit = def.unit, change = change,
                )
            } else {
                val latest = rows.last()
                val prevVal = if (def.tableCode in STEP_INDICATOR_CODES) {
                    stepPreviousValue(rows.map { it.DATA_VALUE }, latest.DATA_VALUE)
                } else {
                    rows.getOrNull(rows.size - 2)?.DATA_VALUE
                }
                val change = computeChange(latest.DATA_VALUE, prevVal, def.unit)
                EconomicIndicator(
                    code = def.tableCode, name = def.name, country = "KR",
                    latestValue = latest.DATA_VALUE ?: "-",
                    latestDate = latest.TIME ?: "-",
                    unit = def.unit, change = change,
                )
            }
        }
    }

    private fun fetchUsIndicators(): List<EconomicIndicator> {
        val yearAgoStr = LocalDate.now().minusYears(1).format(DATE_FMT)
        return US_INDICATORS.map { def ->
            val units = when {
                def.seriesId in FRED_PC1_SERIES -> "pc1"
                def.seriesId in FRED_CHG_SERIES -> "chg"
                def.seriesId in FRED_PCH_SERIES -> "pch"
                else -> null
            }
            val obs = fredClient.getSeriesObservations(def.seriesId, observationStart = yearAgoStr, units = units)
                ?.observations?.filter { it.value != "." }
                ?: throw IllegalStateException("FRED 응답이 비어있습니다: ${def.name}")
            if (obs.isEmpty()) throw IllegalStateException("FRED 데이터가 없습니다: ${def.name}")
            val latest = obs.last()
            val prev = obs.getOrNull(obs.size - 2)
            val latestVal = when (units) {
                "pc1", "pch" -> latest.value?.toDoubleOrNull()?.let { String.format("%.1f", it) }
                "chg" -> latest.value?.toDoubleOrNull()?.toLong()?.toString()
                else -> latest.value
            }
            val prevVal = when {
                def.seriesId in STEP_INDICATOR_CODES -> stepPreviousValue(obs.map { it.value }, latestVal)
                units == "pc1" || units == "pch" -> prev?.value?.toDoubleOrNull()?.let { String.format("%.1f", it) }
                units == "chg" -> prev?.value?.toDoubleOrNull()?.toLong()?.toString()
                else -> prev?.value
            }
            // chg 시리즈는 latestValue 자체가 증감분 → change 필드는 불필요, 대신 previousValue로 이전값 전달
            val change = if (units == "chg") null else computeChange(latestVal, prevVal, def.unit)
            val previousValue = if (units == "chg") prevVal else null
            EconomicIndicator(
                code = def.seriesId, name = def.name, country = "US",
                latestValue = latestVal ?: "-",
                latestDate = latest.date ?: "-",
                unit = def.unit, change = change, previousValue = previousValue,
            )
        }
    }

    /** 지표 값 + 단위 포맷: 숫자는 thousand separator, 단위는 short suffix */
    private fun formatEventValue(raw: String?, unit: String): String? = Companion.formatEventValue(raw, unit)

    private fun computeChange(latest: String?, prev: String?, unit: String): String? {
        if (latest == null || prev == null) return null
        return runCatching { formatChange(latest.toDouble() - prev.toDouble(), unit) }.getOrNull()
    }

    private fun formatChange(diff: Double, unit: String): String {
        val sign = when {
            diff > 0 -> "+"
            diff < 0 -> "-"
            else -> ""
        }
        val size = abs(diff)
        return when (unit) {
            "%" -> sign + String.format("%,.2f", size) + "%"
            "천 명" -> sign + String.format("%,d", size.roundToLong()) + "K"
            "건" -> sign + String.format("%,d", size.roundToLong()) + "건"
            "원" -> sign + String.format("%,.2f", size) + "원"
            else -> sign + String.format("%,.2f", size) + (if (unit.isBlank()) "" else " $unit")
        }
    }

    private fun stepPreviousValue(values: List<String?>, latest: String?): String? {
        val latestNum = latest?.toDoubleOrNull() ?: return latest
        return values.dropLast(1)
            .lastOrNull { value -> value?.toDoubleOrNull()?.let { it != latestNum } == true }
            ?: latest
    }

    private fun indexToYoY(rows: List<com.example.investfeed.ecos.dto.res.EcosStatRow>): List<IndicatorDataPoint> {
        val indexMap = rows.mapNotNull { r ->
            val t = r.TIME ?: return@mapNotNull null
            val v = r.DATA_VALUE?.toDoubleOrNull() ?: return@mapNotNull null
            t to v
        }.toMap()
        return rows.mapNotNull { r ->
            val t = r.TIME ?: return@mapNotNull null
            val cur = r.DATA_VALUE?.toDoubleOrNull() ?: return@mapNotNull null
            val prevT = shiftYyyymm(t, -12) ?: return@mapNotNull null
            val prev = indexMap[prevT] ?: return@mapNotNull null
            if (prev == 0.0) return@mapNotNull null
            val yoy = (cur / prev - 1.0) * 100.0
            IndicatorDataPoint(t, String.format("%.1f", yoy))
        }
    }

    private fun shiftYyyymm(yyyymm: String, offsetMonths: Int): String? = runCatching {
        val y = yyyymm.substring(0, 4).toInt()
        val m = yyyymm.substring(4, 6).toInt()
        val total = y * 12 + (m - 1) + offsetMonths
        "%04d%02d".format(total / 12, total % 12 + 1)
    }.getOrNull()

    private fun ecosRange(frequency: String, start: LocalDate, end: LocalDate): Pair<String, String> = when (frequency) {
        "D" -> start.format(DateTimeFormatter.ofPattern("yyyyMMdd")) to end.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        "M" -> start.format(DateTimeFormatter.ofPattern("yyyyMM")) to end.format(DateTimeFormatter.ofPattern("yyyyMM"))
        "Q" -> "${start.year}Q1" to "${end.year}Q4"
        else -> start.year.toString() to end.year.toString()
    }

    // ==================================================================================
    // 히스토리 차트 (5년치)
    // ==================================================================================

    fun getIndicatorHistory(code: String, country: String): IndicatorHistoryRes? {
        val cacheKey = "${CACHE_PREFIX}history:$country:$code"
        redisTemplate.opsForValue().get(cacheKey)?.let {
            runCatching { return objectMapper.readValue(it, IndicatorHistoryRes::class.java) }
        }
        val result = if (country == "KR") fetchKrHistory(code) else fetchUsHistory(code)
        if (result != null) {
            runCatching {
                redisTemplate.opsForValue().set(cacheKey, objectMapper.writeValueAsString(result), CACHE_TTL, TimeUnit.MINUTES)
            }.onFailure { log.failure(it) { "히스토리 캐시 저장 실패" } }
        }
        return result
    }

    private fun fetchKrHistory(code: String): IndicatorHistoryRes? {
        val def = KR_INDICATORS.find { it.tableCode == code }
            ?: throw IllegalArgumentException("지원하지 않는 지표 코드입니다: $code")
        val today = LocalDate.now()
        val fiveYearsAgo = today.minusYears(5)
        // YoY 계산 지표는 5년치 + 12개월 여유 → 6년치 조회
        val rangeStart = if (def.computeYoY) today.minusYears(6) else fiveYearsAgo
        val (startDate, endDate) = ecosRange(def.frequency, rangeStart, today)
        val maxRows = if (def.frequency == "D") 2000 else 100

        val rows = ecosClient.getStatistics(def.tableCode, def.frequency, startDate, endDate, def.itemCode, maxRows = maxRows)
            ?.statisticSearch?.row
            ?: throw IllegalStateException("ECOS 히스토리 응답이 비어있습니다: ${def.name}")
        val dataPoints = if (def.computeYoY) {
            indexToYoY(rows)
        } else {
            rows.mapNotNull { row ->
                if (row.TIME != null && row.DATA_VALUE != null) IndicatorDataPoint(row.TIME, row.DATA_VALUE) else null
            }
        }

        if (code == "722Y001") {
            val changePoints = extractChangePoints(dataPoints)
            if (changePoints.isNotEmpty()) {
                return IndicatorHistoryRes(code, def.name, def.unit, "stepAfter", def.frequency, changePoints)
            }
        }

        return IndicatorHistoryRes(code, def.name, def.unit, "linear", def.frequency, dataPoints)
    }

    private fun fetchUsHistory(code: String): IndicatorHistoryRes? {
        val def = US_INDICATORS.find { it.seriesId == code }
            ?: throw IllegalArgumentException("지원하지 않는 지표 코드입니다: $code")

        // 미국 기준금리: DFEDTARU (일별) + FOMC 회의일 기준 샘플링
        if (code == "DFEDTARU") return fetchDfedtaruHistory(def)

        // Release_id가 매핑된 지표: FRED realtime 기반 발표일 차트
        FRED_SERIES_RELEASE_ID[code]?.let { return fetchUsHistoryByRealtime(def) }

        // 나머지 (T10Y2Y 등 직접 관측값 사용)
        val fiveYearsAgoStr = LocalDate.now().minusYears(5).format(DATE_FMT)
        val obs = fredClient.getSeriesObservations(def.seriesId, observationStart = fiveYearsAgoStr)
            ?.observations?.filter { it.value != "." }
            ?: throw IllegalStateException("FRED 히스토리 응답이 비어있습니다: ${def.name}")
        return IndicatorHistoryRes(
            code, def.name, def.unit, "linear", def.frequency,
            obs.mapNotNull { if (it.date != null && it.value != null) IndicatorDataPoint(it.date, it.value) else null }
        )
    }

    private fun fetchDfedtaruHistory(def: UsIndicatorDef): IndicatorHistoryRes? {
        val fiveYearsAgoStr = LocalDate.now().minusYears(5).format(DATE_FMT)

        val obs = fredClient.getSeriesObservations(def.seriesId, observationStart = fiveYearsAgoStr)
            ?.observations?.filter { it.value != "." }
            ?: throw IllegalStateException("FRED DFEDTARU 응답이 비어있습니다")
        val dataPoints = obs.mapNotNull { if (it.date != null && it.value != null) IndicatorDataPoint(it.date, it.value) else null }
        if (dataPoints.isEmpty()) throw IllegalStateException("FRED DFEDTARU 데이터가 없습니다")

        return IndicatorHistoryRes(def.seriesId, def.name, def.unit, "stepAfter", def.frequency, extractChangePoints(dataPoints))
    }

    private fun extractChangePoints(dataPoints: List<IndicatorDataPoint>): List<IndicatorDataPoint> {
        val points = dataPoints.sortedBy { it.date }
            .mapNotNull { point -> point.value.toDoubleOrNull()?.let { point to it } }
        if (points.isEmpty()) return emptyList()

        val changed = points.zipWithNext()
            .filter { (prev, curr) -> prev.second != curr.second }
            .map { (_, curr) -> curr.first }

        return (listOf(points.first().first) + changed + points.last().first).distinctBy { it.date }
    }

    private fun fetchUsHistoryByRealtime(def: UsIndicatorDef): IndicatorHistoryRes? {
        // pc1/chg/pch 시리즈는 realtime 범위 조회 불가(FRED 제약) → 6년 index 조회 후 자체 계산
        val needYoY = def.seriesId in FRED_PC1_SERIES
        val needChg = def.seriesId in FRED_CHG_SERIES
        val needPch = def.seriesId in FRED_PCH_SERIES
        val rangeStart = if (needYoY || needChg || needPch) LocalDate.now().minusYears(6) else LocalDate.now().minusYears(5)
        val obs = fredClient.getSeriesObservations(
            def.seriesId,
            observationStart = rangeStart.format(DATE_FMT),
            realtimeStart = rangeStart.format(DATE_FMT),
        )?.observations?.filter { it.value != "." && it.realtime_start != null && it.date != null && it.value != null }
            ?: throw IllegalStateException("FRED realtime 히스토리 응답이 비어있습니다: ${def.name}")

        val dataPoints = if (def.seriesId == "A191RL1Q225SBEA") {
            // GDP: 각 분기 최초 발표일로부터 90일 내 revision까지 포함
            obs.groupBy { it.date!! }.flatMap { (_, vintages) ->
                val sorted = vintages.sortedBy { it.realtime_start }
                val firstRelease = LocalDate.parse(sorted.first().realtime_start)
                var prevValue: String? = null
                sorted.mapNotNull { v ->
                    val days = java.time.temporal.ChronoUnit.DAYS.between(firstRelease, LocalDate.parse(v.realtime_start))
                    if (days <= 90 && v.value != prevValue) {
                        prevValue = v.value
                        IndicatorDataPoint(v.realtime_start!!, v.value!!)
                    } else null
                }
            }.sortedBy { it.date }
        } else if (needYoY || needPch) {
            // 관측월별로 vintage 정렬 → 최초(원본) + 최종(개정) 둘 다 확보. 전년비는 12개월 전, 전월비는 1개월 전과 비교
            // 최초 vintage: 발표일 + 원본 YoY (발표 당시 수치)
            // 최종 vintage: 현재 FRED 값 = 개정판 YoY (차트 메인 값)
            val grouped = obs.groupBy { it.date!! }
            val firstVintageByObs = grouped.mapValues { (_, vs) ->
                val first = vs.minBy { it.realtime_start!! }
                first.realtime_start!! to (first.value!!.toDoubleOrNull() ?: 0.0)
            }
            val latestVintageByObs = grouped.mapValues { (_, vs) ->
                vs.maxBy { it.realtime_start!! }.value!!.toDoubleOrNull() ?: 0.0
            }
            firstVintageByObs.entries.sortedBy { it.key }.mapNotNull { (obsDate, pair) ->
                val (releaseDate, originalIdx) = pair
                val prevObs = (if (needPch) shiftObsDateMinus1(obsDate) else shiftObsDateMinus12(obsDate)) ?: return@mapNotNull null
                val originalPrev = vintageValueAt(grouped[prevObs], releaseDate) ?: return@mapNotNull null
                val latestCur = latestVintageByObs[obsDate] ?: return@mapNotNull null
                val latestPrev = latestVintageByObs[prevObs] ?: return@mapNotNull null
                if (originalPrev == 0.0 || latestPrev == 0.0) return@mapNotNull null
                val originalRate = (originalIdx / originalPrev - 1.0) * 100.0
                val latestRate = (latestCur / latestPrev - 1.0) * 100.0
                IndicatorDataPoint(
                    date = releaseDate,
                    value = formatRate1(latestRate),
                    originalValue = formatRate1(originalRate),
                    observationDate = obsDate,
                )
            }
        } else if (needChg) {
            // 관측월별 전월 대비 증감 자체 계산. 최초 vintage(원본) + 최신 vintage(개정) 모두
            val grouped = obs.groupBy { it.date!! }
            val firstVintageByObs = grouped.mapValues { (_, vs) ->
                val first = vs.minBy { it.realtime_start!! }
                first.realtime_start!! to (first.value!!.toDoubleOrNull() ?: 0.0)
            }
            val latestVintageByObs = grouped.mapValues { (_, vs) ->
                vs.maxBy { it.realtime_start!! }.value!!.toDoubleOrNull() ?: 0.0
            }
            firstVintageByObs.entries.sortedBy { it.key }.mapNotNull { (obsDate, pair) ->
                val (releaseDate, originalCur) = pair
                val prevObs = shiftObsDateMinus1(obsDate) ?: return@mapNotNull null
                val originalPrev = vintageValueAt(grouped[prevObs], releaseDate) ?: return@mapNotNull null
                val latestCur = latestVintageByObs[obsDate] ?: return@mapNotNull null
                val latestPrev = latestVintageByObs[prevObs] ?: return@mapNotNull null
                val originalChg = (originalCur - originalPrev).toLong()
                val latestChg = (latestCur - latestPrev).toLong()
                IndicatorDataPoint(
                    date = releaseDate,
                    value = latestChg.toString(),
                    originalValue = originalChg.toString(),
                    observationDate = obsDate,
                )
            }
        } else {
            // 나머지: 각 관측값의 최초 발표일만 사용 (연간 개정 제외)
            val seen = mutableSetOf<String>()
            obs.sortedBy { it.realtime_start }
                .mapNotNull { v ->
                    if (v.date in seen) null
                    else { seen.add(v.date!!); IndicatorDataPoint(v.realtime_start!!, v.value!!) }
                }
        }

        // GDP는 기존 frequency=Q를 M으로 내려서 x축이 발표일로 표시되게 함
        val freq = if (def.seriesId == "A191RL1Q225SBEA") "M" else def.frequency
        return IndicatorHistoryRes(def.seriesId, def.name, def.unit, "linear", freq, dataPoints)
    }

    /** FRED 관측 date(YYYY-MM-DD) → 12개월 전 같은 월(YYYY-MM-DD) */
    private fun shiftObsDateMinus12(obsDate: String): String? = runCatching {
        val d = LocalDate.parse(obsDate)
        d.minusYears(1).format(DATE_FMT)
    }.getOrNull()

    private fun vintageValueAt(vintages: List<FredObservation>?, asOf: String): Double? =
        vintages?.firstOrNull { v ->
            v.realtime_start!! <= asOf && (v.realtime_end == null || asOf <= v.realtime_end)
        }?.value?.toDoubleOrNull()

    /** 등락률 소수 첫째 자리. 0 에 가까운 음수가 "-0.0" 으로 찍히지 않게 한다 (전월비는 0 근처 값이 잦음) */
    private fun formatRate1(v: Double): String = String.format("%.1f", v).let { if (it == "-0.0") "0.0" else it }

    /**
     * 전년비를 낼 수 없을 때 대신 보일 공식 전월비. 공식 전월비는 계절조정 지수 기준이라 대응 시리즈로 계산한다
     * (CPI: CPIAUCNS 전년비 ↔ CPIAUCSL 전월비, 2026-10 = 337.476/336.298 → 0.4%, BLS 발표치와 일치). 대응 시리즈가 없으면 null
     */
    private fun fallbackMom(seriesId: String, obsDate: String, releaseDate: String, obsStart: String, realtimeEnd: String?): String? {
        val momSeries = MOM_FALLBACK_SERIES[seriesId] ?: return null
        val prevObs = shiftObsDateMinus1(obsDate) ?: return null
        val vintages = fredClient.getSeriesObservations(momSeries, observationStart = obsStart, realtimeStart = obsStart, realtimeEnd = realtimeEnd)
            ?.observations?.filter { it.value != "." && it.realtime_start != null && it.date != null && it.value != null }
            ?.groupBy { it.date!! } ?: return null
        val cur = vintageValueAt(vintages[obsDate], releaseDate) ?: return null
        val prev = vintageValueAt(vintages[prevObs], releaseDate)?.takeIf { it != 0.0 } ?: return null
        return formatRate1((cur / prev - 1.0) * 100.0)
    }

    /** FRED 관측 date(YYYY-MM-DD) → 1개월 전 같은 월(YYYY-MM-DD) */
    private fun shiftObsDateMinus1(obsDate: String): String? = runCatching {
        val d = LocalDate.parse(obsDate)
        d.minusMonths(1).format(DATE_FMT)
    }.getOrNull()

    // ==================================================================================
    // 캘린더 이벤트
    // ==================================================================================

    fun listManualEvents(year: Int): List<CalendarEvent> {
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        return calendarEventRepository.findByYearAndSource(year, "MANUAL")
            .map { CalendarEvent(
                id = it.id, date = it.eventDate.toString(), name = it.name,
                country = it.country, value = it.value,
                isFuture = it.eventDate.isAfter(today),
                type = it.type, source = it.source,
            ) }
            .sortedBy { it.date }
    }

    @Transactional
    fun createEvent(req: ManualCalendarEventReq): CalendarEvent {
        val date = LocalDate.parse(req.date)
        val entity = calendarEventRepository.save(
            CalendarEventEntity(
                eventDate = date,
                name = req.name,
                country = req.country,
                value = req.value,
                type = req.type,
                source = "MANUAL",
                year = date.year,
                month = date.monthValue,
            )
        )
        return entity.toCalendarEvent(LocalDate.now(ZoneId.of("Asia/Seoul")))
    }

    @Transactional
    fun updateEvent(id: Long, req: ManualCalendarEventReq): CalendarEvent {
        val entity = calendarEventRepository.findById(id)
            .orElseThrow { IllegalArgumentException("일정을 찾을 수 없습니다.") }

        if (entity.source != "MANUAL") {
            throw IllegalArgumentException("외부 API 일정은 수정할 수 없습니다.")
        }

        // 이름(기준월 접두어)이 바뀌면 예전 기준월의 보도자료 값을 버린다. 필요하면 다음 조회 때 다시 확인
        if (entity.name != req.name) entity.pressValue = null
        entity.name = req.name
        entity.country = req.country
        entity.value = req.value
        entity.type = req.type
        entity.updatedAt = LocalDateTime.now()
        calendarEventRepository.save(entity)

        return entity.toCalendarEvent(LocalDate.now(ZoneId.of("Asia/Seoul")))
    }

    @Transactional
    fun deleteEvent(id: Long) {
        val entity = calendarEventRepository.findById(id)
            .orElseThrow { IllegalArgumentException("일정을 찾을 수 없습니다.") }

        if (entity.source != "MANUAL") {
            throw IllegalArgumentException("외부 API 일정은 삭제할 수 없습니다.")
        }

        calendarEventRepository.delete(entity)
    }

    fun listEvents(year: Int, month: Int): CalendarEventsRes =
        loadEvents(year, month).let { res ->
            res.copy(events = (res.events.map(::withUnpublishedNote) + sessionChangeEvents(year, month)).sortedBy { it.date })
        }

    /**
     * 국내 장 시각이 바뀌는 날 (수능일·새해 첫 거래일). 미국 조기폐장처럼 휴장 줄에 "수능일 (10:00 개장·16:30 마감)" 으로 보인다.
     * source=KRX: 휴장이 아니라 날짜를 빨갛게 칠하지 않는다 (캘린더 화면 규칙, 연말 휴장과 같음).
     * 관리자 수정이 바로 보이도록 캐시·확정(freeze) 대상에 넣지 않고 조회할 때마다 붙인다
     */
    private fun sessionChangeEvents(year: Int, month: Int): List<CalendarEvent> {
        val today = LocalDate.now()
        return krMarketSessionService.specialDaysOf(year, month).map { s ->
            CalendarEvent(
                date = s.date.toString(), name = "${s.name} (${sessionChangeLabel(s)})", country = "KR", value = null,
                isFuture = s.date.isAfter(today), type = "HOLIDAY", source = "KRX",
            )
        }
    }

    private fun sessionChangeLabel(s: KrSession): String {
        val hhmm = DateTimeFormatter.ofPattern("HH:mm")
        return listOfNotNull(
            "${s.open.format(hhmm)} 개장".takeIf { s.open != KrSession.DEFAULT_OPEN },
            "${s.close.format(hhmm)} 마감".takeIf { s.close != KrSession.DEFAULT_CLOSE },
            "프리마켓 휴장".takeIf { !s.preMarket && s.open == KrSession.DEFAULT_OPEN },
        ).joinToString("·").ifEmpty { "장 시각 변경" }
    }

    /**
     * 공식 기관이 공표하지 않은 전년동월비에 안내를 붙인다.
     * BLS 는 2025-10 을 셧다운(예산 공백)으로 집계하지 않아, 그달을 기준으로 하는 2026-10 CPI 12개월 변화율을 공표하지 않았다
     * (2026-11-10 BLS CPI 발표문 확인). 이때 값에는 공식 전월비가 들어 있다(fallbackMom) → "전월비" 안내로 지표가 바뀐 걸 알린다.
     * 전월비도 못 구하면 값은 빈 채 "미발표" 안내만. DB 확정 행에는 note 가 없어 읽을 때마다 여기서 붙인다 (2026-11-11)
     */
    private fun withUnpublishedNote(e: CalendarEvent): CalendarEvent {
        if (e.source != "FRED" || e.isFuture) return e
        val m = YOY_EVENT_NAME.matchEntire(e.name) ?: return e
        val (year, month, indicator) = m.destructured
        val base = "${year.toInt() - 1}-$month"
        if (UNCOLLECTED_MONTHS[indicator]?.contains(base) != true) return e
        // 짧게 "미발표"로 끝낸다 — 이유(작년 같은 달 자료 없음)까지 붙이면 너무 길다 (2026-11-11 사용자 지시)
        return e.copy(note = if (e.value.isNullOrBlank()) "미발표" else "전월비 · 전년비 미발표")
    }

    private fun loadEvents(year: Int, month: Int): CalendarEventsRes {
        val target = YearMonth.of(year, month)
        val threshold = YearMonth.now().minusMonths(FREEZE_GRACE_MONTHS)
        val isPast = target.isBefore(threshold)

        val cacheKey = "${CACHE_PREFIX}events:$year:$month"

        // 캐시 우선 확인
        redisTemplate.opsForValue().get(cacheKey)?.let { cached ->
            runCatching {
                val cachedRes = objectMapper.readValue(cached, CalendarEventsRes::class.java)
                return mergeManualEvents(cachedRes, year, month)
            }
        }

        // 과거 월: DB에서 조회 (없으면 API 호출 후 DB 저장)
        if (isPast) {
            return getEventsFromDbOrFreeze(year, month, cacheKey)
        }

        // 현재/미래 월: API + Redis 캐시
        return getEventsFromApi(year, month, cacheKey)
    }

    private fun getEventsFromDbOrFreeze(year: Int, month: Int, cacheKey: String): CalendarEventsRes {
        val frozenCount = calendarEventRepository.countFrozenApiEvents(year, month)

        if (frozenCount > 0) {
            // DB 확정 상태 → DB 이벤트 + MANUAL 이벤트 (enrichment 포함)
            return buildEventsFromDb(year, month, cacheKey)
        }

        // 아직 freeze 안 됨 → API 호출 후 freeze + 응답
        val apiEvents = fetchApiEvents(year, month)
        runCatching { freezeMonth(year, month, apiEvents) }
            .onFailure { log.failure(it) { "freeze 실패 ($year-$month)" } }

        val updatedAt = LocalDateTime.now().format(DATETIME_FMT)
        val apiResult = CalendarEventsRes(events = apiEvents.sortedBy { it.date }, lastUpdated = updatedAt)
        cacheEvents(cacheKey, apiResult)
        return mergeManualEvents(apiResult, year, month)
    }

    private fun buildEventsFromDb(year: Int, month: Int, cacheKey: String): CalendarEventsRes {
        val dbEvents = calendarEventRepository.findByYearAndMonth(year, month)
        val today = LocalDate.now()
        val events = dbEvents.map { entity ->
            val event = entity.toCalendarEvent(today)
            if (isManualEnrichable(entity)) enrichManualEvent(event) else event
        }
        val result = CalendarEventsRes(events = events.sortedBy { it.date })
        cacheEvents(cacheKey, result)
        return result
    }

    private fun getEventsFromApi(year: Int, month: Int, cacheKey: String): CalendarEventsRes {
        val apiEvents = fetchApiEvents(year, month)
        val updatedAt = LocalDateTime.now().format(DATETIME_FMT)
        val result = CalendarEventsRes(events = apiEvents.sortedBy { it.date }, lastUpdated = updatedAt)
        cacheEvents(cacheKey, result)
        return mergeManualEvents(result, year, month)
    }

    private fun cacheEvents(key: String, res: CalendarEventsRes) {
        runCatching {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(res), CACHE_TTL, TimeUnit.MINUTES)
        }.onFailure { log.failure(it) { "캘린더 캐시 저장 실패" } }
    }

    private fun mergeManualEvents(apiResult: CalendarEventsRes, year: Int, month: Int): CalendarEventsRes {
        val manualEvents = calendarEventRepository.findByYearAndMonthAndTypeIn(year, month, setOf("RATE_DECISION", "GDP_RELEASE", "CPI_RELEASE", "US_RATE_DECISION", "HOLIDAY"))
            .filter { it.type != "HOLIDAY" || it.source == "MANUAL" }
        if (manualEvents.isEmpty()) return apiResult

        val today = LocalDate.now()
        val enriched = manualEvents.map { entity ->
            val event = entity.toCalendarEvent(today)
            if (isManualEnrichable(entity)) enrichManualEvent(event) else event
        }
        return CalendarEventsRes(events = (apiResult.events + enriched).sortedBy { it.date }, lastUpdated = apiResult.lastUpdated)
    }

    private fun isManualEnrichable(entity: CalendarEventEntity): Boolean =
        entity.type in setOf("RATE_DECISION", "GDP_RELEASE", "CPI_RELEASE", "US_RATE_DECISION")

    private fun fetchApiEvents(
        year: Int,
        month: Int,
        prefetchedReleaseDates: Map<Int, List<String>>? = null,
    ): List<CalendarEvent> {
        val events = mutableListOf<CalendarEvent>()
        events.addAll(fetchFredEvents(year, month, prefetchedReleaseDates))
        events.addAll(fetchHolidayEvents(year, month))
        return events
    }

    /**
     * FRED 릴리즈 이벤트:
     *  - 각 시리즈를 월 단위로 realtime range 조회 → vintage 전부 수신
     *  - 관측월별 최초 vintage(min realtime_start) 찾음
     *  - 최초 vintage가 타깃월에 있는 obs만 이벤트화 (= "이 달에 처음 발표된 관측월")
     *  - pc1/chg 값은 first vintage 지수로 자체 계산 (FRED realtime + units 조합 제약 우회)
     */
    private fun fetchFredEvents(
        year: Int,
        month: Int,
        prefetchedReleaseDates: Map<Int, List<String>>? = null,
    ): List<CalendarEvent> {
        val result = mutableListOf<CalendarEvent>()
        val today = LocalDate.now()
        val monthStart = LocalDate.of(year, month, 1)
        val monthEnd = monthStart.plusMonths(1).minusDays(1)
        val obsStartStr = monthStart.minusMonths(15).format(DATE_FMT)
        // realtime_end: monthEnd 가 today 이후이면 생략(FRED 기본값=CT 오늘). KST/CT 시차로 today 넘기면 0건 반환되는 이슈 회피
        val monthEndRealtimeStr: String? = if (monthEnd.isBefore(today)) monthEnd.format(DATE_FMT) else null

        val monthStartStr = monthStart.format(DATE_FMT)
        val monthEndFullStr = monthEnd.format(DATE_FMT)

        for ((releaseId, seriesList) in FRED_RELEASE_SERIES) {
            val isGdp = releaseId == 53
            val isWeekly = releaseId in FRED_WEEKLY_RELEASES

            // 1) 미래 예정일 조회 (release calendar): obs vintage 가 아직 없는 발표 예정 이벤트 생성용
            //    prefetch 된 통합 조회 결과가 있으면 해당 월 구간만 잘라 재사용하고,
            //    없으면(= 단건 호출 경로이거나 통합 조회 실패) 기존대로 월 단위로 조회한다.
            val futureReleaseDates = prefetchedReleaseDates?.get(releaseId)
                ?.filter { it in monthStartStr..monthEndFullStr }
                ?.distinct()
                ?.filter { LocalDate.parse(it).isAfter(today) }
                ?: runCatching {
                    fredClient.getReleaseDatesByReleaseId(
                        releaseId = releaseId,
                        realtimeStart = monthStartStr,
                        realtimeEnd = monthEndFullStr,
                        sortOrder = "asc",
                        includeReleaseDatesWithNoData = true,
                    )?.release_dates?.mapNotNull { it.date }?.distinct()
                        ?.filter { LocalDate.parse(it).isAfter(today) }
                        ?: emptyList()
                }.getOrElse { emptyList() }

            // 2) 과거/현재 발표 이벤트: obs vintage 기반
            for (series in seriesList) {
                runCatching {
                    val res = fredClient.getSeriesObservations(
                        series.seriesId,
                        observationStart = obsStartStr,
                        realtimeStart = obsStartStr,
                        realtimeEnd = monthEndRealtimeStr,
                    ) ?: return@runCatching
                    val obs = res.observations
                        ?.filter { it.value != "." && it.realtime_start != null && it.date != null && it.value != null }
                        ?: return@runCatching
                    if (obs.isEmpty()) return@runCatching

                    val vintagesByObs = obs.groupBy { it.date!! }

                    if (isGdp) {
                        // GDP: 성장률 시리즈는 값이 직전 추정치와 같으면 vintage 가 생기지 않아 발표가 누락되고,
                        // release 53 발표일에는 추정치 발표가 아닌 날도 섞여 있다.
                        // → 실질 GDP 수준(GDPC1) vintage 날짜 = 추정치 발표일로 보고,
                        //   그날 최신 분기 · 그 분기 최초 발표 이후 몇 번째 발표인지로 속보/잠정/확정을 정한다.
                        val firstReleaseByObs = vintagesByObs.mapValues { (_, vs) -> vs.minOf { it.realtime_start!! } }
                        val estimateDates = fredClient.getSeriesVintageDates(
                            GDP_ESTIMATE_VINTAGE_SERIES,
                            realtimeStart = monthStart.minusMonths(6).format(DATE_FMT),
                            realtimeEnd = monthEndRealtimeStr,
                        ).vintage_dates.orEmpty().sorted()

                        estimateDates.filter { it in monthStartStr..monthEndFullStr }.forEach { rdStr ->
                            val (obsDate, firstRelease) = firstReleaseByObs.entries
                                .filter { it.value <= rdStr }
                                .maxByOrNull { it.key }
                                ?.toPair() ?: return@forEach
                            val order = estimateDates.count { it in firstRelease..rdStr }
                            val stage = when (order) { 1 -> "속보치"; 2 -> "잠정치"; else -> "확정치" }
                            val isFuture = LocalDate.parse(rdStr).isAfter(today)
                            val raw = vintageValueAt(vintagesByObs[obsDate], rdStr)?.toString()
                            val m = obsDate.substring(5, 7).toInt()
                            val quarter = "${obsDate.substring(0, 4)}Q${(m - 1) / 3 + 1}"

                            result.add(CalendarEvent(
                                date = rdStr,
                                name = "$quarter GDP $stage",
                                country = "US",
                                value = if (isFuture) null else formatEventValue(raw, series.unit),
                                isFuture = isFuture,
                                type = "INDICATOR",
                                source = "FRED",
                            ))
                        }
                    } else {
                        // GDP 외: 각 obs 의 최초 vintage 만 이벤트화 (기존 로직)
                        val firstVintageByObs = vintagesByObs.mapValues { (_, vs) ->
                            val min = vs.minBy { it.realtime_start!! }
                            min.realtime_start!! to min.value!!
                        }

                        val newReleases = firstVintageByObs.entries
                            .filter { (_, pair) ->
                                val rd = LocalDate.parse(pair.first)
                                !rd.isBefore(monthStart) && !rd.isAfter(monthEnd)
                            }
                            .sortedBy { it.key }

                        newReleases.forEach { (obsDate, pair) ->
                            val (releaseDateStr, firstValueStr) = pair
                            val releaseDate = LocalDate.parse(releaseDateStr)
                            val isFuture = releaseDate.isAfter(today)
                            val curVal = firstValueStr.toDoubleOrNull()

                            val rawDisplay: String? = when {
                                curVal == null -> null
                                series.seriesId in FRED_PC1_SERIES -> {
                                    // 전년 값은 최초 vintage 가 아니라 발표일 시점에 유효했던(개정 반영) vintage 를 써야 발표치와 일치한다
                                    val prevObs = shiftObsDateMinus12(obsDate)
                                    val prev = prevObs?.let { vintageValueAt(vintagesByObs[it], releaseDateStr) }
                                    when {
                                        prev != null && prev != 0.0 -> String.format("%.1f", (curVal / prev - 1.0) * 100.0)
                                        // 작년 같은 달이 미집계(예: BLS 2025-10)면 공식 발표에도 전년비가 없다 → 공식 전월비로 대체.
                                        // 표시 안내("전월비")는 withUnpublishedNote 가 붙인다 (2026-11-11 사용자 지시)
                                        prevObs != null && vintagesByObs[prevObs] == null && !isFuture ->
                                            fallbackMom(series.seriesId, obsDate, releaseDateStr, obsStartStr, monthEndRealtimeStr)
                                        else -> null
                                    }
                                }
                                series.seriesId in FRED_PCH_SERIES -> {
                                    // 전월 값은 발표일 시점의 개정값 기준 (공식 발표 전월비와 일치)
                                    val prevObs = shiftObsDateMinus1(obsDate)
                                    val prev = prevObs?.let { vintageValueAt(vintagesByObs[it], releaseDateStr) }
                                    if (prev != null && prev != 0.0) formatRate1((curVal / prev - 1.0) * 100.0) else null
                                }
                                series.seriesId in FRED_CHG_SERIES -> {
                                    // 전월 값도 발표일 시점의 개정값 기준 (공식 발표 증감 = 당월 최초치 - 당시 개정된 전월치)
                                    val prevObs = shiftObsDateMinus1(obsDate)
                                    val prev = prevObs?.let { vintageValueAt(vintagesByObs[it], releaseDateStr) }
                                    if (prev != null) (curVal - prev).toLong().toString() else null
                                }
                                else -> firstValueStr
                            }
                            val value = if (isFuture) null else formatEventValue(rawDisplay, series.unit)

                            val displayName = when {
                                isWeekly -> "${series.name} (~${obsDate.substring(5, 7)}/${obsDate.substring(8, 10)})"
                                else -> "${obsDate.substring(0, 4)}-${obsDate.substring(5, 7)} ${series.name}"
                            }

                            result.add(CalendarEvent(
                                date = releaseDateStr,
                                name = displayName,
                                country = "US",
                                value = value,
                                isFuture = isFuture,
                                type = "INDICATOR",
                                source = "FRED",
                            ))
                        }
                    }
                }.onFailure { log.failure(it) { "FRED ${series.seriesId} 조회 실패" } }
            }

            // 3) 미래 예정일을 각 시리즈별로 이벤트 생성 (value=null)
            futureReleaseDates.forEach { rdStr ->
                seriesList.forEach { series ->
                    result.add(CalendarEvent(
                        date = rdStr,
                        name = series.name,
                        country = "US",
                        value = null,
                        isFuture = true,
                        type = "INDICATOR",
                        source = "FRED",
                    ))
                }
            }
        }
        return result
    }

    private fun fetchHolidayEvents(year: Int, month: Int): List<CalendarEvent> {
        val today = LocalDate.now()
        val monthKey = "$year${String.format("%02d", month)}"
        val holidays = marketHolidayRepository
            .findAllByMarketAndDtBetween(HolidayService.MARKET_KR, "${monthKey}01", "${monthKey}31")
        val events = holidays.map { h ->
            val dateStr = "${h.dt.substring(0, 4)}-${h.dt.substring(4, 6)}-${h.dt.substring(6, 8)}"
            CalendarEvent(
                date = dateStr, name = h.name, country = "KR", value = null,
                isFuture = LocalDate.parse(dateStr, DATE_FMT).isAfter(today),
                type = "HOLIDAY", source = "HOLIDAY",
            )
        }.toMutableList()

        if (month == 12) {
            val yyyymmdd = DateTimeFormatter.ofPattern("yyyyMMdd")
            val holidaySet = holidays.map { it.dt }.toSet()
            var closure = LocalDate.of(year, 12, 31)
            while (closure.dayOfWeek.value >= 6 || holidaySet.contains(closure.format(yyyymmdd))) {
                closure = closure.minusDays(1)
            }
            events.add(
                CalendarEvent(
                    date = closure.toString(), name = "연말 휴장", country = "KR", value = null,
                    isFuture = closure.isAfter(today),
                    type = "HOLIDAY", source = "KRX",
                )
            )
        }

        return events
    }


    /**
     * MANUAL 이벤트에 API 값 채우기
     * - 미래: 그대로 반환 (발표 예정)
     * - 3개월 이내 과거: API 값만 응답에 반영 (DB 변경 X)
     * - 3개월 이전 과거: API 값으로 DB 확정 + source 전환
     */
    private fun enrichManualEvent(event: CalendarEvent): CalendarEvent {
        val eventDate = LocalDate.parse(event.date)
        val today = LocalDate.now()
        if (eventDate.isAfter(today)) return event

        // 이미 DB에 확정된 row(source가 MANUAL이 아님 + 값 존재)는 API 호출 없이 그대로 재사용
        if (event.source != "MANUAL" && !event.value.isNullOrBlank()) return event

        // 발표 당일엔 API 값이 발표 전 값일 수 있어(기준금리 일별값은 결정 전에도 채워짐, GDP 잠정치 날엔 속보치 존재) 보도자료로 확인된 값만 쓴다
        if (eventDate == today && event.type in OFFICIAL_RELEASE_TYPES) return enrichFromOfficialRelease(event)

        val eventYM = YearMonth.from(eventDate)
        val threshold = YearMonth.now().minusMonths(FREEZE_GRACE_MONTHS)
        val persistToDb = eventYM.isBefore(threshold)

        return when (event.type) {
            "RATE_DECISION" -> enrichFromEcos(event, "722Y001", "0101000", "기준금리", "%", persistToDb)
            "GDP_RELEASE" -> enrichFromEcos(event, "200Y102", "10111", null, "%", persistToDb)
            "CPI_RELEASE" -> enrichKrCpi(event, persistToDb)
            "US_RATE_DECISION" -> enrichFromFred(event, "DFEDTARU", "미국 기준금리", "%", persistToDb)
            else -> event
        }
    }

    /** 발표 당일 값은 공식 보도자료에서만 가져온다. 아직 없으면 값 없이 반환(= 미발표) */
    private fun enrichFromOfficialRelease(event: CalendarEvent): CalendarEvent {
        val eventDate = LocalDate.parse(event.date)
        return when (event.type) {
            "RATE_DECISION" -> officialReleaseService.findKrRateDecision(eventDate)
                ?.let { event.copy(name = "기준금리", value = formatEventValue(it, "%")) }
            "GDP_RELEASE" -> officialReleaseService.findKrGdp(eventDate, GDP_QUARTER_PREFIX.find(event.name)?.value)
                ?.let { event.copy(value = formatEventValue(it, "%")) }
            "US_RATE_DECISION" -> officialReleaseService.findFomcDecision(eventDate)
                ?.let { event.copy(name = "미국 기준금리", value = formatEventValue(it, "%")) }
            else -> null
        } ?: event
    }

    /**
     * 한국 CPI 발표 일정(MANUAL) 값 채우기. ECOS 는 발표일을 주지 않아 발표일은 국가데이터처 보도계획 기준으로 수동 등록하고,
     * 값은 기준월 지수로 전년동월비를 계산한다. 기준월은 이름의 "YYYY-MM" 접두어, 없으면 발표일로 추정
     * (12월분은 같은 달 말일 발표, 나머지는 익월 초 발표).
     * ECOS 는 발표 다음 날 아침에야 기준월 지수가 들어와, 그 전까지는 국가데이터처 보도자료 값을 저장해 두고 보여 준다
     * (source=PRESS 로 돌려줘 발표 알림이 출처를 안다. DB 의 source 는 MANUAL 그대로, 2026-12-07).
     */
    private fun enrichKrCpi(event: CalendarEvent, persistToDb: Boolean): CalendarEvent {
        val def = KR_INDICATORS.first { it.computeYoY }
        val eventDate = LocalDate.parse(event.date)
        val refMonth = KR_CPI_NAME_PREFIX.find(event.name)
            ?.let { YearMonth.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
            ?: YearMonth.from(eventDate).let { if (eventDate.dayOfMonth >= 25) it else it.minusMonths(1) }
        val refTime = "%04d%02d".format(refMonth.year, refMonth.monthValue)
        val startTime = refMonth.minusMonths(13).let { "%04d%02d".format(it.year, it.monthValue) }
        val finalName = if (KR_CPI_NAME_PREFIX.containsMatchIn(event.name)) event.name else "$refMonth ${def.name}"

        val ecos = runCatching {
            ecosClient.getStatistics(def.tableCode, def.frequency, startTime, refTime, def.itemCode)
                .statisticSearch?.row?.let { indexToYoY(it) }
                ?.firstOrNull { it.date == refTime }
        }.onFailure { log.failure(it) { "한국 CPI 값 조회 실패 ($refTime)" } }
        // ECOS 조회 실패면 저장해 둔 보도자료 값만 쓰고, ECOS 에 기준월 값이 아직 없을 때만 보도자료를 새로 확인한다
        if (ecos.isFailure) return withKrCpiPressValue(event, refMonth, finalName, lookup = false)

        val displayValue = ecos.getOrNull()?.let { formatEventValue(it.value, def.unit) }
            ?: return withKrCpiPressValue(event, refMonth, finalName, lookup = true)

        // ECOS 값이 생기면 보도자료 값은 지운다 — 남겨 두면 나중에 ECOS 조회가 실패할 때 (정정됐을 수도 있는) 보도자료 값이 다시 보인다
        val entity = event.id?.let { calendarEventRepository.findById(it).orElse(null) }
        if (entity != null && (persistToDb || entity.pressValue != null)) {
            entity.pressValue = null
            if (persistToDb) {
                entity.name = finalName
                entity.value = displayValue
                entity.source = "ECOS"
            }
            entity.updatedAt = LocalDateTime.now()
            calendarEventRepository.save(entity)
        }
        if (persistToDb && entity != null) return event.copy(name = finalName, value = displayValue, source = "ECOS")
        return event.copy(name = finalName, value = displayValue)
    }

    /** ECOS 반영 전 한국 CPI 값: 저장된 보도자료 값, 없으면(lookup 일 때) 보도자료를 확인해 저장. 둘 다 없으면 값 없이(= 미발표) */
    private fun withKrCpiPressValue(event: CalendarEvent, refMonth: YearMonth, finalName: String, lookup: Boolean): CalendarEvent {
        val entity = event.id?.let { calendarEventRepository.findById(it).orElse(null) } ?: return event
        entity.pressValue?.let { return event.copy(name = finalName, value = it, source = SOURCE_PRESS) }
        if (!lookup) return event

        val value = officialReleaseService.findKrCpi(refMonth)?.let { formatEventValue(it, "%") } ?: return event
        entity.pressValue = value
        entity.updatedAt = LocalDateTime.now()
        calendarEventRepository.save(entity)
        return event.copy(name = finalName, value = value, source = SOURCE_PRESS)
    }

    private fun enrichFromEcos(event: CalendarEvent, tableCode: String, itemCode: String, name: String?, unit: String, persistToDb: Boolean): CalendarEvent {
        val dateStr = event.date.replace("-", "")
        // 일별 조회 시도 — daily 시계열이 아닌 지표(GDP 등)는 ECOS 가 예외를 던지므로 격리
        val dailyValue = runCatching {
            ecosClient.getStatistics(tableCode, "D", dateStr, dateStr, itemCode).statisticSearch?.row?.firstOrNull()?.DATA_VALUE
        }.getOrNull()

        // 분기 데이터 fallback (GDP 등)
        val value = dailyValue ?: runCatching {
            val eDate = LocalDate.parse(event.date)
            val quarter = "${eDate.year}Q${(eDate.monthValue - 1) / 3 + 1}"
            val prevQuarter = if (eDate.monthValue <= 3) "${eDate.year - 1}Q4"
                else "${eDate.year}Q${(eDate.monthValue - 1) / 3}"

            // 발표일 기준 더 최신 분기부터 시도 (속보치는 직전 분기 데이터)
            listOf(prevQuarter, quarter).firstNotNullOfOrNull { q ->
                runCatching {
                    ecosClient.getStatistics(tableCode, "Q", q, q, itemCode).statisticSearch?.row?.firstOrNull()?.DATA_VALUE
                }.getOrNull()
            }
        }.getOrNull() ?: return event

        val displayValue = formatEventValue(value, unit) ?: "$value$unit"
        val finalName = name ?: event.name

        if (persistToDb && event.id != null) {
            calendarEventRepository.findById(event.id).ifPresent { entity ->
                if (name != null) entity.name = name
                entity.value = displayValue
                entity.source = "ECOS"
                calendarEventRepository.save(entity)
            }
            return event.copy(name = finalName, value = displayValue, source = "ECOS")
        }
        return event.copy(name = finalName, value = displayValue)
    }

    private fun enrichFromFred(event: CalendarEvent, seriesId: String, name: String, unit: String, persistToDb: Boolean): CalendarEvent {
        val value = runCatching {
            val eventDate = LocalDate.parse(event.date)
            // 회의일 당일 또는 이전 7일 내 값 조회 (DFEDTARU는 회의 다음 영업일에 새 rate → 다양한 날짜 범위 필요)
            val obsStart = eventDate.minusDays(7).format(DATE_FMT)
            val obsEnd = eventDate.format(DATE_FMT)
            // 발표일(KST) 관측값이 아직 없으면 직전 값은 결정 전 금리라 미발표로 둔다 (DFEDTARU 는 주말 포함 매일 관측값이 있음)
            fredClient.getSeriesObservations(seriesId, observationStart = obsStart, observationEnd = obsEnd)
                .observations?.filter { it.value != "." }?.lastOrNull()?.takeIf { it.date == event.date }?.value
        }.getOrNull() ?: return event

        val displayValue = formatEventValue(value, unit) ?: "$value$unit"

        if (persistToDb && event.id != null) {
            calendarEventRepository.findById(event.id).ifPresent { entity ->
                entity.name = name
                entity.value = displayValue
                entity.source = "FRED"
                calendarEventRepository.save(entity)
            }
            return event.copy(name = name, value = displayValue, source = "FRED")
        }
        return event.copy(name = name, value = displayValue)
    }

    // ==================================================================================
    // Freeze / Refresh (과거 월 DB 저장)
    // ==================================================================================

    /**
     * 트랜잭션을 걸지 않는다. `apiEvents` 가 없으면 외부 API 조회(fetchApiEvents)가 선행되는데
     * 그 구간까지 트랜잭션에 넣을 이유가 없다. delete + insert 의 원자성은 [CalendarFreezeWriter] 가 보장한다.
     * (이 메서드는 같은 클래스 안에서 호출되므로 @Transactional 을 붙여도 프록시를 우회해 적용되지 않는다.)
     */
    fun freezeMonth(year: Int, month: Int, apiEvents: List<CalendarEvent>? = null) {
        val events = apiEvents ?: fetchApiEvents(year, month)

        val entities = events.map { event ->
            CalendarEventEntity(
                eventDate = LocalDate.parse(event.date),
                name = event.name,
                country = event.country,
                value = event.value,
                type = event.type,
                source = event.source,
                year = year,
                month = month,
            )
        }
        calendarFreezeWriter.replaceApiEvents(year, month, entities)
        log.debug { "캘린더 이벤트 freeze: $year-$month (${entities.size}건)" }
    }

    /**
     * 과거 월만 DB 에 확정(freeze)한다. 현재/미래 월을 확정하면 발표 전 빈 값이 굳어
     * 과거 월이 된 뒤에도 DB 값이 계속 읽히므로, 해당 월의 API 이벤트는 비우고 캐시만 무효화한다.
     */
    fun refreshEvents(year: Int, month: Int) {
        val isPast = YearMonth.of(year, month).isBefore(YearMonth.now().minusMonths(FREEZE_GRACE_MONTHS))
        if (isPast) freezeMonth(year, month) else calendarFreezeWriter.replaceApiEvents(year, month, emptyList())
        runCatching { redisTemplate.delete("${CACHE_PREFIX}events:$year:$month") }
    }

    private fun CalendarEventEntity.toCalendarEvent(today: LocalDate): CalendarEvent = CalendarEvent(
        id = this.id,
        date = this.eventDate.format(DATE_FMT),
        name = this.name,
        country = this.country,
        value = this.value,
        isFuture = this.eventDate.isAfter(today),
        type = this.type,
        source = this.source,
    )
}
