package com.example.investfeed.domain.marketindex.scheduler

import com.example.investfeed.domain.marketindex.crawler.NaverMarketIndexCrawler
import com.example.investfeed.domain.marketindex.service.CommodityQuoteService
import com.example.investfeed.domain.marketindex.service.MarketIndexService
import com.example.investfeed.domain.monitoring.enum.SchedulerCron
import com.example.investfeed.domain.monitoring.enum.SchedulerName
import com.example.investfeed.domain.monitoring.service.SchedulerLogService
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class MarketIndexScheduler(
    private val crawler: NaverMarketIndexCrawler,
    private val commodityQuoteService: CommodityQuoteService,
    private val marketIndexService: MarketIndexService,
    private val schedulerLogService: SchedulerLogService,
) {

    @Scheduled(cron = SchedulerCron.MARKET_INDEX, scheduler = "fastScheduler")
    fun crawlAndSave() {
        schedulerLogService.execute(SchedulerName.MarketIndexScheduler) {
            // 네이버: 지수·환율·금리
            marketIndexService.saveAll(crawler.crawl())
            // 바이낸스: 원자재(국제 금·WTI·은·구리). 느리거나 실패해도 위 저장이 밀리지 않게 따로 저장한다
            marketIndexService.saveAll(commodityQuoteService.currentQuotes())
        }
    }
}
