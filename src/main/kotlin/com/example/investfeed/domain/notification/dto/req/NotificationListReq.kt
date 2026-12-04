package com.example.investfeed.domain.notification.dto.req

import com.example.investfeed.domain.notification.entity.AssetType
import com.example.investfeed.domain.notification.entity.NotificationType

/**
 * 알림 목록 조회 조건. 최신순(id 내림차순)으로 limit 건씩 나눠 준다.
 * - before: 이 id 보다 오래된 알림부터 (다음 묶음 커서)
 * - after: 이 id 보다 새로운 알림 전부 (화면을 열어 둔 동안 새로 온 알림 채우기). limit·before 는 무시
 */
data class NotificationListReq(
    val assetType: AssetType? = null,
    val types: List<NotificationType>? = null,  // 종류 필터 (화면의 "가격" = PRICE·TRADE·TARGET_PRICE)
    val period: NotificationPeriod? = null,
    val keyword: String? = null,                // 종목명 부분 일치 (대소문자 무시)
    val unreadOnly: Boolean = false,
    val before: Long? = null,
    val after: Long? = null,
    val limit: Int = 50,
)

/** 기간 필터. 오늘 = 오늘 0시부터, 최근 7일·30일 = 지금부터 거꾸로 7일·30일 */
enum class NotificationPeriod { TODAY, WEEK, MONTH }
