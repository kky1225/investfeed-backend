package com.example.investfeed.domain.auth.dto.res

/**
 * TOTP 인증 결과.
 * 2차 비밀번호가 없는 회원은 secondaryPasswordSetupRequired 가 true 이고 token 은 null 이다.
 * 로그인 토큰은 POST /api/auth/login/secondary-password 로 2차 비밀번호를 만든 뒤에 받는다.
 */
data class TotpVerifyRes(
    val secondaryPasswordSetupRequired: Boolean = false,
    val token: TokenRes? = null,
)
