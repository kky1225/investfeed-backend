package com.example.investfeed.domain.holding.entity

import jakarta.persistence.*
import java.math.BigDecimal
import java.time.LocalDateTime

@Entity
@Table(name = "member_holdings")
class MemberHolding(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(name = "member_id", nullable = false)
    val memberId: Long,

    @Column(name = "stk_cd", nullable = false)
    var stkCd: String,

    @Column(name = "stk_nm", nullable = false)
    var stkNm: String,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "broker_id", nullable = false)
    val broker: Broker,

    // 수량·매수단가: 주식은 정수, 코인은 소수 8자리까지
    @Column(name = "pur_price", precision = 22, scale = 8)
    var purPrice: BigDecimal? = null,

    @Column(precision = 22, scale = 8)
    var quantity: BigDecimal? = null,

    @Column(name = "pur_amt")
    var purAmt: Long? = null,

    @Column(name = "display_order")
    var displayOrder: Int = 0,

    val createdAt: LocalDateTime = LocalDateTime.now(),

    var updatedAt: LocalDateTime = LocalDateTime.now()
)
