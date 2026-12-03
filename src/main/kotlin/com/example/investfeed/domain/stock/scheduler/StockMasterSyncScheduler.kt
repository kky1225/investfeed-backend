package com.example.investfeed.domain.stock.scheduler

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.monitoring.enum.SchedulerCron
import com.example.investfeed.domain.monitoring.enum.SchedulerName
import com.example.investfeed.domain.monitoring.service.SchedulerLogService
import com.example.investfeed.domain.monitoring.service.SchedulerRun
import com.example.investfeed.domain.stock.repository.StockMasterRepository
import com.example.investfeed.domain.stock.service.StockMasterSyncService
import com.example.investfeed.domain.us.stock.repository.UsStockMasterRepository
import com.example.investfeed.domain.us.stock.service.UsBrokerSymbolService
import com.example.investfeed.domain.us.stock.service.UsStockInfoService
import com.example.investfeed.kiwoom.auth.service.AuthClient
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

@Component
class StockMasterSyncScheduler(
    private val stockMasterSyncService: StockMasterSyncService,
    private val usStockInfoService: UsStockInfoService,
    private val stockMasterRepository: StockMasterRepository,
    private val usStockMasterRepository: UsStockMasterRepository,
    private val usBrokerSymbolService: UsBrokerSymbolService,
    private val authClient: AuthClient,
    private val schedulerLogService: SchedulerLogService,
    @param:Value("\${scheduler.login-id:admin}")
    private val schedulerLoginId: String,
) {
    private val log = KotlinLogging.logger {}

    @Scheduled(cron = SchedulerCron.STOCK_MASTER_SYNC, scheduler = "slowScheduler")
    fun syncStockMaster() {
        schedulerLogService.execute(SchedulerName.StockMasterSyncScheduler) {
            sync(this, syncKr = true, syncUs = true, refreshIsin = true)
        }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun initialLoad() {
        val syncKr = stockMasterRepository.count() == 0L
        // 토스 종목코드를 한 번도 받지 못했으면 미국도 다시 적재한다
        val syncUs = usStockMasterRepository.count() == 0L || usBrokerSymbolService.tossSymbolsMissing()
        // 국내 ISIN 을 한 번도 받지 못했으면 ISIN 만 채운다 (국내 마스터는 다시 받지 않음)
        val refreshIsin = syncKr || !stockMasterRepository.existsByIsinIsNotNull()

        if (!syncKr && !syncUs && !refreshIsin) {
            return
        }

        schedulerLogService.execute(SchedulerName.StockMasterSyncScheduler) {
            report("초기 적재")
            sync(this, syncKr = syncKr, syncUs = syncUs, refreshIsin = refreshIsin)
        }
    }

    private fun sync(run: SchedulerRun, syncKr: Boolean, syncUs: Boolean, refreshIsin: Boolean) {
        setSchedulerSecurityContext()
        try {
            authClient.accessToken()
        } catch (e: Exception) {
            log.failure(e) { "스케줄러 토큰 발급 실패" }
            run.report("토큰 발급 실패로 중단")
            SecurityContextHolder.clearContext()
            return
        }

        if (syncKr) {
            try {
                run.report("국내 ${stockMasterSyncService.syncAll()}건")
            } catch (e: Exception) {
                log.failure(e) { "국내 종목 마스터 적재 실패" }
                run.report("국내 실패")
            }
        }

        // 국내 마스터와 따로 처리한다. 토스 국내 목록을 받지 못하면 저장된 ISIN 을 그대로 둔다
        if (refreshIsin) {
            try {
                run.report("ISIN ${stockMasterSyncService.refreshIsins()}건")
            } catch (e: Exception) {
                log.failure(e) { "국내 종목 ISIN 갱신 실패, 이전 값 유지" }
                run.report("ISIN 실패(이전 값 유지)")
            }
        }

        if (syncUs) {
            try {
                run.report("미국 ${usStockInfoService.syncAll().summary}")
            } catch (e: Exception) {
                log.failure(e) { "미국 종목 마스터 적재 실패" }
                run.report("미국 실패")
            }
        }

        SecurityContextHolder.clearContext()
    }

    private fun setSchedulerSecurityContext() {
        val auth = UsernamePasswordAuthenticationToken(schedulerLoginId, null, emptyList())
        SecurityContextHolder.getContext().authentication = auth
    }
}
