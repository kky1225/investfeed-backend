package com.example.investfeed.domain.auth.controller

import com.example.investfeed.common.exception.ApiResponse
import com.example.investfeed.domain.ResponseCode
import com.example.investfeed.domain.auth.dto.req.*
import com.example.investfeed.domain.auth.dto.res.*
import com.example.investfeed.domain.auth.exception.PreAuthTokenMissingException
import com.example.investfeed.domain.auth.service.AuthService
import com.example.investfeed.domain.auth.service.SecondaryPasswordAttemptService
import com.example.investfeed.domain.security.CustomUserDetails
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/auth")
class AuthController(
    @param:Value("\${jwt.access-token-expiration}")
    private val accessTokenExpiration: Long,
    @param:Value("\${jwt.refresh-token-expiration}")
    private val refreshTokenExpiration: Long,
    @param:Value("\${cookie.secure}")
    private val cookieSecure: Boolean,
    private val authService: AuthService
) {
    private val log = KotlinLogging.logger {}

    companion object {
        /** 사전 인증 쿠키 시간. AuthService 의 대기 표시(310초·610초)보다 조금 짧게 */
        private const val PRE_AUTH_VERIFY_COOKIE_SECONDS = 5 * 60L   // 등록된 TOTP 입력
        private const val PRE_AUTH_SETUP_COOKIE_SECONDS = 10 * 60L   // TOTP 첫 등록, 로그인 중 2차 비밀번호 설정
    }

    @PostMapping("/login")
    fun login(
        @RequestBody req: LoginReq,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<PreAuthRes>> {
        log.debug { "login: ${req.loginId}" }

        val result = authService.login(req)
        val cookieSeconds = if (result.preAuthRes.totpSetupRequired) PRE_AUTH_SETUP_COOKIE_SECONDS else PRE_AUTH_VERIFY_COOKIE_SECONDS
        response.addHeader(HttpHeaders.SET_COOKIE, createPreAuthTokenCookie(result.preAuthToken, cookieSeconds))

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_TOTP_REQUIRED.code,
                message = ResponseCode.AUTH_TOTP_REQUIRED.message,
                result = result.preAuthRes
            ), HttpStatus.OK
        )
    }

    @PostMapping("/totp/setup")
    fun totpSetup(
        @CookieValue(name = "preAuthToken", required = false) preAuthToken: String?
    ): ResponseEntity<ApiResponse<TotpSetupRes>> {
        if (preAuthToken == null) throw com.example.investfeed.domain.auth.exception.PreAuthTokenMissingException()

        val result = authService.totpSetup(preAuthToken)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_TOTP_SETUP.code,
                message = ResponseCode.AUTH_TOTP_SETUP.message,
                result = result
            ), HttpStatus.OK
        )
    }

    @PostMapping("/totp/verify")
    fun totpVerify(
        @CookieValue(name = "preAuthToken", required = false) preAuthToken: String?,
        @CookieValue(name = "refreshToken", required = false) browserRefreshToken: String?,
        @RequestBody req: TotpVerifyReq,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<TotpVerifyRes>> {
        if (preAuthToken == null) throw PreAuthTokenMissingException()

        return when (val result = authService.totpVerify(preAuthToken, req.code, browserRefreshToken)) {
            is AuthService.TotpVerifyResult.LoggedIn -> {
                setLoginCookies(response, result.login)
                ResponseEntity(
                    ApiResponse(
                        code = ResponseCode.AUTH_TOTP_VERIFY.code,
                        message = ResponseCode.AUTH_TOTP_VERIFY.message,
                        result = TotpVerifyRes(token = result.login.tokenRes)
                    ), HttpStatus.OK
                )
            }
            // 같은 사전 인증 쿠키로 2차 비밀번호를 만든다. 설정 시간(10분)에 맞춰 쿠키를 다시 준다
            AuthService.TotpVerifyResult.SecondaryPasswordSetupRequired -> {
                response.addHeader(HttpHeaders.SET_COOKIE, createPreAuthTokenCookie(preAuthToken, PRE_AUTH_SETUP_COOKIE_SECONDS))
                ResponseEntity(
                    ApiResponse(
                        code = ResponseCode.AUTH_SECONDARY_SETUP_REQUIRED.code,
                        message = ResponseCode.AUTH_SECONDARY_SETUP_REQUIRED.message,
                        result = TotpVerifyRes(secondaryPasswordSetupRequired = true)
                    ), HttpStatus.OK
                )
            }
        }
    }

    /** 2차 비밀번호가 없는 회원의 로그인 마지막 단계. TOTP 를 통과한 로그인(사전 인증 쿠키)에서만 처음 만들 수 있고, 만들면 로그인된다 */
    @PostMapping("/login/secondary-password")
    fun setupSecondaryPasswordOnLogin(
        @CookieValue(name = "preAuthToken", required = false) preAuthToken: String?,
        @CookieValue(name = "refreshToken", required = false) browserRefreshToken: String?,
        @Valid @RequestBody req: SecondaryPasswordSetupReq,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<TokenRes>> {
        if (preAuthToken == null) throw PreAuthTokenMissingException()

        val result = authService.setupSecondaryPasswordOnLogin(preAuthToken, req, browserRefreshToken)
        setLoginCookies(response, result)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_SECONDARY_SETUP.code,
                message = ResponseCode.AUTH_SECONDARY_SETUP.message,
                result = result.tokenRes
            ), HttpStatus.OK
        )
    }

    private fun setLoginCookies(response: HttpServletResponse, login: AuthService.LoginResult) {
        response.addHeader(HttpHeaders.SET_COOKIE, expirePreAuthTokenCookie())
        response.addHeader(HttpHeaders.SET_COOKIE, createAccessTokenCookie(login.accessToken))
        response.addHeader(HttpHeaders.SET_COOKIE, createRefreshTokenCookie(login.refreshToken))
    }

    @PostMapping("/reissue")
    fun reissue(
        @CookieValue(name = "refreshToken", required = false) refreshToken: String?,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<TokenRes>> {
        val result = try {
            authService.reissue(refreshToken)
        } catch (e: AuthenticationException) {
            // 연장이 거절되면 남은 로그인 쿠키를 지운다. 남겨 두면 화면을 다시 불러와도 같은 거절을 받아 로그인 화면으로 갈 수 없다.
            // 기록은 ExceptionAdviceController 가 한다. 예외 처리 중에도 여기서 붙인 헤더는 응답에 남는다 (DispatcherServlet.processHandlerException)
            response.addHeader(HttpHeaders.SET_COOKIE, expireAccessTokenCookie())
            response.addHeader(HttpHeaders.SET_COOKIE, expireRefreshTokenCookie())
            response.addHeader(HttpHeaders.SET_COOKIE, expireSecondaryAuthCookie())
            throw e
        }
        response.addHeader(HttpHeaders.SET_COOKIE, createAccessTokenCookie(result.accessToken))
        response.addHeader(HttpHeaders.SET_COOKIE, createRefreshTokenCookie(result.refreshToken))

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_REISSUE.code,
                message = ResponseCode.AUTH_REISSUE.message,
                result = result.tokenRes
            ), HttpStatus.OK
        )
    }

    @PatchMapping("/password")
    fun changePassword(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @CookieValue(name = "accessToken", required = false) accessToken: String?,
        @Valid @RequestBody req: ChangePasswordReq,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<Nothing?>> {
        authService.changePassword(userDetails.username, req, accessToken)
        response.addHeader(HttpHeaders.SET_COOKIE, expireAccessTokenCookie())
        response.addHeader(HttpHeaders.SET_COOKIE, expireRefreshTokenCookie())
        response.addHeader(HttpHeaders.SET_COOKIE, expireSecondaryAuthCookie())

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_CHANGE_PASSWORD.code,
                message = ResponseCode.AUTH_CHANGE_PASSWORD.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @PostMapping("/logout")
    fun logout(
        @AuthenticationPrincipal userDetails: CustomUserDetails?,
        @CookieValue(name = "accessToken", required = false) accessToken: String?,
        @CookieValue(name = "refreshToken", required = false) refreshToken: String?,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<Nothing?>> {
        log.debug { "logout: ${userDetails?.username}" }
        authService.logout(userDetails?.username, accessToken, refreshToken)

        response.addHeader(HttpHeaders.SET_COOKIE, expireAccessTokenCookie())
        response.addHeader(HttpHeaders.SET_COOKIE, expireRefreshTokenCookie())
        response.addHeader(HttpHeaders.SET_COOKIE, expireSecondaryAuthCookie())

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_LOGOUT.code,
                message = ResponseCode.AUTH_LOGOUT.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @GetMapping("/profile")
    fun getProfile(
        @AuthenticationPrincipal userDetails: CustomUserDetails
    ): ResponseEntity<ApiResponse<MemberRes>> {
        val profile = authService.getProfile(userDetails.username)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_PROFILE.code,
                message = ResponseCode.AUTH_PROFILE.message,
                result = profile
            ), HttpStatus.OK
        )
    }

    @PutMapping("/profile")
    fun updateProfile(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @Valid @RequestBody req: UpdateProfileReq
    ): ResponseEntity<ApiResponse<Nothing?>> {
        authService.updateProfile(userDetails.username, req)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_PROFILE_UPDATE.code,
                message = ResponseCode.AUTH_PROFILE_UPDATE.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @GetMapping("/api-keys")
    fun getApiKeys(
        @AuthenticationPrincipal userDetails: CustomUserDetails
    ): ResponseEntity<ApiResponse<List<ApiKeyRes>>> {
        val apiKeys = authService.getApiKeys(userDetails.username)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_API_KEY_LIST.code,
                message = ResponseCode.AUTH_API_KEY_LIST.message,
                result = apiKeys
            ), HttpStatus.OK
        )
    }

    @PostMapping("/api-keys")
    fun createApiKey(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @Valid @RequestBody req: ApiKeyReq
    ): ResponseEntity<ApiResponse<Nothing?>> {
        authService.createApiKey(userDetails.username, req)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_API_KEY_CREATE.code,
                message = ResponseCode.AUTH_API_KEY_CREATE.message,
                result = null
            ), HttpStatus.CREATED
        )
    }

    @DeleteMapping("/api-keys/{id}")
    fun deleteApiKey(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @PathVariable id: Long
    ): ResponseEntity<ApiResponse<Nothing?>> {
        authService.deleteApiKey(userDetails.username, id)

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_API_KEY_DELETE.code,
                message = ResponseCode.AUTH_API_KEY_DELETE.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @GetMapping("/secondary-password/lock-status")
    fun getSecondaryPasswordLockStatus(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @CookieValue(name = "secondaryAuthToken", required = false) secondaryAuthToken: String?,
    ): ResponseEntity<ApiResponse<SecondaryPasswordLockStatusRes>> {
        // 회원 정보는 요청마다 DB 에서 읽은 값이라 방금 틀린 횟수까지 들어 있다.
        val failedAttempts = userDetails.member.failedSecondaryAttempts

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_SECONDARY_LOCK_STATUS.code,
                message = ResponseCode.AUTH_SECONDARY_LOCK_STATUS.message,
                result = SecondaryPasswordLockStatusRes(
                    suspended = SecondaryPasswordAttemptService.isSuspended(failedAttempts),
                    remainingAttempts = (SecondaryPasswordAttemptService.MAX_ATTEMPTS - failedAttempts).coerceAtLeast(0),
                    authRemainingSeconds = authService.getSecondaryAuthRemainingSeconds(userDetails.username, secondaryAuthToken),
                    passwordSet = userDetails.member.secondaryPassword != null,
                )
            ), HttpStatus.OK
        )
    }

    /** 2차 인증을 지금 끝낸다 (상단 자물쇠의 "지금 잠그기"). 다시 보려면 2차 비밀번호를 입력해야 한다. */
    @DeleteMapping("/secondary-password/session")
    fun endSecondaryAuth(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<Nothing?>> {
        authService.invalidateSecondaryAuth(userDetails.username)
        response.addHeader(HttpHeaders.SET_COOKIE, expireSecondaryAuthCookie())

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_SECONDARY_END.code,
                message = ResponseCode.AUTH_SECONDARY_END.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @PatchMapping("/secondary-password/change")
    fun changeSecondaryPassword(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @Valid @RequestBody req: SecondaryPasswordChangeReq,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<Nothing?>> {
        authService.changeSecondaryPassword(userDetails.username, req)
        response.addHeader(HttpHeaders.SET_COOKIE, expireSecondaryAuthCookie())

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_SECONDARY_CHANGE.code,
                message = ResponseCode.AUTH_SECONDARY_CHANGE.message,
                result = null
            ), HttpStatus.OK
        )
    }

    @PostMapping("/secondary-password/verify")
    fun verifySecondaryPassword(
        @AuthenticationPrincipal userDetails: CustomUserDetails,
        @RequestBody req: SecondaryPasswordVerifyReq,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<Nothing?>> {
        val token = authService.verifySecondaryPassword(userDetails.username, req)
        response.addHeader(HttpHeaders.SET_COOKIE, createSecondaryAuthCookie(token))

        return ResponseEntity(
            ApiResponse(
                code = ResponseCode.AUTH_SECONDARY_VERIFY.code,
                message = ResponseCode.AUTH_SECONDARY_VERIFY.message,
                result = null
            ), HttpStatus.OK
        )
    }

    private fun createPreAuthTokenCookie(preAuthToken: String, maxAgeSeconds: Long): String =
        ResponseCookie.from("preAuthToken", preAuthToken)
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/api/auth")
            .maxAge(maxAgeSeconds)
            .build()
            .toString()

    private fun expirePreAuthTokenCookie(): String =
        ResponseCookie.from("preAuthToken", "")
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/api/auth")
            .maxAge(0)
            .build()
            .toString()

    private fun createAccessTokenCookie(accessToken: String): String =
        ResponseCookie.from("accessToken", accessToken)
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/")
            .maxAge(accessTokenExpiration * 60)
            .build()
            .toString()

    private fun expireAccessTokenCookie(): String =
        ResponseCookie.from("accessToken", "")
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/")
            .maxAge(0)
            .build()
            .toString()

    private fun createRefreshTokenCookie(refreshToken: String): String =
        ResponseCookie.from("refreshToken", refreshToken)
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/api/auth")
            .maxAge(refreshTokenExpiration * 24 * 60 * 60)
            .build()
            .toString()

    private fun expireRefreshTokenCookie(): String =
        ResponseCookie.from("refreshToken", "")
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/api/auth")
            .maxAge(0)
            .build()
            .toString()

    private fun createSecondaryAuthCookie(token: String): String =
        ResponseCookie.from("secondaryAuthToken", token)
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/")
            .maxAge(30 * 60)
            .build()
            .toString()

    private fun expireSecondaryAuthCookie(): String =
        ResponseCookie.from("secondaryAuthToken", "")
            .httpOnly(true)
            .secure(cookieSecure)
            .sameSite("Strict")
            .path("/")
            .maxAge(0)
            .build()
            .toString()
}
