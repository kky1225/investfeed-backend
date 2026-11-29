package com.example.investfeed.domain.notification.dto.res

import com.example.investfeed.domain.notification.entity.*
import java.time.LocalDateTime

data class NotificationRes(
    val id: Long,
    val type: NotificationType,
    val assetType: AssetType,
    val assetCode: String,
    val assetName: String,
    val threshold: Double?,     // 목표·리밸런싱 알림은 2차 인증 조회에서만 채운다
    val direction: Direction,
    val fluRt: Double?,         // 목표·리밸런싱 알림은 2차 인증 조회에서만 채운다
    val price: Double?,
    val session: String?,
    val isRead: Boolean,
    val createdAt: LocalDateTime,
    val link: String? = null,
) {
    companion object {
        /** 숫자가 계좌 정보인 알림 (목표 금액, 리밸런싱 비중). 목표·리밸런싱 화면처럼 2차 인증 뒤에서만 숫자를 보여 준다 */
        private val PRIVATE_VALUE_TYPES = setOf(NotificationType.GOAL, NotificationType.REBALANCING)

        /**
         * includePrivate: 목표·리밸런싱 알림의 숫자까지 담을지. 2차 인증 경로(/api/notifications/secure)에서만 true.
         * 실시간 알림(웹소켓)은 보내는 순간의 2차 인증을 알 수 없으므로 늘 숫자를 뺀다.
         */
        fun from(notification: Notification, link: String? = null, includePrivate: Boolean = false): NotificationRes {
            val hidden = !includePrivate && notification.type in PRIVATE_VALUE_TYPES
            return NotificationRes(
                id = notification.id,
                type = notification.type,
                assetType = notification.assetType,
                assetCode = notification.assetCode,
                assetName = notification.assetName,
                threshold = if (hidden) null else notification.threshold,
                direction = notification.direction,
                fluRt = if (hidden) null else notification.fluRt,
                price = notification.price,
                session = notification.session,
                isRead = notification.isRead,
                createdAt = notification.createdAt,
                link = link,
            )
        }
    }
}
