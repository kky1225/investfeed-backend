package com.example.investfeed.domain.notification.dto.res

/** 알림 목록 한 묶음. nextCursor 가 있으면 before=nextCursor 로 다음 묶음을 받는다 */
data class NotificationPageRes(
    val items: List<NotificationRes>,
    val nextCursor: Long?,
)
