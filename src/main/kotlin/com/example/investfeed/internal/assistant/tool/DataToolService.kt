package com.example.investfeed.internal.assistant.tool

import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.assistant.service.MarketFactSheetService
import com.example.investfeed.domain.assistant.service.TemplateFormat
import com.example.investfeed.domain.assistant.dto.message.Section
import com.example.investfeed.domain.assistant.service.BriefingTemplateRenderer
import com.example.investfeed.domain.calendar.service.EconomicCalendarService
import com.example.investfeed.domain.dividend.dto.res.StockDividendRes
import com.example.investfeed.domain.crypto.service.CoinQuoteService
import com.example.investfeed.domain.dividend.service.StockDividendService
import com.example.investfeed.domain.marketindex.service.MarketIndexService
import com.example.investfeed.domain.news.service.NewsService
import com.example.investfeed.domain.recommend.repository.StockPickHistoryRepository
import com.example.investfeed.domain.recommend.repository.StockPickRepository
import com.example.investfeed.global.holiday.HolidayService
import com.example.investfeed.global.holiday.KrMarketSessionService
import com.example.investfeed.domain.investor.dto.req.InvestorListReq
import com.example.investfeed.domain.investor.service.InvestorService
import com.example.investfeed.domain.us.stock.service.UsSessionBaseService
import com.example.investfeed.kiwoom.investor.client.InvestorClient
import com.example.investfeed.kiwoom.investor.dto.req.KiwoomInvestorTradeDayReq
import com.example.investfeed.kiwoom.investor.dto.req.KiwoomInvestorTradeRankListReq
import com.example.investfeed.kiwoom.etf.client.EtfClient
import com.example.investfeed.kiwoom.etf.dto.req.KiwoomEtfTimeTrendReq
import com.example.investfeed.kiwoom.stock.client.StockClient
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomDefaultStockInfoReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInfoReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInterestReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInvestorReq
import com.example.investfeed.kiwoom.us.stock.client.UsStockClient
import com.example.investfeed.kiwoom.us.stock.dto.req.KiwoomUsStockInfoReq
import com.example.investfeed.upbit.ticker.client.TickerClient
import com.example.investfeed.domain.assistant.service.UsMarketCalendarService
import com.example.investfeed.kiwoom.chart.client.StockChartClient
import com.example.investfeed.kiwoom.chart.dto.stock.req.KiwoomStockChartDayReq
import com.example.investfeed.kiwoom.us.chart.client.UsStockChartClient
import com.example.investfeed.kiwoom.us.chart.dto.req.KiwoomUsStockChartReq
import com.example.investfeed.upbit.candle.client.CandleClient
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mu.KotlinLogging
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.abs

@Service
class DataToolService(
    private val stockResolver: StockResolver,
    private val periodResolver: PeriodResolver,
    private val marketFactSheetService: MarketFactSheetService,
    private val marketIndexService: MarketIndexService,
    private val investorClient: InvestorClient,
    private val stockClient: StockClient,
    private val usStockClient: UsStockClient,
    private val tickerClient: TickerClient,
    private val economicCalendarService: EconomicCalendarService,
    private val stockPickRepository: StockPickRepository,
    private val stockPickHistoryRepository: StockPickHistoryRepository,
    private val newsService: NewsService,
    private val holidayService: HolidayService,
    private val krMarketSessionService: KrMarketSessionService,
    private val usMarketCalendarService: UsMarketCalendarService,
    private val stockChartClient: StockChartClient,
    private val usStockChartClient: UsStockChartClient,
    private val candleClient: CandleClient,
    private val investorService: InvestorService,
    private val usSessionBaseService: UsSessionBaseService,
    private val stockDividendService: StockDividendService,
    private val etfClient: EtfClient,
) {
    private val log = KotlinLogging.logger {}

    /** 도구 인자 범위의 기준. Python registry.py 도구 설명 문구("종목 1~3개" 등)도 이 값에 맞춘다 */
    companion object {
        const val MAX_STOCKS = 3
        const val MAX_STOCK_FLOW_DAYS = 10
        const val MAX_NEWS = 5
        const val MAX_CALENDAR = 50
        const val MAX_FLOW_STOCKS = 100   // 키움 1회 응답 전부. 카드는 처음 10개만 보이고 더보기로 카드 안 스크롤 (2026-10-18)
        val STREAK_DAYS_RANGE = 2..20
        val RANK_PERIODS = listOf(1, 3, 5, 10, 20)
        private val YYYYMMDD: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
        private val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private const val MARKET_CODE_ETF = "8"   // ka10100 marketCode — 종목 상세(StockService)와 같은 판정
        // 국내 개장·마감·NXT 시작(종목 상세가 시각을 보이기 시작하는 시각)은 날짜별 장 시각(KrMarketSessionService)
        private val KR_FLOW_FINAL: LocalTime = LocalTime.of(20, 0)   // 투자자 수급 확정 시각 (그 전 당일 수급은 잠정)
        private val US_OPEN_ET: LocalTime = LocalTime.of(9, 30)
        private val RECOMMEND_TIME: LocalTime = LocalTime.of(22, 0)   // 추천 산출 스케줄러 (SchedulerCron.RECOMMEND)
        private val KR_FLOW_CLOSED: LocalTime = LocalTime.of(20, 1)   // 투자자별 확정치 기준 (InvestorService 와 같음)
    }

    enum class Market { KOSPI, KOSDAQ }
    enum class Investor { FOREIGN, INSTITUTION, PENSION, INDIVIDUAL }
    enum class Side { BUY, SELL }

    data class MarketCard(val title: String, val asOf: LocalDateTime, val summary: String, val sections: List<Section>)

    data class TextReply(val reply: String)

    /**
     * 국내 지수 카드. date 미지정 = 장중이면 오늘, 아니면 직전 거래일. 지정하면 그날 (미래·휴장일·개장 전이면 문장으로 답).
     * 오늘 장중은 실시간 시세, 지난 날짜는 업종 일봉 + 저장된 확정 수급
     */
    fun marketSummary(market: Market?, date: LocalDate?): Any {
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        val session = krMarketSessionService.of(today)
        val openToday = !holidayService.isHoliday(today) && !now.toLocalTime().isBefore(session.open)
        val latest = if (openToday) today else holidayService.lastTradingDay(today.minusDays(1))
        val day = date ?: latest
        val md = TemplateFormat.monthDay(day)
        when {
            day.isAfter(today) -> return TextReply("${md}은 아직 장이 열리지 않았습니다.")
            holidayService.isHoliday(day) -> return TextReply("${md}은 휴장일입니다.")
            day == today && !openToday -> return TextReply("오늘 장은 아직 열리지 않았습니다. (${session.open.format(HH_MM)} 개장)")
        }

        val kospi = market != Market.KOSDAQ
        val kosdaq = market != Market.KOSPI
        val live = day == today
        val sheet = if (live) {
            marketFactSheetService.collectKrNow(now, kospi = kospi, kosdaq = kosdaq)
        } else {
            // 직전 거래일 수급은 다음 날 07:00 에 저장된다 → 그 전이면 실시간 조회값(직전 거래일 확정치)으로 채운다
            marketFactSheetService.collectKrOn(day, now, kospi = kospi, kosdaq = kosdaq).let { s ->
                if (s.flow == null && day == latest) s.copy(flow = marketFactSheetService.collectKrNow(now, kospi = kospi, kosdaq = kosdaq).flow) else s
            }
        }
        if (sheet.kospi == null && sheet.kosdaq == null) throw ToolException("$md 국내 지수 조회에 실패했습니다")
        val closed = !live || !now.toLocalTime().isBefore(session.close)
        val provisional = live && now.toLocalTime().isBefore(KR_FLOW_FINAL)
        val r = BriefingTemplateRenderer.renderKrMarketNow(sheet, kospi = kospi, kosdaq = kosdaq, provisional = provisional, flowRequired = live)
        val name = when (market) { Market.KOSPI -> "코스피"; Market.KOSDAQ -> "코스닥"; null -> "국내 시장" }
        return MarketCard("$name · $md ${if (closed) "종가" else "장중"}", now, r.summary, r.sections)
    }

    /** netAmountEok: 순매수 금액(억원). 키움은 백만원 단위로 주므로 /100 (대시보드와 같은 변환) */
    data class FlowStock(val code: String, val name: String, val netAmountEok: Long, val periodChangeRate: Double?, val streakDays: Int?)
    /** 코스피+코스닥 전체 순위 (투자자별 목록 화면과 같음). basis: 집계 기간 ("10/15(목)" 또는 "10/13(월)~10/15(목)"). provisional: 장중 잠정치 */
    data class MarketInvestorFlow(
        val investor: Investor, val days: Int, val side: Side, val minStreakDays: Int?, val stocks: List<FlowStock>,
        val basis: String? = null, val provisional: Boolean = false,
    )

    /** 직전에 끝난 거래일 (투자자 수급 확정 기준 20:01) */
    private fun latestClosedKr(now: LocalDateTime = LocalDateTime.now()): LocalDate {
        val today = now.toLocalDate()
        return if (!holidayService.isHoliday(today) && !now.toLocalTime().isBefore(KR_FLOW_CLOSED)) today else holidayService.lastTradingDay(today.minusDays(1))
    }

    /**
     * 투자자별 순매수·순매도 상위. investor·side 는 필수(모르면 비서가 되묻는다).
     * - 당일(1일)·외국인/기관·연속 조건 없음: 투자자별 목록 화면과 같은 로직 (장중 잠정치 ka10063, 그 외 직전 거래일 확정치 ka10058)
     * - "N일 연속" 조건: ka10131 (순매수만 제공 — 연속 순매도·날짜 지정은 미지원)
     * - 그 밖(기간·날짜 지정·연기금·개인): ka10058 확정치를 기간 합산. 현재가가 조회일과 무관한 "지금" 값이라 등락률은 직전 거래일 1일 조회에서만 채운다
     */
    fun marketInvestorFlow(investor: Investor, days: Int, side: Side, minStreakDays: Int?, requested: LocalDate?): Any {
        val date = requested?.takeUnless { it == LocalDate.now() && !holidayService.isHoliday(it) }
        if (days !in RANK_PERIODS) throw ToolException("days 는 ${RANK_PERIODS.joinToString("/")} 중 하나여야 합니다")
        if (minStreakDays != null && investor !in listOf(Investor.FOREIGN, Investor.INSTITUTION)) throw ToolException("연속 순매수 조건은 외국인·기관만 지원합니다")
        if (minStreakDays != null && minStreakDays !in STREAK_DAYS_RANGE) throw ToolException("연속 순매수 조건은 ${STREAK_DAYS_RANGE.first}~${STREAK_DAYS_RANGE.last}일로 지정해 주세요")
        date?.let { d -> unavailableDay(StockMarket.KR, d)?.let { return TextReply(it) } }
        if (minStreakDays != null && side == Side.SELL) return TextReply("연속 순매도 조건은 지원하지 않습니다. 연속 순매수만 조회할 수 있습니다.")
        if (minStreakDays != null && date != null) return TextReply("연속 순매수 조건은 날짜를 지정해 조회할 수 없습니다. 날짜 없이 물으시면 최근 기준으로 보여 드립니다.")

        val markets = listOf("001", "101")   // 결과는 화면과 같이 전체. ka10058·ka10131 시장구분에 전체가 없어 두 번 불러 합친다
        fun md(d: LocalDate) = TemplateFormat.monthDay(d)
        fun amount(v: String?) = TemplateFormat.parseLong(v)

        // 1) 화면과 같은 당일 순위
        if (date == null && days == 1 && minStreakDays == null && investor in listOf(Investor.FOREIGN, Investor.INSTITUTION)) {
            val req = InvestorListReq(
                trdeTp = if (side == Side.BUY) InvestorService.TRDE_BUY else InvestorService.TRDE_SELL,
                orgnTp = if (investor == Investor.FOREIGN) InvestorService.ORGN_FOREIGN else InvestorService.ORGN_INSTITUTION,
            )
            val res = investorService.listInvestors(req)
                ?: throw ToolException("투자자별 순위 조회에 실패했습니다")
            val stocks = res.investorList.orEmpty().mapNotNull { i ->
                val amt = amount(i.netprpsAmt) ?: return@mapNotNull null
                FlowStock(i.stkCd?.substringBefore("_") ?: return@mapNotNull null, i.stkNm ?: "", amt / 100, TemplateFormat.parse(i.fluRt), null)
            }.take(MAX_FLOW_STOCKS)
            val basis = res.baseDate?.let { md(LocalDate.parse(it)) }
            return MarketInvestorFlow(investor, days, side, null, stocks, basis, res.provisional)
        }

        // 2) N일 연속 순매수 (ka10131)
        if (minStreakDays != null) {
            val stocks = markets.flatMap { m ->
                val res = runBlocking { investorClient.investorTradeRankList(KiwoomInvestorTradeRankListReq(dt = days.toString(), mrkt_tp = m, stk_inds_tp = "0", amt_qty_tp = "0", stex_tp = "3")) }
                res.orgn_frgnr_cont_trde_prst.orEmpty().mapNotNull { r ->
                    val amt = amount(if (investor == Investor.FOREIGN) r.frgnr_nettrde_amt else r.orgn_nettrde_amt) ?: return@mapNotNull null
                    val streak = amount(if (investor == Investor.FOREIGN) r.frgnr_cont_netprps_dys else r.orgn_cont_netprps_dys)?.toInt()
                    FlowStock(r.stk_cd?.substringBefore("_") ?: return@mapNotNull null, r.stk_nm ?: "", amt / 100, TemplateFormat.parse(r.prid_stkpc_flu_rt), streak)
                }
            }
                .filter { it.netAmountEok > 0 && (it.streakDays ?: 0) >= minStreakDays }
                .sortedByDescending { it.netAmountEok }
                .take(MAX_FLOW_STOCKS)
            val end = latestClosedKr()
            return MarketInvestorFlow(investor, days, side, minStreakDays, stocks, "${md(end)} 기준")
        }

        // 3) ka10058 확정치 (기간·날짜 지정·연기금·개인)
        val latest = latestClosedKr()
        val end = date ?: latest
        val start = periodResolver.tradingDaysBack(days, end)
        val invsrTp = when (investor) { Investor.FOREIGN -> "9000"; Investor.INSTITUTION -> "9999"; Investor.PENSION -> "6000"; Investor.INDIVIDUAL -> "8000" }
        val withRate = days == 1 && end == latest
        val stocks = markets.flatMap { m ->
            val res = runBlocking {
                investorClient.investorTradeDay(KiwoomInvestorTradeDayReq(
                    strt_dt = start.format(YYYYMMDD), end_dt = end.format(YYYYMMDD), trde_tp = if (side == Side.BUY) "2" else "1",
                    mrkt_tp = m, invsr_tp = invsrTp, stex_tp = "3",
                ))
            }
            res?.invsr_daly_trde_stk.orEmpty().mapNotNull { r ->
                val amt = amount(r.netslmt_amt) ?: return@mapNotNull null
                val rate = if (!withRate) null else {
                    val cur = TemplateFormat.parse(r.cur_prc)?.let { abs(it) }
                    val pred = TemplateFormat.parse(r.pred_pre)
                    if (cur != null && pred != null && cur - pred > 0) pred / (cur - pred) * 100 else null
                }
                FlowStock(r.stk_cd?.substringBefore("_") ?: return@mapNotNull null, r.stk_nm ?: "", (if (side == Side.BUY) abs(amt) else -abs(amt)) / 100, rate, null)
            }
        }
            .sortedByDescending { abs(it.netAmountEok) }
            .take(MAX_FLOW_STOCKS)
        val basis = if (start == end) md(end) else "${md(start)}~${md(end)}"
        return MarketInvestorFlow(investor, days, side, null, stocks, basis)
    }

    data class StockQuote(
        val code: String, val name: String, val market: StockMarket, val link: String, val currency: String,
        val price: Double, val changeRate: Double?, val changeAmount: Double?, val volume: Double?,
        val high: Double?, val low: Double?, val high52w: Double?, val low52w: Double?,
        val title: String = name,   // 카드 제목(상세형) — 1종목 제목·비교 블록 제목 모두. 미국은 풀네임, 티커는 화면이 옆 칸으로
        val basis: String? = null,  // 기준 표기 "10/15(수) 종가"·"10/17(금) 장중"·"현지 10/15(수) 종가". 원화 마켓 코인의 실시간은 null
        val session: SessionQuote? = null,  // 미국 현재 장 이름과 등락률 (토스 연동 회원만). 없으면 키움 값만 보인다
        val profile: StockProfile? = null,  // 종목 기본 정보 (현재 시세만. 날짜 지정 시세·코인은 null)
        val krwPrice: Double? = null,       // 원화 마켓에 없는 코인의 원화 추산가. 가격·등락·고저는 모두 currency(BTC·USDT) 단위다
    )

    /**
     * 종목 상세 화면과 같은 값 (2026-11-11). 시가총액 단위: 국내 억원(ka10001 mac), 미국 천 USD.
     * PER·PBR·EPS·ROE·배당은 국내만 — 미국 시세 응답에 없다.
     */
    data class StockProfile(
        val sector: String?,
        val marketCap: Double?,
        val per: Double? = null, val pbr: Double? = null, val eps: Double? = null, val roe: Double? = null,
        val dividendYield: Double? = null,      // 작년 주당 배당금 합 / 현재가 (%) — 국내 종목 상세 배당수익률과 같은 식
        val lastDividend: LastDividend? = null, // 금액이 정해진 가장 최근 배당 (기준일 내림차순)
        val disparityRate: Double? = null,      // ETF 괴리율 (%, 부호 포함) — 국내 ETF 만
    )

    data class LastDividend(val baseDate: String?, val kind: String?, val amount: Double?, val payDate: String?)

    /** regularChange*: 방금 끝난 정규장의 등락. 애프터마켓부터 다음 데이마켓 전까지만 (종목 상세와 같음) */
    data class SessionQuote(
        val label: String, val regularClose: Double, val regularCloseDate: String, val changeAmount: Double, val changeRate: Double,
        val regularChangeAmount: Double? = null, val regularChangeRate: Double? = null,
    )

    /** 여러 종목 중 일부만 그날 조회할 수 없을 때 (예: 미국만 휴장) — 조회된 카드와 안내 문장을 함께 */
    data class QuoteAnswer(val quotes: List<StockQuote>, val notice: String)

    /** 시장별 "지금" 기준 거래일과 장중 여부 */
    private data class Session(val date: LocalDate, val open: Boolean)

    private fun krSession(now: LocalDateTime = LocalDateTime.now()): Session {
        val today = now.toLocalDate()
        val session = krMarketSessionService.of(today)
        val open = !holidayService.isHoliday(today) && !now.toLocalTime().isBefore(session.open)
        return Session(if (open) today else holidayService.lastTradingDay(today.minusDays(1)), open && now.toLocalTime().isBefore(session.close))
    }

    private fun usSession(): Session {
        val nowEt = LocalDateTime.now().atZone(UsMarketCalendarService.KST).withZoneSameInstant(UsMarketCalendarService.NY)
        val d = nowEt.toLocalDate()
        val started = usMarketCalendarService.isUsTradingDay(d) && !nowEt.toLocalTime().isBefore(US_OPEN_ET)
        val date = if (started) d else usMarketCalendarService.lastClosedUsTradingDay()
        val open = started && nowEt.toLocalTime().isBefore(usMarketCalendarService.closeTimeEt(d))
        return Session(date, open)
    }

    private fun unavailableDay(market: StockMarket, date: LocalDate): String? {
        val md = TemplateFormat.monthDay(date)
        return when (market) {
            StockMarket.KR -> {
                val today = LocalDate.now()
                val open = krMarketSessionService.of(today).open
                when {
                    date.isAfter(today) -> "${md}은 아직 장이 열리지 않았습니다."
                    holidayService.isHoliday(date) -> "${md}은 국내 증시 휴장일입니다."
                    date == today && !holidayService.isHoliday(today) && LocalTime.now().isBefore(open) -> "오늘 국내 장은 아직 열리지 않았습니다. (${open.format(HH_MM)} 개장)"
                    else -> null
                }
            }
            StockMarket.US -> when {
                !usMarketCalendarService.isUsTradingDay(date) -> "미국 증시는 현지 ${md} 휴장일입니다."
                date.isAfter(usSession().date) -> "미국 증시 현지 ${md} 장은 아직 열리지 않았습니다."
                else -> null
            }
            StockMarket.CRYPTO -> if (date.isAfter(LocalDate.now())) "${md}은 아직 오지 않은 날짜입니다." else null
        }
    }

    /**
     * date 미지정 = 현재 시세. 지정하면 그날 일봉(종가·고가·저가·거래량, 전일 종가 대비 등락). 미국은 현지 날짜, 코인은 09:00~익일 09:00 일봉.
     */
    fun stockQuotes(queries: List<String>, memberId: Long, marketHint: StockMarket?, date: AssistantDate?): Any {
        if (queries.isEmpty()) throw ToolException("종목을 입력해 주세요")
        if (queries.size > MAX_STOCKS) throw ToolException("종목은 최대 ${MAX_STOCKS}개까지 비교할 수 있습니다")
        val stocks = queries.map { q -> stockResolver.resolve(q, memberId, marketHint) }
        // 종목마다 시장 기준으로 날짜를 정한다 (미국 "오늘"은 날짜 없이 = 지금 시세)
        fun dateOf(s: ResolvedStock) = date?.resolve(s.market)
        if (stocks.all { dateOf(it) == null }) return stocks.map { quote(it) }

        val notices = stocks.mapNotNull { s -> dateOf(s)?.let { unavailableDay(s.market, it) } }.distinct()
        val available = stocks.filter { s -> dateOf(s)?.let { unavailableDay(s.market, it) } == null }
        if (available.isEmpty()) return TextReply(notices.joinToString("\n"))
        val noTrades = mutableListOf<String>()
        val quotes = available.mapNotNull { s ->
            val d = dateOf(s)
            if (d == null || isLiveDay(s.market, d)) quote(s)
            else dailyQuote(s, d) ?: null.also { noTrades += "${s.name}은(는) ${TemplateFormat.monthDay(d)} 09:00~익일 09:00에 거래가 없었습니다." }
        }
        val notice = (notices + noTrades).joinToString("\n")
        return if (quotes.isEmpty()) TextReply(notice) else if (notice.isEmpty()) quotes else QuoteAnswer(quotes, notice)
    }

    private fun isLiveDay(market: StockMarket, date: LocalDate): Boolean = when (market) {
        StockMarket.KR -> date == LocalDate.now()
        StockMarket.US -> date == usSession().date && usSession().open
        StockMarket.CRYPTO -> date == LocalDate.now()
    }

    /** null = 그날 거래가 없던 코인. 원화 마켓에 없는 코인은 거래가 없는 날이 흔하고, 그날은 일봉도 없다 */
    private fun dailyQuote(s: ResolvedStock, date: LocalDate): StockQuote? {
        val key = date.format(YYYYMMDD)
        val md = TemplateFormat.monthDay(date)
        fun p(v: String?) = TemplateFormat.parse(v)?.let { abs(it) }
        fun build(close: Double, prev: Double?, volume: Double?, high: Double?, low: Double?, currency: String, basis: String) = StockQuote(
            s.code, s.name, s.market, s.link, currency,
            price = close, changeRate = prev?.takeIf { it > 0 }?.let { (close / it - 1) * 100 }, changeAmount = prev?.let { close - it },
            volume = volume, high = high, low = low, high52w = null, low52w = null, title = s.title, basis = basis,
        )
        return when (s.market) {
            StockMarket.KR -> {
                val rows = runBlocking { stockChartClient.chartDayList(KiwoomStockChartDayReq(stk_cd = s.code, base_dt = key, upd_stkpc_tp = "1")) }
                    .stk_dt_pole_chart_qry.orEmpty()
                val i = rows.indexOfFirst { it.dt == key }.takeIf { it >= 0 } ?: throw ToolException("${s.name} ${md} 시세가 없습니다")
                val r = rows[i]
                build(p(r.cur_prc) ?: throw ToolException("${s.name} ${md} 종가가 없습니다"), rows.getOrNull(i + 1)?.let { p(it.cur_prc) },
                    p(r.trde_qty), p(r.high_pric), p(r.low_pric), "KRW", "$md 종가")
            }
            StockMarket.US -> {
                val rows = usStockChartClient.usStockDayChart(KiwoomUsStockChartReq(stex_tp = s.stexTp ?: "ND", stk_cd = s.code), stopAt = key)
                    .result_list.orEmpty()
                val i = rows.indexOfFirst { it.dt == key }.takeIf { it >= 0 } ?: throw ToolException("${s.name} 현지 ${md} 시세가 없습니다")
                val r = rows[i]
                build(p(r.cur_prc) ?: throw ToolException("${s.name} 현지 ${md} 종가가 없습니다"), rows.getOrNull(i + 1)?.let { p(it.cur_prc) },
                    p(r.acc_trde_qty), p(r.high_pric), p(r.low_pric), "USD", "현지 $md 종가")
            }
            StockMarket.CRYPTO -> {
                // 업비트 일봉은 KST 09:00 시작 → 그날 캔들은 다음 날 09:00(= UTC 00:00) 직전까지
                val to = "${date.plusDays(1)}T00:00:00"   // candle_date_time_utc 형식 (CryptoService 페이지 조회와 같음)
                fun candle(market: String) = candleClient.getCandlesDays(market, count = 1, to = to).firstOrNull()
                    ?.takeIf { it.candle_date_time_kst?.startsWith(date.toString()) == true }
                val currency = s.coinCurrency
                val c = candle(s.coinMarket) ?: if (s.noKrwMarket) return null else throw ToolException("${s.name} ${md} 시세가 없습니다")
                val close = c.trade_price ?: throw ToolException("${s.name} ${md} 종가가 없습니다")
                // 원화 추산은 그날의 BTC·USDT 종가로 계산한다. 이 조회만 실패하면 추산 없이 보여 준다
                val krwRate = if (!s.noKrwMarket) null else runCatching { candle("KRW-$currency") }
                    .onFailure { log.failure(it) { "원화 환산용 일봉 조회 실패 KRW-$currency" } }.getOrNull()?.trade_price
                build(close, c.prev_closing_price, c.candle_acc_trade_volume, c.high_price, c.low_price, currency, "$md 일봉 (09:00~익일 09:00)")
                    .copy(krwPrice = krwRate?.let { close * it })
            }
        }
    }

    private fun quote(s: ResolvedStock): StockQuote = currentQuote(s).let { q ->
        when (s.market) {
            StockMarket.KR -> q.copy(basis = krQuoteBasis())
            StockMarket.US -> q.copy(
                basis = usTickBasis(s.stexTp ?: "ND", s.code)
                    ?: usSession().let { "현지 ${TemplateFormat.monthDay(it.date)} ${if (it.open) "장중" else "기준"}" },
                session = sessionQuote(s.code, q.price),
            )
            StockMarket.CRYPTO -> q
        }
    }

    /**
     * 국내 종목 상세 날짜 줄과 같은 규칙 (StockDetail.tsx): 오늘 NXT 시작(평소 08:00, 프리마켓 휴장일은 개장)~20:00 이면 "11/11(수) 16:57",
     * 그 밖(20시 이후·개장 전·휴장일)은 직전 거래일 "11/10(화) 장마감" (2026-11-11)
     */
    private fun krQuoteBasis(now: LocalDateTime = LocalDateTime.now()): String {
        val s = krSession(now)
        val t = now.toLocalTime()
        val live = s.date == now.toLocalDate() && !t.isBefore(krMarketSessionService.of(s.date).nxtOpen) && t.isBefore(KR_FLOW_FINAL)
        return "${TemplateFormat.monthDay(s.date)} ${if (live) now.format(HH_MM) else "장마감"}"
    }

    private fun sessionQuote(code: String, price: Double): SessionQuote? =
        runCatching { runBlocking { usSessionBaseService.quoteSession(code) } }
            .onFailure { log.failure(it) { "미국 장구분 기준 종가 조회 실패 $code" } }.getOrNull()
            ?.let { s ->
                SessionQuote(
                    s.label, s.regularClose, TemplateFormat.monthDay(s.baseDate), price - s.regularClose, (price / s.regularClose - 1) * 100,
                    regularChangeAmount = s.regularChange?.amount, regularChangeRate = s.regularChange?.rate,
                )
            }

    private fun usTickBasis(stexTp: String, code: String): String? =
        runCatching { usStockChartClient.usStockLatestTick(KiwoomUsStockChartReq(stex_tp = stexTp, stk_cd = code)) }
            .onFailure { log.failure(it) { "미국 최근 체결 조회 실패 $code" } }.getOrNull()
            ?.let { usMarketCalendarService.tickBasis(it.cntr_tm, it.bus_dt) }

    /** 국내 종목 상세(StockDetail.tsx dividendYield)와 같은 식: 작년 기준일 배당금 합 / 현재가, 소수 2자리 */
    private fun dividendYield(dividends: List<StockDividendRes>, price: Double): Double? {
        val lastYear = (LocalDate.now().year - 1).toString()
        val amount = dividends.filter { it.dvdnBasDt?.take(4) == lastYear }.sumOf { TemplateFormat.parse(it.stckGenrDvdnAmt) ?: 0.0 }
        return if (amount > 0 && price > 0) Math.round(amount / price * 10000) / 100.0 else null
    }

    private fun currentQuote(s: ResolvedStock): StockQuote = when (s.market) {
        StockMarket.KR -> runBlocking {
            // 기본정보(ka10001)·종목정보(ka10100)는 시세와 따로 받아 실패해도 시세 카드는 보인다
            val defDeferred = async {
                runCatching { stockClient.stockDefaultInfo(KiwoomDefaultStockInfoReq(stk_cd = s.code)) }
                    .onFailure { log.failure(it) { "종목 기본정보 조회 실패 ${s.code}" } }.getOrNull()
            }
            val stockInfoDeferred = async {
                runCatching { stockClient.stockInfo(KiwoomStockInfoReq(stk_cd = s.code.substringBefore("_"))) }
                    .onFailure { log.failure(it) { "종목 정보 조회 실패 ${s.code}" } }.getOrNull()
            }
            val info = stockClient.stockInterest(KiwoomStockInterestReq(stk_cd = s.code)).atn_stk_infr?.firstOrNull()
                ?: throw ToolException("${s.name} 시세 조회에 실패했습니다")
            val def = defDeferred.await()
            val stockInfo = stockInfoDeferred.await()
            fun p(v: String?) = TemplateFormat.parse(v)?.let { abs(it) }
            val price = p(info.cur_prc) ?: throw ToolException("${s.name} 현재가가 없습니다")
            val etf = stockInfo?.marketCode == MARKET_CODE_ETF
            // ETF 괴리율: 종목 상세와 같은 ka40003 최신 navetf (ETF 만)
            val disparityDeferred = if (etf) async {
                runCatching { etfClient.etfTimeTrend(KiwoomEtfTimeTrendReq(stk_cd = s.code.substringBefore("_"))) }
                    .onFailure { log.failure(it) { "ETF 괴리율 조회 실패 ${s.code}" } }.getOrNull()
                    ?.etftisl_trnsn?.firstOrNull { !it.navetf.isNullOrBlank() }?.navetf
            } else null
            val dividends = runCatching { stockDividendService.getDividendList(s.code, stockInfo?.marketCode) }
                .onFailure { log.failure(it) { "배당 내역 조회 실패 ${s.code}" } }.getOrDefault(emptyList())
            // PER·PBR·EPS·ROE 는 주식에만 있는 지표 — ETF 는 비운다
            fun stockOnly(v: String?) = if (etf) null else TemplateFormat.parse(v)
            StockQuote(
                s.code, s.name, s.market, s.link, "KRW",
                price = price,
                changeRate = TemplateFormat.parse(info.flu_rt), changeAmount = TemplateFormat.parse(info.pred_pre), volume = p(info.trde_qty),
                high = p(info.high_pric), low = p(info.low_pric), high52w = p(def?._250hgst), low52w = p(def?._250lwst), title = s.title,
                profile = StockProfile(
                    sector = stockInfo?.upName?.takeIf { it.isNotBlank() },
                    marketCap = p(def?.mac),
                    per = stockOnly(def?.per), pbr = stockOnly(def?.pbr),
                    eps = stockOnly(def?.eps), roe = stockOnly(def?.roe),
                    disparityRate = TemplateFormat.parse(disparityDeferred?.await()),
                    dividendYield = dividendYield(dividends, price),
                    // 금액 미확정 배당(기준일만 있고 주당 0원)은 건너뛴다 — 예: 삼성전자 9/30 기준일 공시 직후
                    lastDividend = dividends.firstNotNullOfOrNull { d ->
                        TemplateFormat.parse(d.stckGenrDvdnAmt)?.takeIf { it > 0 }
                            ?.let { LastDividend(d.dvdnBasDt, d.stckDvdnRcdNm, it, d.cashDvdnPayDt) }
                    },
                ),
            )
        }
        StockMarket.US -> {
            val r = usStockClient.usStockInfo(KiwoomUsStockInfoReq(stex_tp = s.stexTp ?: "ND", stk_cd = s.code))
            fun p(v: String?) = TemplateFormat.parse(v)?.let { abs(it) }
            val price = p(r.cur_prc) ?: throw ToolException("${s.name} 현재가가 없습니다")
            // 토스 연동 회원은 웹과 같이 토스 기준 전일대비 (미연동이면 키움 값)
            val change = runBlocking { usSessionBaseService.streamPriceChanges(mapOf(s.code to price)) }[s.code]
            StockQuote(
                s.code, s.name, s.market, s.link, "USD",
                price = price,
                changeRate = TemplateFormat.parse(change?.fluRt ?: r.flu_rt), changeAmount = TemplateFormat.parse(change?.predPre ?: r.pred_pre), volume = p(r.acc_trde_qty),
                high = p(r.high_pric), low = p(r.low_pric), high52w = p(r.wk52_hgst_pric), low52w = p(r.wk52_lwst_pric), title = s.title,
                // 미국 상세 화면과 같은 표기: 업종 "대분류 / 소분류", 시가총액 천 USD
                profile = StockProfile(
                    sector = listOfNotNull(r.lg_inds_cd, r.sm_inds_cd).filter { it.isNotBlank() }.joinToString(" / ").ifBlank { null },
                    marketCap = p(r.mac),
                ),
            )
        }
        StockMarket.CRYPTO -> {
            // 원화 마켓에 없는 코인은 코인 상세 화면처럼 BTC·USDT 가격 그대로 보이고, 원화는 추산값을 따로 준다
            val currency = s.coinCurrency
            val rateMarket = "KRW-$currency".takeIf { s.noKrwMarket }
            val tickers = tickerClient.getTickers(listOfNotNull(s.coinMarket, rateMarket).joinToString(","))
            val t = tickers.find { it.market == s.coinMarket } ?: throw ToolException("${s.name} 시세 조회에 실패했습니다")
            val price = t.trade_price ?: throw ToolException("${s.name} 현재가가 없습니다")
            // 오늘 거래가 없으면 등락은 0 이고 오늘의 고가·저가는 없다
            val tradedToday = rateMarket == null || CoinQuoteService.isTradedToday(t)
            val prev = (if (tradedToday) t.prev_closing_price else price)?.takeIf { it > 0 }
            val tradedAt = t.trade_timestamp?.let { Instant.ofEpochMilli(it).atZone(UsMarketCalendarService.KST) }
            // 업비트의 하루는 09:00 에 바뀌어, 오늘 새벽 거래도 어제 거래로 친다. 그때는 날짜와 어긋나지 않게 적는다
            val noTrade = if (tradedAt?.toLocalDate() == LocalDate.now()) "오전 9시 이후 거래 없음" else "오늘 거래 없음"
            StockQuote(
                s.code, s.name, s.market, s.link, currency,
                price = price, changeRate = prev?.let { (price / it - 1) * 100 }, changeAmount = prev?.let { price - it }, volume = t.acc_trade_volume_24h,
                high = t.high_price.takeIf { tradedToday }, low = t.low_price.takeIf { tradedToday },
                high52w = t.highest_52_week_price, low52w = t.lowest_52_week_price, title = s.title,
                basis = if (rateMarket == null) null else listOfNotNull(
                    tradedAt?.let { "${TemplateFormat.monthDay(it.toLocalDate())} ${it.format(HH_MM)} 거래" },
                    noTrade.takeIf { !tradedToday },
                ).joinToString(" · ").ifEmpty { null },
                krwPrice = tickers.find { it.market == rateMarket }?.trade_price?.let { price * it },
            )
        }
    }

    /** 순매수 금액은 억원 (ka10059 amt_qty_tp=1 은 백만원 → /100). changeRate 는 ka10059 flu_rt 가 100배(+167 = +1.67%)라 /100 */
    data class StockFlowDay(val date: String, val foreignEok: Long?, val institutionEok: Long?, val individualEok: Long?, val close: Double?, val changeRate: Double?)
    data class StockInvestorFlow(
        val code: String, val name: String, val link: String, val days: List<StockFlowDay>,
        val foreignStreak: Int, val institutionStreak: Int,   // 최근일부터 같은 방향 연속일수. 양수=순매수, 음수=순매도
    )

    /** 국내만 (ka10059 금액 기준). 미국·코인은 종목별 수급 데이터가 없다 (Q-10) */
    /** date 지정 시 그날까지 거슬러 n일 (연속일수도 그날 기준). 미래·휴장일·개장 전이면 문장으로 답한다 */
    fun stockInvestorFlows(queries: List<String>, memberId: Long, days: Int, date: LocalDate?): Any {
        if (queries.isEmpty()) throw ToolException("종목을 입력해 주세요")
        if (queries.size > MAX_STOCKS) throw ToolException("종목은 최대 ${MAX_STOCKS}개까지 비교할 수 있습니다")
        date?.let { d -> unavailableDay(StockMarket.KR, d)?.let { return TextReply(it) } }
        val n = days.coerceIn(1, MAX_STOCK_FLOW_DAYS)
        val base = date ?: LocalDate.now()
        return queries.map { q ->
            val s = stockResolver.resolve(q, memberId)
            if (s.market != StockMarket.KR) throw ToolException("종목별 수급은 국내 주식만 조회할 수 있습니다: ${s.name}")
            val rows = runBlocking {
                stockClient.stockInvestor(KiwoomStockInvestorReq(dt = base.format(YYYYMMDD), stk_cd = s.assetCode, amt_qty_tp = "1", trde_tp = "0", unit_tp = "1"))
            }.stk_invsr_orgn?.filter { (it.dt ?: "") <= base.format(YYYYMMDD) }?.take(n) ?: emptyList()
            val list = rows.map { r ->
                fun eok(v: String?) = TemplateFormat.parseLong(v)?.let { it / 100 }
                StockFlowDay(r.dt ?: "", eok(r.frgnr_invsr), eok(r.orgn), eok(r.ind_invsr),
                    TemplateFormat.parse(r.cur_prc)?.let { abs(it) }, TemplateFormat.parse(r.flu_rt)?.let { it / 100 })
            }
            StockInvestorFlow(s.code, s.name, s.link, list, streak(list.map { it.foreignEok }), streak(list.map { it.institutionEok }))
        }
    }

    /** 최근일부터 부호가 같은 날 수. 첫 값이 0·null 이면 0 */
    private fun streak(values: List<Long?>): Int {
        val first = values.firstOrNull()?.takeIf { it != 0L } ?: return 0
        val sign = if (first > 0) 1 else -1
        val count = values.takeWhile { v -> v != null && v != 0L && (if (v > 0) 1 else -1) == sign }.size
        return count * sign
    }

    /** 미국 시장: 미국 마감 브리핑과 같은 지수 타일(나스닥·S&P500·다우·필라델피아 반도체) + 국채 + 환율 */
    fun globalIndexes(): MarketCard {
        val now = LocalDateTime.now()
        val sheet = marketFactSheetService.collectUsNow(now)
        if (sheet.indexes == null) throw ToolException("미국 지수 조회에 실패했습니다")
        val r = BriefingTemplateRenderer.renderUsMarketNow(sheet)
        // 기준일 표기: 장중이면 진행 중인 현지 거래일, 아니면(주말·개장 전 포함) 직전에 끝난 현지 거래일 종가
        val session = usSession()
        return MarketCard("미국 시장 · 현지 ${TemplateFormat.monthDay(session.date)} ${if (session.open) "장중" else "종가"}", now, r.summary, r.sections)
    }

    data class CalendarItem(val date: String, val name: String, val country: String, val type: String, val value: String?)

    enum class CalendarType(val eventTypes: Set<String>) {
        INDICATOR(setOf("INDICATOR", "GDP_RELEASE", "CPI_RELEASE")),
        HOLIDAY(setOf("HOLIDAY")),
        MEETING(setOf("RATE_DECISION", "US_RATE_DECISION")),
    }

    enum class CalendarCountry { KR, US }

    fun calendar(from: LocalDate, to: LocalDate, keyword: String?, type: CalendarType?, country: CalendarCountry?): List<CalendarItem> {
        if (to.isBefore(from)) throw ToolException("종료일이 시작일보다 앞섭니다")
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > 92) throw ToolException("일정은 최대 3개월 범위로 조회할 수 있습니다")
        var ym = YearMonth.from(from)
        val end = YearMonth.from(to)
        val out = mutableListOf<CalendarItem>()
        while (!ym.isAfter(end)) {
            val events = runCatching { economicCalendarService.listEvents(ym.year, ym.monthValue).events }
                .onFailure { log.failure(it) { "캘린더 조회 실패 $ym" } }.getOrDefault(emptyList())
            out += events
                .filter { runCatching { LocalDate.parse(it.date) }.getOrNull()?.let { d -> !d.isBefore(from) && !d.isAfter(to) } ?: false }
                .filter { keyword.isNullOrBlank() || it.name.contains(keyword, ignoreCase = true) }
                .filter { type == null || it.type in type.eventTypes }
                .filter { country == null || it.country == country.name }
                // 안내(note: 전월비 대체·미발표)를 값 뒤에 — 경제 일정 화면과 같은 표기
                .map { CalendarItem(it.date, it.name, it.country, it.type, listOfNotNull(it.value, it.note).joinToString(" ").ifBlank { null }) }
            ym = ym.plusMonths(1)
        }
        return out.sortedBy { it.date }.take(MAX_CALENDAR)
    }

    data class RecommendItem(val code: String, val name: String, val grade: String)
    data class RecommendList(val label: String, val pickDate: LocalDateTime?, val items: List<RecommendItem>)

    /** 당일 추천 (C-12: 모의투자 아님). 등급명만, 사유 없음 */
    /**
     * date 미지정 = 현재 추천(stock_pick). 지정하면 그날 산출한 추천 기록(stock_pick_history, 매일 22:00 산출 → 다음 거래일용).
     * 카드의 "M/D 기준" 과 같은 날짜 기준
     */
    fun recommendList(grade: String?, date: LocalDate?): Any {
        if (date == null) {
            val picks = stockPickRepository.findAllByOrderByStkCdAsc()
                .filter { grade == null || it.type.equals(grade, ignoreCase = true) }
                .map { RecommendItem(it.stkCd.substringBefore("_"), it.stkNm, it.type) }
            return RecommendList("추천 종목", stockPickHistoryRepository.findMaxPickDate(), picks)
        }
        // 날짜를 말하면 그날 22:00 산출분 ("오늘"도 날짜 — 오늘 22:00 산출분)
        val md = TemplateFormat.monthDay(date)
        val today = LocalDate.now()
        val prefix = if (date == today) "오늘 " else ""
        if (date.isAfter(today)) return TextReply("${md} 추천은 아직 산출되지 않았습니다.")
        if (holidayService.isHoliday(date)) return TextReply("$prefix${md}은 휴장일이라 추천이 없습니다.")
        val rows = stockPickHistoryRepository.findByPickDateBetween(date.atStartOfDay(), date.plusDays(1).atStartOfDay().minusNanos(1))
        if (rows.isEmpty()) {
            if (date == today && LocalTime.now().isBefore(RECOMMEND_TIME)) return TextReply("오늘 추천은 22:00에 산출됩니다.")
            return TextReply("$prefix${md} 추천 기록이 없습니다.")
        }
        val picks = rows
            .filter { grade == null || it.type.equals(grade, ignoreCase = true) }
            .sortedBy { it.stkCd }
            .map { RecommendItem(it.stkCd.substringBefore("_"), it.stkNm, it.type) }
        return RecommendList("추천 종목", rows.maxOf { it.pickDate }, picks)
    }

    data class NewsRow(val title: String, val link: String, val pubDate: String)

    fun searchNews(query: String, n: Int): List<NewsRow> {
        if (query.isBlank()) throw ToolException("검색어를 입력해 주세요")
        return newsService.searchNews(query, 1).items.take(n.coerceIn(1, MAX_NEWS)).map { NewsRow(it.title, it.link, it.pubDate) }
    }
}
