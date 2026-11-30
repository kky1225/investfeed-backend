package com.example.investfeed.domain.holding.scheduler

import com.example.investfeed.domain.auth.repository.MemberApiKeyRepository
import com.example.investfeed.domain.holding.entity.Broker
import com.example.investfeed.domain.holding.repository.BrokerRepository
import com.example.investfeed.domain.holding.service.MemberHoldingSyncService
import com.example.investfeed.domain.monitoring.enum.SchedulerCron
import com.example.investfeed.domain.monitoring.enum.SchedulerName
import com.example.investfeed.domain.monitoring.service.SchedulerLogService
import com.example.investfeed.global.holiday.HolidayService
import com.example.investfeed.domain.notification.entity.Direction
import com.example.investfeed.domain.notification.service.NotificationService
import com.example.investfeed.domain.notification.service.NotificationSettingService
import com.example.investfeed.domain.us.stock.service.UsBrokerSymbolService
import com.example.investfeed.kiwoom.holding.client.HoldingClient
import com.example.investfeed.kiwoom.holding.dto.req.KiwoomHoldingReq
import com.example.investfeed.domain.auth.entity.MemberApiKey
import com.example.investfeed.domain.auth.exception.InvalidApiKeyException
import com.example.investfeed.toss.account.client.TossAccountClient
import com.example.investfeed.toss.holding.TossSymbolMapper
import com.example.investfeed.toss.holding.client.TossHoldingClient
import com.example.investfeed.upbit.holding.client.CryptoHoldingClient
import com.example.investfeed.upbit.market.client.MarketClient
import com.example.investfeed.common.util.failure
import mu.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import kotlinx.coroutines.runBlocking

@Component
class HoldingSyncScheduler(
    private val memberApiKeyRepository: MemberApiKeyRepository,
    private val brokerRepository: BrokerRepository,
    private val memberHoldingSyncService: MemberHoldingSyncService,
    private val holdingClient: HoldingClient,
    private val tossAccountClient: TossAccountClient,
    private val tossHoldingClient: TossHoldingClient,
    private val cryptoHoldingClient: CryptoHoldingClient,
    private val marketClient: MarketClient,
    private val schedulerLogService: SchedulerLogService,
    private val holidayService: HolidayService,
    private val notificationService: NotificationService,
    private val notificationSettingService: NotificationSettingService,
    private val usBrokerSymbolService: UsBrokerSymbolService,
) {
    private val log = KotlinLogging.logger {}

    companion object {
        private const val OTHER_FAILURE_THRESHOLD = 0.10  // 기타실패율 10% 초과 시 시스템 이슈 의심
    }

    @Scheduled(cron = SchedulerCron.HOLDING_SYNC, scheduler = "slowScheduler")
    fun scheduledSyncAllHoldings() {
        schedulerLogService.markFired(SchedulerName.HoldingSyncScheduler)
        if (holidayService.isHoliday()) {
            schedulerLogService.skip(SchedulerName.HoldingSyncScheduler, "휴일")
            return
        }
        syncAllHoldings()
    }

    fun syncAllHoldings() {
        schedulerLogService.execute(SchedulerName.HoldingSyncScheduler) {
            report(syncKiwoomHoldings())
            report(syncTossHoldings())
            report(syncUpbitHoldings())
        }
    }

    /** 증권사별 동기화. 결과 요약을 돌려준다 (성공 로그는 SchedulerLogService.execute 가 남김) */
    private fun syncKiwoomHoldings(): String {
        val kiwoomBroker = brokerRepository.findByName("키움증권") ?: return "키움 증권사 정보 없음"
        val kiwoomApiKeys = memberApiKeyRepository.findAllByBrokerId(kiwoomBroker.id)
            .filter { it.member.role.code != "ADMIN" }

        var successCount = 0
        var authFailCount = 0
        var otherFailCount = 0

        kiwoomApiKeys.forEach { apiKey ->
            try {
                withMemberContext(apiKey.member.loginId) {
                    val res = runBlocking { holdingClient.holdingList(
                        req = KiwoomHoldingReq(qry_tp = "2", dmst_stex_tp = "NXT")
                    ) }

                    val holdings = res.acnt_evlt_remn_indv_tot?.map { stock ->
                        val stkCd = (stock.stk_cd?.removePrefix("A") ?: "") + "_AL"
                        val stkNm = stock.stk_nm ?: ""
                        stkCd to stkNm
                    } ?: emptyList()

                    memberHoldingSyncService.sync(
                        memberId = apiKey.member.id,
                        holdings = holdings,
                        broker = kiwoomBroker
                    )

                    successCount++
                    log.debug { "키움 보유종목 동기화: ${apiKey.member.loginId} (${holdings.size}건)" }
                }
            } catch (e: Exception) {
                if (isAuthFailure(e)) {
                    authFailCount++
                    log.warn { "키움 보유종목 동기화 인증 실패: loginId=${apiKey.member.loginId}, apiKeyId=${apiKey.id}, ${e.javaClass.simpleName}: ${e.message}" }
                    sendAuthFailedNotification(apiKey, kiwoomBroker)
                } else {
                    otherFailCount++
                    log.failure(e) { "키움 보유종목 동기화 실패(기타): loginId=${apiKey.member.loginId}, apiKeyId=${apiKey.id}" }
                }
            }
        }

        val total = kiwoomApiKeys.size

        // 회원별 실패는 위에서 건별로 기록했으므로 집계는 warn
        if (total > 0 && otherFailCount.toDouble() / total >= OTHER_FAILURE_THRESHOLD) {
            log.warn { "키움 보유종목 동기화 기타실패율 임계치 초과 ($otherFailCount/$total) — 키움 API 장애 의심" }
        }
        if (total > 0 && authFailCount == total) {
            log.warn { "키움 보유종목 동기화 전원 인증 실패 ($total 명) — 키움 API 응답 확인 권장" }
        }
        return "키움 성공 $successCount/인증실패 $authFailCount/기타실패 $otherFailCount (총 $total)"
    }

    private fun syncTossHoldings(): String {
        val tossBroker = brokerRepository.findByName("토스증권") ?: return "토스 증권사 정보 없음"
        val tossApiKeys = memberApiKeyRepository.findAllByBrokerId(tossBroker.id)
            .filter { it.member.role.code != "ADMIN" }

        var successCount = 0
        var failCount = 0

        tossApiKeys.forEach { apiKey ->
            try {
                withMemberContext(apiKey.member.loginId) {
                    val accounts = runBlocking { tossAccountClient.getAccounts() }
                    val accountSeq = (accounts.firstOrNull { it.accountType == "BROKERAGE" } ?: accounts.firstOrNull())?.accountSeq
                    val items = accountSeq?.let { runBlocking { tossHoldingClient.getHoldings(it) }?.items } ?: emptyList()

                    // 미국 종목은 토스 코드(BRK.B)를 서비스 종목 키(BRKb)로 바꿔 저장한다 (TossHoldingService 와 같은 규칙)
                    val usTickers = usBrokerSymbolService.tickers(
                        UsBrokerSymbolService.TOSS,
                        items.filter { TossSymbolMapper.isUs(it.marketCountry) }.mapNotNull { it.symbol },
                    )
                    val holdings = items.mapNotNull { item ->
                        val isUs = TossSymbolMapper.isUs(item.marketCountry)
                        val symbol = item.symbol?.let { if (isUs) usTickers[it] ?: it else it } ?: return@mapNotNull null
                        TossSymbolMapper.toStkCd(symbol, item.marketCountry) to (item.name ?: symbol)
                    }

                    memberHoldingSyncService.sync(
                        memberId = apiKey.member.id,
                        holdings = holdings,
                        broker = tossBroker
                    )

                    successCount++
                    log.debug { "토스 보유종목 동기화: ${apiKey.member.loginId} (${holdings.size}건)" }
                }
            } catch (e: Exception) {
                failCount++
                log.failure(e) { "토스 보유종목 동기화 실패: loginId=${apiKey.member.loginId}, apiKeyId=${apiKey.id}" }
            }
        }

        return "토스 성공 $successCount/실패 $failCount (총 ${tossApiKeys.size})"
    }

    private fun syncUpbitHoldings(): String {
        val upbitBroker = brokerRepository.findByName("업비트") ?: return "업비트 증권사 정보 없음"
        val upbitApiKeys = memberApiKeyRepository.findAllByBrokerId(upbitBroker.id)
            .filter { it.member.role.code != "ADMIN" }
        if (upbitApiKeys.isEmpty()) return "업비트 대상 없음"

        val marketNames = try {
            marketClient.getKrwMarkets().associate { it.market.removePrefix("KRW-") to it.korean_name }
        } catch (e: Exception) {
            log.failure(e) { "업비트 마켓 목록 조회 실패, 코인 보유 동기화 건너뜀" }
            return "업비트 마켓 목록 조회 실패로 건너뜀"
        }

        var successCount = 0
        var authFailCount = 0
        var otherFailCount = 0

        upbitApiKeys.forEach { apiKey ->
            try {
                val accounts = cryptoHoldingClient.getAccounts(apiKey.appKey, apiKey.secretKey)
                val holdings = accounts
                    .filter { it.currency != "KRW" && it.unit_currency == "KRW" }
                    .mapNotNull { account ->
                        val currency = account.currency ?: return@mapNotNull null
                        val name = marketNames[currency] ?: return@mapNotNull null
                        "KRW-$currency" to name
                    }

                memberHoldingSyncService.sync(
                    memberId = apiKey.member.id,
                    holdings = holdings,
                    broker = upbitBroker
                )

                successCount++
                log.debug { "업비트 보유코인 동기화: ${apiKey.member.loginId} (${holdings.size}건)" }
            } catch (e: InvalidApiKeyException) {
                authFailCount++
                log.warn { "업비트 보유코인 동기화 인증 실패: loginId=${apiKey.member.loginId}, apiKeyId=${apiKey.id}" }
                sendAuthFailedNotification(apiKey, upbitBroker)
            } catch (e: Exception) {
                otherFailCount++
                log.failure(e) { "업비트 보유코인 동기화 실패(기타): loginId=${apiKey.member.loginId}, apiKeyId=${apiKey.id}" }
            }
        }

        return "업비트 성공 $successCount/인증실패 $authFailCount/기타실패 $otherFailCount (총 ${upbitApiKeys.size})"
    }

    private fun isAuthFailure(e: Throwable): Boolean {
        val msg = e.message.orEmpty()
        return "API Key를 찾을 수 없습니다" in msg || "access token 오류" in msg
    }

    private fun sendAuthFailedNotification(apiKey: MemberApiKey, broker: Broker) {
        try {
            val setting = notificationSettingService.getSettingByMemberId(apiKey.member.id)
            if (!setting.apiKeyEnabled) return

            notificationService.createApiKeyExpiryAlert(
                memberId = apiKey.member.id,
                apiKeyId = apiKey.id,
                brokerName = broker.name,
                direction = Direction.API_KEY_AUTH_FAILED,
                daysLeft = 0
            )
        } catch (e: Exception) {
            log.failure(e) { "API Key 인증 실패 알림 발송 실패: loginId=${apiKey.member.loginId}, apiKeyId=${apiKey.id}" }
        }
    }

    private inline fun withMemberContext(loginId: String, block: () -> Unit) {
        setSecurityContext(loginId)
        try {
            block()
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    private fun setSecurityContext(loginId: String) {
        val auth = UsernamePasswordAuthenticationToken(loginId, null, emptyList())
        SecurityContextHolder.getContext().authentication = auth
    }
}
