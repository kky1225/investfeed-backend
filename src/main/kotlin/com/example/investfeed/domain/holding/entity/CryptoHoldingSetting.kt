package com.example.investfeed.domain.holding.entity

import jakarta.persistence.*
import java.time.LocalDateTime

/** 회원별 코인 보유 설정. 회원당 1행이고, 행이 없으면 추산 금액을 포함한다 */
@Entity
@Table(name = "crypto_holding_setting")
class CryptoHoldingSetting(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(name = "member_id", nullable = false, unique = true)
    val memberId: Long,

    @Column(name = "estimate_enabled", nullable = false)
    var estimateEnabled: Boolean = true,   // 원화 마켓에 없는 코인의 추산 금액 포함

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
)
