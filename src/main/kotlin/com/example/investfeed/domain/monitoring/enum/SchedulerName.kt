package com.example.investfeed.domain.monitoring.enum

import com.example.investfeed.domain.monitoring.service.SchedulerType
import com.example.investfeed.global.holiday.KrSessionAnchor

/**
 * crons: 실행 누락 판정 기준 시각 (평소 시각).
 * krSessionAnchor: 국내 개장·마감이 밀리는 날(수능일 등) 그만큼 늦게 도는 작업 — 누락 판정도 같은 만큼 늦춘다
 */
enum class SchedulerName(
    val type: SchedulerType,
    val defaultTimeoutSec: Int,
    val label: String,
    val blockedOnHoliday: Boolean = false,
    val holidayOffsetDays: Long = 0,
    val crons: List<String> = emptyList(),
    val krSessionAnchor: KrSessionAnchor? = null,
) {
    // FAST
    PriceAlertScheduler(SchedulerType.FAST, 60, "매분", crons = listOf(SchedulerCron.PRICE_ALERT)),
    MarketIndexScheduler(SchedulerType.FAST, 60, "매분", crons = listOf(SchedulerCron.MARKET_INDEX)),
    // 국내 장중 반복 작업 4개는 cron 없이 KrSessionTaskScheduler 가 그날 장 시각으로 예약 (1일보다 짧은 주기라 실행 누락 판정 대상도 아님)
    MarketMacroScheduler(SchedulerType.FAST, 60, "매분(개장~마감+30분, 평소 09:00~16:00)", blockedOnHoliday = true),
    AssistantIndexAlertKrScheduler(SchedulerType.FAST, 60, "매분(정규장, 평소 09:00~15:30)", blockedOnHoliday = true),
    InvestorCloseMarketScheduler(SchedulerType.FAST, 60, "매분(20:01~21:00)", crons = listOf(SchedulerCron.INVESTOR_CLOSE_MARKET)),
    AssistantIndexAlertUsScheduler(SchedulerType.FAST, 60, "매분(22:30~05:00, 미국 세션)", crons = listOf(SchedulerCron.ASSISTANT_INDEX_ALERT_US)),
    TelegramUpdatePoller(SchedulerType.FAST, 60, "5초 (텔레그램 수신)", crons = listOf(SchedulerCron.TELEGRAM_POLL)),   // FAST 라 성공은 status 만 갱신
    CircuitBreakerSubscribeScheduler(SchedulerType.FAST, 60, "매분(정규장, 0J 상시 구독)", blockedOnHoliday = true),
    CircuitBreakerCheckScheduler(SchedulerType.FAST, 60, "매초(정규장, 서킷브레이커 1분 유지 판정)", blockedOnHoliday = true),
    KiwoomSocketCleanupScheduler(SchedulerType.FAST, 60, "매분(유휴 키움 소켓 정리)", crons = listOf(SchedulerCron.KIWOOM_SOCKET_CLEANUP)),
    TossSocketCleanupScheduler(SchedulerType.FAST, 60, "매분(유휴 토스 소켓 정리·등락률 기준 전환)", crons = listOf(SchedulerCron.TOSS_SOCKET_CLEANUP)),
    StreamHeartbeatScheduler(SchedulerType.FAST, 60, "30초 (실시간 소켓 하트비트)", crons = listOf(SchedulerCron.STREAM_HEARTBEAT)),
    // SLOW (주기)
    RecommendTodayDirectionScheduler(
        SchedulerType.SLOW, 120, "매 5분(09:00~21:55)", blockedOnHoliday = true,
        crons = listOf(SchedulerCron.RECOMMEND_TODAY_DIRECTION),
    ),
    // 매분 깨어 판정, 미국 마감(서머타임·조기폐장 반영)+10분에 1회만 실행 → 완주 체크(1일 주기) 대상 아님
    BriefingUsCloseScheduler(SchedulerType.SLOW, 300, "매분(화~토 02:00~07:59, 미국 마감+10분 1회)", crons = listOf(SchedulerCron.BRIEFING_US_CLOSE)),
    CalendarSyncScheduler(SchedulerType.SLOW, 300, "매 30분 (+비서 지표 발표 알림)", crons = listOf(SchedulerCron.CALENDAR_SYNC)),
    GoalAlertScheduler(SchedulerType.SLOW, 60, "매시 정각", crons = listOf(SchedulerCron.GOAL_ALERT)),
    RebalancingAlertScheduler(SchedulerType.SLOW, 60, "매시 정각", crons = listOf(SchedulerCron.REBALANCING_ALERT)),

    // SLOW
    RecommendScheduler(SchedulerType.SLOW, 300, "매일 22:00", blockedOnHoliday = true, crons = listOf(SchedulerCron.RECOMMEND)),
    HoldingGradeScheduler(SchedulerType.SLOW, 600, "거래일 22:10", blockedOnHoliday = true, crons = listOf(SchedulerCron.HOLDING_GRADE)),
    BacktestBackfillScheduler(SchedulerType.SLOW, 600, "매일 22:30", blockedOnHoliday = true, crons = listOf(SchedulerCron.BACKTEST_BACKFILL)),
    HoldingSyncScheduler(SchedulerType.SLOW, 600, "매일 00:00", blockedOnHoliday = true, crons = listOf(SchedulerCron.HOLDING_SYNC)),
    HolidayRefreshScheduler(SchedulerType.SLOW, 300, "매일 00:05", crons = listOf(SchedulerCron.HOLIDAY_REFRESH)),
    IndexDailyCloseScheduler(
        SchedulerType.SLOW, 120, "매일 00:10", blockedOnHoliday = true, holidayOffsetDays = -1,
        crons = listOf(SchedulerCron.INDEX_DAILY_CLOSE),
    ),
    ApiCallStatRollupScheduler(SchedulerType.SLOW, 60, "매일 00:00", crons = listOf(SchedulerCron.API_CALL_STAT_ROLLUP)),
    SchedulerLogCleanupScheduler(SchedulerType.SLOW, 60, "매일 04:00", crons = listOf(SchedulerCron.SCHEDULER_LOG_CLEANUP)),
    StockMasterSyncScheduler(SchedulerType.SLOW, 600, "매일 05:00", crons = listOf(SchedulerCron.STOCK_MASTER_SYNC)),
    WatchlistSyncScheduler(SchedulerType.SLOW, 600, "매일 05:15", crons = listOf(SchedulerCron.WATCHLIST_SYNC)),
    IndexInvestorDailyScheduler(SchedulerType.SLOW, 120, "매일 07:00", blockedOnHoliday = true, crons = listOf(SchedulerCron.INDEX_INVESTOR_DAILY)),
    BriefingKrPreScheduler(SchedulerType.SLOW, 300, "거래일 07:00", blockedOnHoliday = true, crons = listOf(SchedulerCron.BRIEFING_KR_PRE)),
    PaperTradeExecScheduler(
        SchedulerType.SLOW, 600, "거래일 08:50(개장 10분 전)", blockedOnHoliday = true,
        crons = listOf(SchedulerCron.PAPER_TRADE_EXEC), krSessionAnchor = KrSessionAnchor.OPEN,
    ),
    PaperTradeSecondBuyScheduler(
        SchedulerType.SLOW, 300, "거래일 09:01(개장 1분 후 2차 매수)", blockedOnHoliday = true,
        crons = listOf(SchedulerCron.PAPER_TRADE_SECOND_BUY), krSessionAnchor = KrSessionAnchor.OPEN,
    ),
    ApiKeyExpiryScheduler(SchedulerType.SLOW, 60, "매일 09:00", crons = listOf(SchedulerCron.API_KEY_EXPIRY)),
    BriefingCoinDailyScheduler(SchedulerType.SLOW, 300, "매일 09:05", crons = listOf(SchedulerCron.BRIEFING_COIN_DAILY)),
    StockDividendScheduler(SchedulerType.SLOW, 60, "매일 13:30", crons = listOf(SchedulerCron.STOCK_DIVIDEND)),
    BriefingKrCloseScheduler(
        SchedulerType.SLOW, 300, "거래일 16:05(마감 35분 후)", blockedOnHoliday = true,
        crons = listOf(SchedulerCron.BRIEFING_KR_CLOSE), krSessionAnchor = KrSessionAnchor.CLOSE,
    ),
    BriefingKrHoldingsScheduler(SchedulerType.SLOW, 300, "거래일 20:05", blockedOnHoliday = true, crons = listOf(SchedulerCron.BRIEFING_KR_HOLDINGS)),
}
