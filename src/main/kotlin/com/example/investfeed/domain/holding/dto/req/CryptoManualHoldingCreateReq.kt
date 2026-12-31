package com.example.investfeed.domain.holding.dto.req

import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import java.math.BigDecimal

/** 코인 직접 등록. 주식(ManualHoldingCreateReq)과 달리 매수단가·수량을 소수 8자리까지 받는다 */
data class CryptoManualHoldingCreateReq(
    @field:Positive(message = "거래소를 선택해주세요.")
    val brokerId: Long,
    @field:NotBlank(message = "코인을 선택해주세요.")
    val stkCd: String,
    @field:NotBlank(message = "코인명을 확인해주세요.")
    val stkNm: String,
    @field:Positive(message = "매수단가를 입력해주세요.")
    @field:Digits(integer = 14, fraction = 8, message = "매수단가는 정수 14자리, 소수 8자리까지 입력해주세요.")
    val purPrice: BigDecimal,
    @field:Positive(message = "수량을 입력해주세요.")
    @field:Digits(integer = 14, fraction = 8, message = "수량은 정수 14자리, 소수 8자리까지 입력해주세요.")
    val quantity: BigDecimal,
    @field:Positive(message = "투자원금을 입력해주세요.")
    val purAmt: Long
)
