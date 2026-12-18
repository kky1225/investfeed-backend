package com.example.investfeed.kiwoom.auth.service

import com.example.investfeed.common.exception.ExternalApiFailureException
import com.example.investfeed.common.exception.InvestFeedException
import com.example.investfeed.common.util.apiFailure
import com.example.investfeed.common.util.ExternalApiArea
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.logHttpError
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.domain.auth.repository.MemberApiKeyRepository
import com.example.investfeed.domain.holding.repository.BrokerRepository
import com.example.investfeed.kiwoom.auth.dto.req.AccessTokenReq
import com.example.investfeed.kiwoom.auth.dto.res.AccessTokenRes
import com.example.investfeed.domain.auth.exception.ApiKeyNotFoundException
import com.example.investfeed.domain.auth.exception.InvalidApiKeyException
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException
import com.example.investfeed.global.constant.RedisKeyPrefix
import com.example.investfeed.kiwoom.exception.AccessTokenException
import com.example.investfeed.kiwoom.exception.AccessTokenNotFoundException
import com.example.investfeed.kiwoom.exception.KiwoomApiException
import com.example.investfeed.kiwoom.socket.dto.KiwoomSocketOwner
import mu.KotlinLogging
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Service
class AuthClient(
    @param:Value("\${kiwoom.default-url}")
    private val DEFAULT_URL: String,
    @param:Value("\${kiwoom.mock-url}")
    private val MOCK_URL: String,
    @param:Value("\${kiwoom.mock-appkey:}")
    private val MOCK_APPKEY: String,
    @param:Value("\${kiwoom.mock-secretkey:}")
    private val MOCK_SECRETKEY: String,
    @Qualifier("kiwoomWebClient")
    private val kiwoomWebClient: WebClient,
    private val redisTemplate: RedisTemplate<String, String>,
    private val memberApiKeyRepository: MemberApiKeyRepository,
    private val brokerRepository: BrokerRepository
) {
    private val log = KotlinLogging.logger {}

    private val REDIS_KEY_PREFIX = RedisKeyPrefix.KIWOOM_ACCESS_TOKEN.prefix
    private val LOCK_KEY_PREFIX = RedisKeyPrefix.KIWOOM_ACCESS_TOKEN_LOCK.prefix

    companion object {
        private const val BROKER_NAME = "키움증권"
        private val EXPIRES_DT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
        private val TOKEN_TTL_MARGIN: Duration = Duration.ofMinutes(10)   // 만료 직전 사용 방지용 여유분
        private val FALLBACK_TOKEN_TTL: Duration = Duration.ofMinutes(30) // expires_dt 파싱 실패 시 기존 동작
    }

    fun accessToken() {
        val loginId = getLoginIdFromSecurityContext()
        ensureAccessToken(loginId)
    }

    fun getCurrentAccessToken(): String {
        val loginId = getLoginIdFromSecurityContext()
        return getAccessToken(loginId)
    }

    fun ensureAccessToken(loginId: String) {
        val (appKey, _) = resolveApiKeys(loginId)
        val redisKey = getRedisKey(appKey)

        try {
            val accessToken = redisTemplate.opsForValue().get(redisKey)

            if (accessToken.isNullOrEmpty()) {
                refreshToken(loginId)
            }
        } catch (e: InvestFeedException) {
            // refreshToken·logHttpError 가 이미 기록한 실패 (잠금 대기 후 재귀 호출에서 올라온 것 포함) → 그대로 전달
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=accessToken, loginId=$loginId" }
            throw ExternalApiFailureException(e)
        }
    }

    fun getAccessToken(loginId: String): String {
        val (appKey, _) = resolveApiKeys(loginId)
        val redisKey = getRedisKey(appKey)
        return redisTemplate.opsForValue().get(redisKey)
            ?: throw AccessTokenNotFoundException()
    }

    fun getCurrentSocketOwner(): KiwoomSocketOwner = getSocketOwner(getLoginIdFromSecurityContext())

    fun getSocketOwner(loginId: String): KiwoomSocketOwner {
        val (appKey, _) = resolveApiKeys(loginId)
        return KiwoomSocketOwner(
            keyId = shortHash(appKey),
            loginId = loginId,
            accessToken = redisTemplate.opsForValue().get(getRedisKey(appKey))
                ?: throw AccessTokenNotFoundException(),
        )
    }

    fun keyId(appKey: String): String = shortHash(appKey)

    fun evictAccessToken(appKey: String) {
        redisTemplate.delete(getRedisKey(appKey))
    }

    private fun refreshToken(loginId: String) {
        val (appKey, secretKey) = resolveApiKeys(loginId)
        val lockKey = getLockKey(appKey)
        val redisKey = getRedisKey(appKey)

        val isLocked = redisTemplate.opsForValue().setIfAbsent(
            lockKey,
            "1",
            Duration.ofSeconds(5)
        )

        if (isLocked == false) {
            Thread.sleep(500)
            ensureAccessToken(loginId)
            return
        }

        try {
            val accessTokenRes = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/oauth2/token")
                .bodyValue(
                    AccessTokenReq(
                        appkey = appKey,
                        secretkey = secretKey
                    )
                )
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono<AccessTokenRes>()
                .block()

            if (accessTokenRes?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=refreshToken, return_code=${accessTokenRes?.return_code}, return_msg=${accessTokenRes?.return_msg}, loginId=$loginId" }
                throw AccessTokenException()
            }

            accessTokenRes.token?.let {
                val ttl = resolveTokenTtl(accessTokenRes.expires_dt)
                redisTemplate.opsForValue().set(redisKey, it, ttl)
                log.info { "키움 토큰 재발급: loginId=$loginId, redisKey=$redisKey, TTL ${ttl.toMinutes()}분 (expires_dt=${accessTokenRes.expires_dt})" }
            }
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: AccessTokenException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=refreshToken, loginId=$loginId" }
            throw ExternalApiFailureException(e)
        }
    }

    private fun resolveTokenTtl(expiresDt: String?): Duration {
        val expiresAt = expiresDt?.takeIf { it.isNotBlank() }?.let {
            runCatching { LocalDateTime.parse(it, EXPIRES_DT_FORMAT) }.getOrNull()
        }

        if (expiresAt == null) {
            log.warn { "키움 토큰 만료일시 파싱 실패 — TTL ${FALLBACK_TOKEN_TTL.toMinutes()}분으로 폴백: expires_dt=$expiresDt" }
            return FALLBACK_TOKEN_TTL
        }

        val ttl = Duration.between(LocalDateTime.now(), expiresAt).minus(TOKEN_TTL_MARGIN)
        if (ttl <= Duration.ZERO) {
            log.warn { "키움 토큰 잔여 수명이 여유분(${TOKEN_TTL_MARGIN.toMinutes()}분) 이하 — TTL ${FALLBACK_TOKEN_TTL.toMinutes()}분으로 폴백: expires_dt=$expiresDt" }
            return FALLBACK_TOKEN_TTL
        }

        return ttl
    }

    // ── 모의투자 전용 토큰 ────────────────────────────────────────────────────
    // 실거래와 동일 appkey/secret 으로 **모의 도메인(kiwoom.mock-url)** 에서 토큰 발급.
    // MOCK_APPKEY 는 application-local.yml 공통값이라 사용자별 분리 의미 없음 → 단일 키로 통일.
    // MockAccountClient / KiwoomOrderClient 가 @KiwoomMockToken 으로 사용.

    fun accessTokenMock() {
        val loginId = getLoginIdFromSecurityContext()
        ensureAccessTokenMock(loginId)
    }

    fun getCurrentAccessTokenMock(): String {
        return redisTemplate.opsForValue().get(getMockRedisKey())
            ?: throw AccessTokenNotFoundException()
    }

    fun ensureAccessTokenMock(loginId: String) {
        try {
            val accessToken = redisTemplate.opsForValue().get(getMockRedisKey())
            if (accessToken.isNullOrEmpty()) {
                refreshTokenMock(loginId)
            }
        } catch (e: InvestFeedException) {
            // refreshTokenMock·logHttpError 가 이미 기록한 실패 (잠금 대기 후 재귀 호출에서 올라온 것 포함) → 그대로 전달
            throw e
        } catch (e: Exception) {
            // 모의 키 미설정(RuntimeException)·Redis 오류 등 아직 기록되지 않은 실패는 여기서 error 1건
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=accessTokenMock, loginId=$loginId" }
            throw ExternalApiFailureException(e)
        }
    }

    private fun refreshTokenMock(loginId: String) {
        val lockKey = getMockLockKey()
        val redisKey = getMockRedisKey()

        val isLocked = redisTemplate.opsForValue().setIfAbsent(lockKey, "1", Duration.ofSeconds(5))
        if (isLocked == false) {
            Thread.sleep(500)
            ensureAccessTokenMock(loginId)
            return
        }

        // 모의투자 전용 키(실전 키와 별개). 미설정 시 명확한 에러로 조기 실패.
        if (MOCK_APPKEY.isBlank() || MOCK_SECRETKEY.isBlank()) {
            throw RuntimeException(
                "모의투자 appkey/secret 미설정 — application-local.yml 의 kiwoom.mock-appkey/mock-secretkey 를 채우세요."
            )
        }
        val appKey = MOCK_APPKEY
        val secretKey = MOCK_SECRETKEY

        try {
            val accessTokenRes = kiwoomWebClient.post()
                .uri("$MOCK_URL/oauth2/token")
                .bodyValue(AccessTokenReq(appkey = appKey, secretkey = secretKey))
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono<AccessTokenRes>()
                .block()

            if (accessTokenRes?.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=refreshTokenMock, return_code=${accessTokenRes?.return_code}, return_msg=${accessTokenRes?.return_msg}, loginId=$loginId" }
                throw AccessTokenException()
            }

            accessTokenRes.token?.let {
                val ttl = resolveTokenTtl(accessTokenRes.expires_dt)
                redisTemplate.opsForValue().set(redisKey, it, ttl)
                log.info { "키움 모의 토큰 재발급: loginId=$loginId, TTL ${ttl.toMinutes()}분 (expires_dt=${accessTokenRes.expires_dt})" }
            }
        } catch (e: KiwoomApiException) {
            throw e
        } catch (e: AccessTokenException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=refreshTokenMock, loginId=$loginId" }
            throw ExternalApiFailureException(e)
        }
    }

    // 모의 토큰은 MOCK_APPKEY 공통값이라 사용자별 분리 없음 → 단일 redis 키.
    private fun getMockRedisKey(): String = "${REDIS_KEY_PREFIX}mock"

    private fun getMockLockKey(): String = "${LOCK_KEY_PREFIX}mock"

    fun validateApiKey(appKey: String, secretKey: String) {
        try {
            val res = kiwoomWebClient.post()
                .uri("$DEFAULT_URL/oauth2/token")
                .bodyValue(AccessTokenReq(appkey = appKey, secretkey = secretKey))
                .retrieve()
                .onStatus({ !it.is2xxSuccessful }, { res -> res.logHttpError(ApiProvider.KIWOOM); throw KiwoomApiException() })
                .bodyToMono<AccessTokenRes>()
                .block()

            if (res?.return_code != 0) {
                // 회원이 잘못 입력한 키라 warn
                log.warn { "키움 키 검증 실패: api=validateApiKey, return_code=${res?.return_code}, return_msg=${res?.return_msg}" }
                throw InvalidApiKeyException()
            }
        } catch (e: InvestFeedException) {
            throw e
        } catch (e: Exception) {
            log.apiFailure(e, ApiProvider.KIWOOM, ExternalApiArea.TOKEN) { "api=validateApiKey" }
            throw ExternalApiFailureException(e)
        }
    }

    private fun resolveApiKeys(loginId: String): Pair<String, String> {
        val broker = brokerRepository.findByName(BROKER_NAME)
            ?: throw ApiKeyNotFoundException()

        val memberApiKey = memberApiKeyRepository.findByMemberLoginIdAndBrokerId(loginId, broker.id)
            ?: throw ApiKeyNotFoundException()

        return Pair(memberApiKey.appKey, memberApiKey.secretKey)
    }

    // 같은 키움 키를 여러 계정이 공유하는 경우(예: super 운영 + 본인 사용자 계정) 토큰 공유로 충돌 회피.
    // appkey 를 그대로 redis 키에 노출하지 않고 SHA-256 앞 16자(hex) 해시 사용.
    private fun getRedisKey(appKey: String): String {
        return "$REDIS_KEY_PREFIX${shortHash(appKey)}"
    }

    private fun getLockKey(appKey: String): String {
        return "$LOCK_KEY_PREFIX${shortHash(appKey)}"
    }

    private fun shortHash(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun getLoginIdFromSecurityContext(): String {
        val authentication = SecurityContextHolder.getContext().authentication
        if (authentication != null && authentication.isAuthenticated && authentication.name != "anonymousUser") {
            return authentication.name
        }
        throw AuthenticationCredentialsNotFoundException("인증이 필요합니다.")
    }
}
