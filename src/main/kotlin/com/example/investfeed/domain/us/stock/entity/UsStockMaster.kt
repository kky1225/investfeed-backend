package com.example.investfeed.domain.us.stock.entity

import jakarta.persistence.*
import java.time.LocalDateTime

@Entity
@Table(name = "us_stock_master")
class UsStockMaster(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(nullable = false)
    val stexTp: String, // NA:AMEX, ND:NASDAQ, NY:NYSE

    @Column(nullable = false)
    val stkCd: String,

    @Column
    val stkNm: String? = null,

    @Column
    val stkEnm: String? = null, // 종목영문명

    @Column
    val mkgb: String? = null, // 거래소명

    @Column
    val upgb: String? = null, // 업종명

    @Column
    val isEtf: String? = null,

    @Column
    val tossSymbol: String? = null, // 토스 종목코드 (키움 BRKb ↔ 토스 표기). 토스에 없는 종목이면 null


    @Column(nullable = false)
    val updatedAt: LocalDateTime = LocalDateTime.now()
)
