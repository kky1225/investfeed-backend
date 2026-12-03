package com.example.investfeed.domain.dividend.scheduler

import com.example.investfeed.domain.dividend.service.StockDividendService
import com.example.investfeed.domain.monitoring.enum.SchedulerCron
import com.example.investfeed.domain.monitoring.enum.SchedulerName
import com.example.investfeed.domain.monitoring.service.SchedulerLogService
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

@Component
class StockDividendScheduler(
    private val stockDividendService: StockDividendService,
    private val schedulerLogService: SchedulerLogService,
    @param:Value("\${scheduler.login-id:admin}")
    private val schedulerLoginId: String,
) {

    @Scheduled(cron = SchedulerCron.STOCK_DIVIDEND, scheduler = "slowScheduler")
    fun collectDaily() {
        schedulerLogService.execute(SchedulerName.StockDividendScheduler) {
            // 종목 마스터에 ISIN 이 없으면 토스 국내 종목 목록을 스케줄러 계정의 토스 키로 받아 채운다 (관리자 수동 실행도 이 함수를 부른다)
            SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken(schedulerLoginId, null, emptyList())
            try {
                report(stockDividendService.collectDailyDividends())
            } finally {
                SecurityContextHolder.clearContext()
            }
        }
    }
}
