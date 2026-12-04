package com.example.investfeed.domain.notification.service

import com.example.investfeed.domain.goal.entity.GoalType
import com.example.investfeed.domain.notification.config.NotificationWebSocketHandler
import com.example.investfeed.domain.notification.dto.req.NotificationListReq
import com.example.investfeed.domain.notification.dto.req.NotificationPeriod
import com.example.investfeed.domain.notification.dto.res.NotificationPageRes
import com.example.investfeed.domain.notification.dto.res.NotificationRes
import com.example.investfeed.domain.notification.entity.*
import jakarta.persistence.criteria.Predicate
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.data.repository.query.FluentQuery
import java.time.LocalDateTime
import com.example.investfeed.domain.notification.repository.PriceTargetRepository
import com.example.investfeed.domain.notification.repository.NotificationAlertLogRepository
import com.example.investfeed.domain.notification.repository.NotificationRepository
import com.example.investfeed.domain.us.stock.service.UsSessionBaseService
import com.fasterxml.jackson.databind.ObjectMapper
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
class NotificationService(
    private val notificationRepository: NotificationRepository,
    private val alertLogRepository: NotificationAlertLogRepository,
    private val priceTargetRepository: PriceTargetRepository,
    private val notificationWebSocketHandler: NotificationWebSocketHandler,
    private val objectMapper: ObjectMapper,
    private val linkResolver: NotificationLinkResolver,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        const val MAX_PAGE_SIZE = 50
    }

    /**
     * 조건에 맞는 알림을 최신순(id 내림차순)으로 limit 건씩 준다. after 가 있으면 그보다 새로운 알림을 개수 제한 없이 전부 준다.
     * includePrivate: 목표·리밸런싱 알림의 숫자까지 담을지 (2차 인증 경로에서만 true)
     */
    fun getNotifications(memberId: Long, req: NotificationListReq, includePrivate: Boolean = false): NotificationPageRes {
        val spec = listSpec(memberId, req)
        val newestFirst = Sort.by(Sort.Direction.DESC, "id")
        val (rows, hasMore) = if (req.after != null) {
            notificationRepository.findAll(spec, newestFirst) to false
        } else {
            val size = req.limit.coerceIn(1, MAX_PAGE_SIZE)
            // 한 건 더 받아 다음 묶음이 있는지 본다 (Page 의 count 쿼리 없이)
            val fetched: List<Notification> = notificationRepository.findBy(spec) { q: FluentQuery.FetchableFluentQuery<Notification> ->
                q.sortBy(newestFirst).limit(size + 1).all()
            }
            fetched.take(size) to (fetched.size > size)
        }
        val links = linkResolver.links(rows)
        return NotificationPageRes(
            items = rows.map { NotificationRes.from(it, links[it.id], includePrivate) },
            nextCursor = if (hasMore) rows.last().id else null,
        )
    }

    private fun listSpec(memberId: Long, req: NotificationListReq) = Specification<Notification> { root, _, cb ->
        val predicates = mutableListOf<Predicate>(cb.equal(root.get<Long>("memberId"), memberId))
        req.assetType?.let { predicates.add(cb.equal(root.get<AssetType>("assetType"), it)) }
        req.types?.takeIf { it.isNotEmpty() }?.let { predicates.add(root.get<NotificationType>("type").`in`(it)) }
        req.period?.let { predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), periodStart(it))) }
        req.keyword?.trim()?.takeIf { it.isNotEmpty() }?.let {
            predicates.add(cb.like(cb.lower(root.get("assetName")), "%${escapeLike(it.lowercase())}%", '\\'))
        }
        if (req.unreadOnly) predicates.add(cb.isFalse(root.get("isRead")))
        if (req.after != null) {
            predicates.add(cb.greaterThan(root.get("id"), req.after))
        } else if (req.before != null) {
            predicates.add(cb.lessThan(root.get("id"), req.before))
        }
        cb.and(*predicates.toTypedArray())
    }

    private fun periodStart(period: NotificationPeriod): LocalDateTime {
        val now = LocalDateTime.now()
        return when (period) {
            NotificationPeriod.TODAY -> now.toLocalDate().atStartOfDay()
            NotificationPeriod.WEEK -> now.minusDays(7)
            NotificationPeriod.MONTH -> now.minusDays(30)
        }
    }

    /** 검색어의 % _ \ 를 글자 그대로 찾도록 감싼다 */
    private fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    fun getUnreadCount(memberId: Long): Int {
        return notificationRepository.countByMemberIdAndIsReadFalse(memberId)
    }

    @Transactional
    fun markAsRead(memberId: Long, notificationId: Long) {
        val notification = notificationRepository.findById(notificationId).orElse(null) ?: return
        if (notification.memberId == memberId) {
            notification.isRead = true
            notificationRepository.save(notification)
        }
    }

    @Transactional
    fun markAllAsRead(memberId: Long) {
        val notifications = notificationRepository.findByMemberIdAndIsReadFalseOrderByCreatedAtDesc(memberId)
        notifications.forEach { it.isRead = true }
        notificationRepository.saveAll(notifications)
    }

    @Transactional
    fun createPriceAlert(
        memberId: Long,
        assetType: AssetType,
        assetCode: String,
        assetName: String,
        threshold: Double,
        direction: Direction,
        fluRt: Double,
        alertDate: LocalDate = LocalDate.now(),
        price: Double? = null,
        extSession: UsSessionBaseService.ExtSession? = null,
    ): Boolean {
        val today = alertDate

        if (isPriceAlertSent(memberId, assetType, assetCode, threshold, direction, today, extSession)) return false

        val notification = Notification(
            memberId = memberId,
            type = NotificationType.PRICE,
            assetType = assetType,
            assetCode = assetCode,
            assetName = assetName,
            threshold = threshold,
            direction = direction,
            fluRt = fluRt,
            price = price,
            session = extSession?.name,
        )
        notificationRepository.save(notification)

        alertLogRepository.save(
            NotificationAlertLog(
                memberId = memberId,
                assetType = assetType,
                assetCode = assetCode,
                threshold = threshold,
                direction = direction,
                alertDate = today,
                session = alertSession(extSession),
            )
        )

        try {
            val res = NotificationRes.from(notification, linkResolver.link(notification))
            val message = objectMapper.writeValueAsString(res)
            notificationWebSocketHandler.sendToUser(memberId, message)
        } catch (e: Exception) {
            log.warn { "WebSocket 알림 전송 실패: ${e.message}" }
        }
        return true
    }

    fun isPriceAlertSent(
        memberId: Long,
        assetType: AssetType,
        assetCode: String,
        threshold: Double,
        direction: Direction,
        alertDate: LocalDate = LocalDate.now(),
        extSession: UsSessionBaseService.ExtSession? = null,
    ): Boolean = alertLogRepository.existsByMemberIdAndAssetTypeAndAssetCodeAndThresholdAndDirectionAndAlertDateAndSession(
        memberId, assetType, assetCode, threshold, direction, alertDate, alertSession(extSession)
    )

    @Transactional
    fun recordPriceAlertSent(
        memberId: Long,
        assetType: AssetType,
        assetCode: String,
        threshold: Double,
        direction: Direction,
        alertDate: LocalDate = LocalDate.now(),
        extSession: UsSessionBaseService.ExtSession? = null,
    ) {
        if (isPriceAlertSent(memberId, assetType, assetCode, threshold, direction, alertDate, extSession)) return
        alertLogRepository.save(
            NotificationAlertLog(
                memberId = memberId,
                assetType = assetType,
                assetCode = assetCode,
                threshold = threshold,
                direction = direction,
                alertDate = alertDate,
                session = alertSession(extSession),
            )
        )
    }

    /** 미국 장외 급등락은 정규장과 따로 센다 — 장외에서 -5%를 보냈어도 다음 정규장 -5%는 다시 보낸다 (2026-10-29) */
    private fun alertSession(extSession: UsSessionBaseService.ExtSession?): AlertSession =
        if (extSession != null) AlertSession.EXT else AlertSession.REGULAR

    @Transactional
    fun createPriceTargetAlert(priceTarget: PriceTarget, currentPrice: Double) {
        val notification = Notification(
            memberId = priceTarget.memberId,
            type = NotificationType.TARGET_PRICE,
            assetType = priceTarget.assetType,
            assetCode = priceTarget.assetCode,
            assetName = priceTarget.assetName,
            threshold = priceTarget.targetPrice.toDouble(),
            direction = if (priceTarget.direction == PriceTargetDirection.ABOVE) Direction.TARGET_ABOVE else Direction.TARGET_BELOW,
            fluRt = currentPrice
        )
        notificationRepository.save(notification)

        // 1회 알림 후 자동 삭제
        priceTargetRepository.delete(priceTarget)

        try {
            val res = NotificationRes.from(notification, linkResolver.link(notification))
            val message = objectMapper.writeValueAsString(res)
            notificationWebSocketHandler.sendToUser(priceTarget.memberId, message)
        } catch (e: Exception) {
            log.warn { "목표가 WebSocket 알림 전송 실패: ${e.message}" }
        }
    }

    @Transactional
    fun createGoalAlert(
        memberId: Long,
        goalType: GoalType,
        targetAmount: Long,
        currentAmount: Long
    ) {
        val now = LocalDate.now()

        // 중복 방지: 월간은 월 1번, 연간은 연 1번, 총 자산은 목표 변경 전까지 1번
        val alertDate = when (goalType) {
            GoalType.MONTHLY_REALIZED_PNL -> LocalDate.of(now.year, now.monthValue, 1)
            GoalType.YEARLY_REALIZED_PNL -> LocalDate.of(now.year, 1, 1)
            GoalType.TOTAL_ASSET -> LocalDate.of(2000, 1, 1)
        }
        val alreadySent = alertLogRepository.existsByMemberIdAndAssetTypeAndAssetCodeAndThresholdAndDirectionAndAlertDate(
            memberId, AssetType.TOTAL, goalType.name, targetAmount.toDouble(), Direction.GOAL_ACHIEVED, alertDate
        )
        if (alreadySent) return

        val notification = Notification(
            memberId = memberId,
            type = NotificationType.GOAL,
            assetType = AssetType.TOTAL,
            assetCode = goalType.name,
            assetName = when (goalType) {
                GoalType.TOTAL_ASSET -> "목표 총 자산"
                GoalType.MONTHLY_REALIZED_PNL -> "월간 실현손익 목표"
                GoalType.YEARLY_REALIZED_PNL -> "연간 실현손익 목표"
            },
            threshold = targetAmount.toDouble(),
            direction = Direction.GOAL_ACHIEVED,
            fluRt = currentAmount.toDouble()
        )
        notificationRepository.save(notification)

        alertLogRepository.save(
            NotificationAlertLog(
                memberId = memberId,
                assetType = AssetType.TOTAL,
                assetCode = goalType.name,
                threshold = targetAmount.toDouble(),
                direction = Direction.GOAL_ACHIEVED,
                alertDate = alertDate
            )
        )

        try {
            val res = NotificationRes.from(notification, linkResolver.link(notification))
            val message = objectMapper.writeValueAsString(res)
            notificationWebSocketHandler.sendToUser(memberId, message)
        } catch (e: Exception) {
            log.warn { "투자 목표 WebSocket 알림 전송 실패: ${e.message}" }
        }
    }

    @Transactional
    fun createApiKeyExpiryAlert(
        memberId: Long,
        apiKeyId: Long,
        brokerName: String,
        direction: Direction,
        daysLeft: Int
    ) {
        val assetCode = "API_KEY_$apiKeyId"

        val alertDate = if (direction == Direction.API_KEY_AUTH_FAILED) {
            LocalDate.now()
        } else {
            LocalDate.of(2000, 1, 1) // 고정값 — API Key 삭제/재등록 시 새 id 부여되므로 assetCode 로 구분
        }
        val alreadySent = alertLogRepository.existsByMemberIdAndAssetTypeAndAssetCodeAndThresholdAndDirectionAndAlertDate(
            memberId, AssetType.TOTAL, assetCode, 0.0, direction, alertDate
        )
        if (alreadySent) return

        val assetName = when (direction) {
            Direction.API_KEY_EXPIRY_30D -> "${brokerName} API Key 유효기간이 30일 남았습니다"
            Direction.API_KEY_EXPIRY_7D -> "${brokerName} API Key 유효기간이 7일 남았습니다"
            Direction.API_KEY_EXPIRED -> "${brokerName} API Key 유효기간이 만료되었습니다"
            Direction.API_KEY_AUTH_FAILED -> "${brokerName} API Key 인증에 실패했습니다. 키 재등록이 필요합니다"
            else -> "${brokerName} API Key 알림"
        }

        val notification = Notification(
            memberId = memberId,
            type = NotificationType.API_KEY,
            assetType = AssetType.TOTAL,
            assetCode = assetCode,
            assetName = assetName,
            threshold = 0.0,
            direction = direction,
            fluRt = daysLeft.toDouble()
        )
        notificationRepository.save(notification)

        alertLogRepository.save(
            NotificationAlertLog(
                memberId = memberId,
                assetType = AssetType.TOTAL,
                assetCode = assetCode,
                threshold = 0.0,
                direction = direction,
                alertDate = alertDate
            )
        )

        try {
            val res = NotificationRes.from(notification, linkResolver.link(notification))
            val message = objectMapper.writeValueAsString(res)
            notificationWebSocketHandler.sendToUser(memberId, message)
        } catch (e: Exception) {
            log.warn { "API Key 만료 WebSocket 알림 전송 실패: ${e.message}" }
        }
    }

    @Transactional
    fun createSchedulerFailureAlert(memberId: Long, schedulerName: String, title: String) {
        val notification = Notification(
            memberId = memberId,
            type = NotificationType.SCHEDULER,
            assetType = AssetType.TOTAL,
            assetCode = "SCHEDULER_$schedulerName",
            assetName = title,
            threshold = 0.0,
            direction = Direction.SCHEDULER_FAILED,
            fluRt = 0.0,
        )
        notificationRepository.save(notification)

        try {
            val res = NotificationRes.from(notification, linkResolver.link(notification))
            notificationWebSocketHandler.sendToUser(memberId, objectMapper.writeValueAsString(res))
        } catch (e: Exception) {
            log.warn { "스케줄러 실패 WebSocket 알림 전송 실패: ${e.message}" }
        }
    }
}
