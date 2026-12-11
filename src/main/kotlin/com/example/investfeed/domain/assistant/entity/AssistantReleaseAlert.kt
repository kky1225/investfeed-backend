package com.example.investfeed.domain.assistant.entity

import jakarta.persistence.*
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.LocalDate
import java.time.LocalDateTime

@Entity
@Table(
    name = "assistant_release_alert",
    uniqueConstraints = [UniqueConstraint(columnNames = ["country", "event_date", "event_name"])]
)
class AssistantReleaseAlert(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(name = "target_key", nullable = false, length = 30)
    val targetKey: String,

    @Column(nullable = false, length = 5)
    val country: String,

    @Column(name = "event_date", nullable = false)
    val eventDate: LocalDate,

    @Column(name = "event_name", nullable = false, length = 200)
    val eventName: String,

    @Column(nullable = false, length = 100)
    val value: String,

    @Column(name = "prev_value", length = 100)
    val prevValue: String? = null,

    @Column(nullable = false)
    val suppressed: Boolean = false,

    @Column(name = "detected_at", nullable = false)
    val detectedAt: LocalDateTime,

    @Column(name = "headline_text", nullable = false, length = 300)
    val headlineText: String,

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    val body: String,

    // 알린 값이 API 반영 전 공식 보도자료 값인지 (현재 한국 CPI 만). true 일 때만 API 값과 한 번 비교해 정정한다 (2026-12-07)
    @Column(name = "from_press", nullable = false)
    val fromPress: Boolean = false,

    // API(ECOS) 값이 처음 생겨 보도자료 값과 비교한 결과. 비교는 한 번만 한다 (claimConfirmation 으로만 쓴다)
    @Column(name = "confirmed_value", length = 100)
    val confirmedValue: String? = null,

    @Column(name = "confirmed_at")
    val confirmedAt: LocalDateTime? = null,

    // 값이 달라 정정 알림 발송 대상이 됐는지 (발송 시도 기록. 회원별 게시 성공 여부는 아님, markCorrected 로만 쓴다)
    @Column(nullable = false)
    val corrected: Boolean = false,

    @Column(name = "created_at", nullable = false)
    val createdAt: LocalDateTime = LocalDateTime.now(),
)
