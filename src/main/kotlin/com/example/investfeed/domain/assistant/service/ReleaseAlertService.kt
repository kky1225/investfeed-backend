package com.example.investfeed.domain.assistant.service

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.assistant.dto.factsheet.ReleaseFact
import com.example.investfeed.domain.assistant.dto.message.MessageBody
import com.example.investfeed.domain.assistant.entity.AssistantReleaseAlert
import com.example.investfeed.domain.assistant.repository.AssistantReleaseAlertRepository
import com.example.investfeed.domain.auth.repository.MemberRepository
import com.example.investfeed.domain.calendar.dto.res.CalendarEvent
import com.example.investfeed.domain.calendar.service.EconomicCalendarService
import com.example.investfeed.domain.notification.service.AlertExclusionService
import com.fasterxml.jackson.databind.ObjectMapper
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

private fun CalendarEvent.isUsFred() = country == "US" && source == "FRED" && type == "INDICATOR"

/** 발표 알림 대상 지표. 캘린더 이벤트에 고정 id·시리즈 코드가 없어 국가·소스·이름으로 식별한다 */
enum class ReleaseTarget(
    val label: String,
    val country: String,
    val historyCode: String,       // EconomicCalendarService.getIndicatorHistory 코드 (US=seriesId, KR=tableCode)
    val prevLabel: String,
    val matcher: (CalendarEvent) -> Boolean,
) {
    US_FOMC("FOMC 기준금리", "US", "DFEDTARU", "직전", { it.type == "US_RATE_DECISION" }),
    KR_BASE_RATE("한국 기준금리", "KR", "722Y001", "직전", { it.type == "RATE_DECISION" }),
    KR_GDP("한국 GDP 성장률", "KR", "200Y102", "전기", { it.type == "GDP_RELEASE" }),
    US_CPI("미국 CPI", "US", "CPIAUCNS", "전월", { it.isUsFred() && it.name.endsWith("소비자물가지수(전년동월비)") }),
    US_PCE("미국 근원 PCE 물가", "US", "PCEPILFE", "전월", { it.isUsFred() && it.name.endsWith("근원 PCE 물가지수(전년동월비)") }),
    US_PPI("미국 PPI 전월비", "US", "PPIFIS", "전월", { it.isUsFred() && it.name.endsWith("생산자물가지수(전월비)") }),
    US_PAYROLL("미국 비농업고용", "US", "PAYEMS", "전월", { it.isUsFred() && it.name.endsWith("비농업고용") }),
    US_UNRATE("미국 실업률", "US", "UNRATE", "전월", { it.isUsFred() && it.name.endsWith("실업률") }),
    US_GDP("미국 GDP 성장률", "US", "A191RL1Q225SBEA", "전기", { it.isUsFred() && it.name.contains(" GDP ") }),
    KR_CPI("한국 CPI", "KR", "901Y009", "전월", { it.type == "CPI_RELEASE" });

    fun isFresh(eventDate: LocalDate, today: LocalDate): Boolean = !eventDate.isBefore(today.minusDays(7))

    val historyByObservation: Boolean get() = this == KR_CPI || this == KR_GDP

    companion object {
        fun match(e: CalendarEvent): ReleaseTarget? = entries.firstOrNull { it.matcher(e) }
    }
}

@Service
class ReleaseAlertService(
    private val economicCalendarService: EconomicCalendarService,
    private val releaseRepository: AssistantReleaseAlertRepository,
    private val assistantSettingService: AssistantSettingService,
    private val memberRepository: MemberRepository,
    private val alertExclusionService: AlertExclusionService,
    private val timelineService: TimelineService,
    private val telegramNotifier: TelegramNotifier,
    private val objectMapper: ObjectMapper,
) {
    private val log = KotlinLogging.logger {}

    data class RunResult(val scanned: Int, val saved: Int, val suppressed: Int, val posted: Int, val corrected: Int, val seed: Boolean)

    fun run(now: LocalDateTime = LocalDateTime.now()): RunResult {
        val today = now.toLocalDate()
        val months = listOf(YearMonth.from(today), YearMonth.from(today).minusMonths(1))
        val events = months.flatMap { ym ->
            runCatching { economicCalendarService.listEvents(ym.year, ym.monthValue).events }
                .onFailure { log.failure(it) { "발표 알림 캘린더 조회 실패: $ym" } }.getOrDefault(emptyList())
        }
        val seed = releaseRepository.count() == 0L
        var saved = 0; var suppressedCount = 0; var posted = 0; var corrected = 0
        events.forEach { e ->
            val target = ReleaseTarget.match(e) ?: return@forEach
            val value = e.value?.takeIf { it.isNotBlank() } ?: return@forEach
            if (e.isFuture) return@forEach
            val eventDate = runCatching { LocalDate.parse(e.date) }.getOrNull() ?: return@forEach
            val existing = releaseRepository.findByCountryAndEventDateAndEventName(e.country, eventDate, e.name)
            if (existing != null) {
                runCatching { if (correctIfChanged(existing, target, e, value, today, now)) corrected++ }
                    .onFailure { log.failure(it) { "발표 정정 확인 실패: alertId=${existing.id}" } }
                return@forEach
            }

            val suppressed = seed || !target.isFresh(eventDate, today)
            // 대체 지표(전년비 대신 전월비 등, note 있음)면 이력의 직전 값과 지표가 달라 비교값을 붙이지 않고 안내를 값 뒤에 붙인다 (2026-11-11)
            val prev = if (suppressed || e.note != null) null else prevValue(target, eventDate, e.name)
            val shown = e.note?.let { "$value · $it" } ?: value
            val fact = ReleaseFact(target.name, e.country, eventDate, e.name, shown, prev, now)
            val body = AlertTemplateRenderer.renderRelease(fact, target)
            val entity = try {
                releaseRepository.save(
                    AssistantReleaseAlert(
                        targetKey = target.name, country = e.country, eventDate = eventDate, eventName = e.name.take(200),
                        value = value.take(100), prevValue = prev?.take(100), suppressed = suppressed, detectedAt = now,
                        headlineText = body.headline.text.take(300), body = objectMapper.writeValueAsString(body),
                        fromPress = e.source == EconomicCalendarService.SOURCE_PRESS,
                    )
                )
            } catch (ex: DataIntegrityViolationException) {
                return@forEach
            }
            saved++
            if (suppressed) { suppressedCount++; return@forEach }
            posted += deliver(entity.id, body, AlertTemplateRenderer.renderReleaseTelegram(fact, target), "발표")
        }
        return RunResult(events.size, saved, suppressedCount, posted, corrected, seed)
    }

    /**
     * 보도자료 값으로 알린 한국 CPI 에 ECOS 값이 처음 생기면 한 번만 비교한다 (2026-12-07 합의).
     * 숫자가 다르면 warn 1건, 그리고 원 알림이 실제로 나갔고 발표일로부터 7일 이내면 정정 알림을 보낸다.
     * ECOS 로 처음 알렸거나(fromPress=false) 이미 비교했으면 아무것도 하지 않는다. 정정 알림을 보냈으면 true
     */
    private fun correctIfChanged(
        alert: AssistantReleaseAlert, target: ReleaseTarget, e: CalendarEvent, value: String, today: LocalDate, now: LocalDateTime,
    ): Boolean {
        if (target != ReleaseTarget.KR_CPI || !alert.fromPress || alert.confirmedAt != null) return false
        if (e.source == EconomicCalendarService.SOURCE_PRESS) return false   // 아직 ECOS 반영 전

        if (releaseRepository.claimConfirmation(alert.id, value.take(100), now) != 1) return false
        if (sameNumber(alert.value, value)) return false

        log.warn { "발표 값 정정: ${e.name} 보도자료=${alert.value} ECOS=$value alertId=${alert.id}" }
        if (alert.suppressed || !target.isFresh(alert.eventDate, today)) return false
        releaseRepository.markCorrected(alert.id)

        val fact = ReleaseFact(target.name, alert.country, alert.eventDate, e.name, value, null, now)
        deliver(
            alert.id,
            AlertTemplateRenderer.renderReleaseCorrection(fact, alert.value, target),
            AlertTemplateRenderer.renderReleaseCorrectionTelegram(fact, alert.value, target),
            "정정",
        )
        return true
    }

    /** "2.7%" ↔ "2.7%" 를 숫자로 비교 (0 과 -0 은 같다). 숫자로 못 읽으면 문자열로 */
    private fun sameNumber(a: String, b: String): Boolean {
        fun num(s: String) = s.replace("%", "").replace(",", "").trim().toBigDecimalOrNull()
        val x = num(a); val y = num(b)
        return if (x != null && y != null) x.compareTo(y) == 0 else a == b
    }

    /** 발표 알림 설정이 켜진 회원(알림 제외 회원 빼고)에게 타임라인 게시 + 텔레그램. 게시 건수를 돌려준다 */
    private fun deliver(alertId: Long, body: MessageBody, telegramText: String, kind: String): Int {
        val finalBody = body.copy(refs = mapOf("alertId" to alertId))
        val excluded = alertExclusionService.excludedMemberIds()
        var posted = 0
        memberRepository.findAll()
            .filter { it.id !in excluded && assistantSettingService.findOrDefault(it.id).releaseAlertEnabled }
            .forEach { member ->
                runCatching { timelineService.postMessage(member.id, finalBody, refAlertId = alertId); posted++ }
                    .onSuccess {
                        runCatching { telegramNotifier.notify(member.id, telegramText) }
                            .onFailure { log.failure(it) { "$kind 알림 텔레그램 발송 실패: member=${member.loginId} alertId=$alertId" } }
                    }
                    .onFailure { log.failure(it) { "$kind 알림 회원 게시 실패: member=${member.loginId} alertId=$alertId" } }
            }
        return posted
    }

    private fun prevValue(target: ReleaseTarget, eventDate: LocalDate, eventName: String): String? = runCatching {
        val history = economicCalendarService.getIndicatorHistory(target.historyCode, target.country) ?: return@runCatching null
        // 관측 기간 키 이력을 발표일과 비교하면 이번 발표분 자신(예: 10/2 발표의 9월분)이 직전으로 잡힌다 → 이벤트의 기준 기간과 비교
        // 이벤트 이름 접두어: "2026-09 소비자물가지수(전년동월비)", "2026Q2 GDP"
        val key = if (target.historyByObservation) normalizeDateKey(eventName.substringBefore(" ")) ?: return@runCatching null
            else eventDate.toString().replace("-", "")
        val point = history.data
            .mapNotNull { p -> normalizeDateKey(p.date)?.let { it to p } }
            .filter { (k, _) -> k < key }
            .maxByOrNull { (k, _) -> k }?.second ?: return@runCatching null
        EconomicCalendarService.formatEventValue(point.value, history.unit)
    }.onFailure { log.failure(it) { "발표 알림 전월 값 조회 실패: ${target.name}" } }.getOrNull()

    /** 이력 포인트 날짜는 YYYY-MM-DD / YYYYMM / YYYYMMDD / YYYYQn 이 섞여 있어 8자리 키로 맞춘다 */
    private fun normalizeDateKey(raw: String): String? {
        val q = Regex("^(\\d{4})Q([1-4])$").find(raw)
        if (q != null) return q.groupValues[1] + "%02d".format((q.groupValues[2].toInt() - 1) * 3 + 1) + "01"
        val digits = raw.filter { it.isDigit() }
        return when (digits.length) { 6 -> digits + "01"; 8 -> digits; else -> null }
    }
}
