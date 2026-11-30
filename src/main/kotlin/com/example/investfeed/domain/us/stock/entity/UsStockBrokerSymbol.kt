package com.example.investfeed.domain.us.stock.entity

import com.example.investfeed.domain.holding.entity.Broker
import jakarta.persistence.*
import java.time.LocalDateTime

/**
 * 미국 종목의 증권사별 종목코드. 같은 종목이라도 증권사마다 표기가 다르다 (키움 BRKb / 토스 BRK.B).
 * 서비스 종목 키(us_stock_master 의 stex_tp, stk_cd)로 잇는다. 마스터는 매일 다시 넣어 id 가 바뀌므로 id 로 잇지 않는다.
 * 그 증권사에서 거래할 수 없는 종목은 행이 없다.
 */
@Entity
@Table(name = "us_stock_broker_symbol")
class UsStockBrokerSymbol(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(nullable = false)
    val stexTp: String,

    @Column(nullable = false)
    val stkCd: String, // 서비스 종목 키 (us_stock_master.stk_cd)

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "broker_id", nullable = false)
    val broker: Broker,

    @Column(nullable = false)
    val symbol: String, // 그 증권사 API 에 보내는 코드

    @Column(nullable = false)
    val updatedAt: LocalDateTime = LocalDateTime.now(),
)
