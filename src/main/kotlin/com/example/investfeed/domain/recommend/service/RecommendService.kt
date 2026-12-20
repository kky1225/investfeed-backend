package com.example.investfeed.domain.recommend.service

import com.example.investfeed.kiwoom.socket.KiwoomStreamClient
import com.example.investfeed.kiwoom.socket.dto.StreamMarket
import com.example.investfeed.kiwoom.socket.dto.StreamEntry
import com.example.investfeed.common.util.DateUtil
import com.example.investfeed.common.util.apiResponseError
import com.example.investfeed.common.util.failure
import com.example.investfeed.domain.auth.repository.MemberRepository
import com.example.investfeed.domain.holding.repository.BrokerRepository
import com.example.investfeed.domain.holding.repository.MemberHoldingRepository
import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.domain.monitoring.enum.SchedulerName
import com.example.investfeed.domain.monitoring.service.SchedulerLogService
import com.example.investfeed.global.holiday.HolidayService
import com.example.investfeed.domain.recommend.dto.req.RecommendListStreamReq
import com.example.investfeed.domain.recommend.dto.res.RecommendGrade
import com.example.investfeed.domain.recommend.dto.res.RecommendGradeHistoryRes
import com.example.investfeed.domain.recommend.dto.res.RecommendListItem
import com.example.investfeed.domain.recommend.dto.res.RecommendListRes
import com.example.investfeed.domain.recommend.entity.RecommendSetting
import com.example.investfeed.domain.recommend.entity.RiskCategory
import com.example.investfeed.domain.recommend.entity.RiskPreset
import com.example.investfeed.domain.recommend.entity.StockPick
import com.example.investfeed.domain.recommend.entity.StockPickHistory
import com.example.investfeed.domain.recommend.Position
import com.example.investfeed.domain.recommend.adjustment.AdjustmentModule
import com.example.investfeed.domain.recommend.marketmacro.MarketIndexAdjustmentModule
import com.example.investfeed.domain.recommend.repository.StockPickHistoryRepository
import com.example.investfeed.domain.recommend.repository.StockPickRepository
import com.example.investfeed.domain.stock.dto.req.StockInfoListReq
import com.example.investfeed.domain.stock.dto.res.StockInfoList
import com.example.investfeed.kiwoom.auth.service.AuthClient
import com.example.investfeed.kiwoom.chart.client.StockChartClient
import com.example.investfeed.kiwoom.chart.dto.stock.req.KiwoomStockChartDayReq
import com.example.investfeed.kiwoom.price.client.PriceClient
import com.example.investfeed.kiwoom.price.dto.req.KiwoomInvestorTradeCloseMarketReq
import com.example.investfeed.kiwoom.price.dto.res.KiwoomInvestorTradeCloseMarketItemList
import com.example.investfeed.kiwoom.stock.client.StockClient
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockInvestor
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockInvestorRes
import com.example.investfeed.kiwoom.stock.dto.res.KiwoomStockDefaultInfoRes
import com.example.investfeed.kiwoom.chart.dto.stock.res.KiwoomStockChartDay
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomDefaultStockInfoReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInterestReq
import com.example.investfeed.kiwoom.stock.dto.req.KiwoomStockInvestorReq
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt
import com.example.investfeed.domain.papertrade.service.TrancheCalculator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.coroutines.cancellation.CancellationException
import com.example.investfeed.global.coroutine.mapConcurrently

@Service
class RecommendService(
    private val kiwoomStreamClient: KiwoomStreamClient,
    private val priceClient: PriceClient,
    private val stockClient: StockClient,
    private val stockChartClient: StockChartClient,
    private val stockPickRepository: StockPickRepository,
    private val stockPickHistoryRepository: StockPickHistoryRepository,
    private val stockPickWriter: StockPickWriter,
    private val memberRepository: MemberRepository,
    private val memberHoldingRepository: MemberHoldingRepository,
    private val brokerRepository: BrokerRepository,
    private val holidayService: HolidayService,
    private val authClient: AuthClient,
    private val schedulerLogService: SchedulerLogService,
    private val recommendSettingService: RecommendSettingService,
    private val marketIndexAdjustmentModule: MarketIndexAdjustmentModule,
    private val adjustmentModules: List<AdjustmentModule>,
    @param:Value("\${scheduler.login-id:admin}")
    private val schedulerLoginId: String
) {
    private val log = KotlinLogging.logger {}

    fun runRecommendStock() {
        schedulerLogService.execute(SchedulerName.RecommendScheduler) {
            setSchedulerSecurityContext()
            try {
                authClient.accessToken()
                report(runBlocking { doRecommendStock() })   // 코루틴 경계: SecurityContext 가 묶인 이 스레드에서만 실행
            } catch (e: Exception) {
                clearPicksAfterFailure(e)
                throw e
            } finally {
                SecurityContextHolder.clearContext()
            }
        }
    }

    /** 실패한 배치의 지난 추천으로 다음 날 모의투자가 신규 진입하지 않도록 목록을 비운다 */
    private fun clearPicksAfterFailure(cause: Exception) {
        // 배치 실패 자체는 SchedulerLogService.execute 가 1건 기록한다
        runCatching { stockPickWriter.clearCurrent() }
            .onSuccess { log.warn { "추천 배치 실패 — 추천 목록을 비움: ${cause.message}" } }
            .onFailure { log.failure(it) { "추천 배치 실패 후 추천 목록 비우기 실패 — 지난 추천이 남아 있음: ${cause.message}" } }
    }

    @Transactional
    fun runRefreshTodayDirection() {
        schedulerLogService.execute(SchedulerName.RecommendTodayDirectionScheduler) {
            setSchedulerSecurityContext()
            try {
                authClient.accessToken()
                report(runBlocking { doRefreshTodayDirection() })
            } finally {
                SecurityContextHolder.clearContext()
            }
        }
    }

    /** 결과 요약을 돌려준다 (성공 로그는 SchedulerLogService.execute 가 남김) */
    private suspend fun doRefreshTodayDirection(): String {
        val today = DateUtil.today("yyyyMMdd")
        val picks = stockPickRepository.findAll()
        if (picks.isEmpty()) return "추천 없음"

        val directions = picks.mapConcurrently(RECOMMEND_CONCURRENCY) { pick -> refreshTodayDirection(pick, today) }
        val matchCount = directions.count { it == "MATCH" }
        val mismatchCount = directions.count { it == "MISMATCH" }
        val nullCount = directions.size - matchCount - mismatchCount

        stockPickRepository.saveAll(picks)
        return "당일 매매 동향 MATCH=$matchCount, MISMATCH=$mismatchCount, NULL=$nullCount"
    }

    private suspend fun refreshTodayDirection(pick: StockPick, today: String): String? {
        return try {
            val res = stockClient.stockInvestor(
                req = KiwoomStockInvestorReq(
                    dt = today,
                    stk_cd = pick.stkCd,
                    amt_qty_tp = "2",
                    trde_tp = "0",
                    unit_tp = "1"
                )
            )
            if (res.return_code != 0) {
                log.apiResponseError(ApiProvider.KIWOOM) { "api=stockInvestor, return_code=${res.return_code}, return_msg=${res.return_msg}" }
                pick.todayDirection = null
                return null
            }
            val firstItem = res.stk_invsr_orgn?.firstOrNull()
            if (firstItem?.dt != today) {
                pick.todayDirection = null
                return null
            }
            val frgnr = firstItem.frgnr_invsr?.toLongOrNull() ?: 0L
            val penfnd = firstItem.penfnd_etc?.toLongOrNull() ?: 0L
            val direction = computeTodayDirection(frgnr, penfnd, pick.originSide)
            pick.todayDirection = direction
            direction
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "todayDirection 갱신 실패 stkCd=${pick.stkCd}" }
            pick.todayDirection = null
            null
        }
    }

    private fun computeTodayDirection(frgnr: Long, penfnd: Long, originSide: String?): String? {
        return when (originSide) {
            "BUY" -> when {
                frgnr > 0 && penfnd > 0 -> "MATCH"
                frgnr < 0 && penfnd < 0 -> "MISMATCH"
                else -> null
            }
            "SELL" -> when {
                frgnr < 0 && penfnd < 0 -> "MATCH"
                frgnr > 0 && penfnd > 0 -> "MISMATCH"
                else -> null
            }
            else -> null
        }
    }

    /** 결과 요약을 돌려준다 (성공 로그는 SchedulerLogService.execute 가 남김) */
    private suspend fun doRecommendStock(): String {
        val isHoliday = holidayService.isHoliday()

        val now = if (isHoliday) {
            holidayService.lastTradingDay().atTime(22, 0)
        } else {
            LocalDateTime.now()
        }

        val (riskMap, marketTypeMap) = fetchStockMetadataMaps()
        check(riskMap.isNotEmpty()) { "종목 메타데이터 조회 결과 없음 — 위험 플래그 없이 추천을 저장하지 않음" }

        // ka10066 은 연속조회(next-key) 체인이라 순차. 32페이지 안팎.
        val kiwoomInvestorTradeCloseMarketRes = priceClient.investorTradeCloseMarket(
            req = KiwoomInvestorTradeCloseMarketReq(
                mrkt_tp = "000",
                amt_qty_tp = "1",
                trde_tp = "0",
                stex_tp = "3"
            )
        )

        if (kiwoomInvestorTradeCloseMarketRes.return_code != 0) {
            // 기록은 SchedulerLogService.execute 가 이 예외로 1건 남긴다
            throw IllegalStateException(
                "RecommendScheduler 핵심 API(investorTradeCloseMarket) 실패 — " +
                    "return_code=${kiwoomInvestorTradeCloseMarketRes.return_code}, " +
                    "return_msg=${kiwoomInvestorTradeCloseMarketRes.return_msg}"
            )
        }

        val items = kiwoomInvestorTradeCloseMarketRes.opaf_invsr_trde ?: emptyList()
        val buyCandidates = extractIntersection(items, sortDesc = true)
        val sellCandidates = extractIntersection(items, sortDesc = false)

        log.debug {
            "BUY 후보(${buyCandidates.size}): " +
                buyCandidates.joinToString(", ") { "${it.stk_nm}(${it.stk_cd})" }
        }
        log.debug {
            "SELL 후보(${sellCandidates.size}): " +
                sellCandidates.joinToString(", ") { "${it.stk_nm}(${it.stk_cd})" }
        }

        val targets = buyCandidates.mapNotNull { c -> c.stk_cd?.let { cd -> c.stk_nm?.let { nm -> Triple(cd, nm, Position.BUY) } } } +
            sellCandidates.mapNotNull { c -> c.stk_cd?.let { cd -> c.stk_nm?.let { nm -> Triple(cd, nm, Position.SELL) } } }

        val fetchFailures = AtomicInteger()
        val processed: List<ProcessedPick> = targets
            .mapConcurrently(RECOMMEND_CONCURRENCY) { (stkCd, stkNm, position) ->
                processCandidate(
                    stkCd, stkNm, position, PICK_WINDOW, riskMap, marketTypeMap,
                    onFetchFailed = { fetchFailures.incrementAndGet() },
                )
            }
            .filterNotNull()

        // 조회 실패와 시그널 미달은 둘 다 null 이라 결과만으로는 구분되지 않아 따로 센다
        check(!exceedsFetchFailureLimit(fetchFailures.get(), targets.size)) {
            "추천 후보 조회 실패 과다 — 실패 ${fetchFailures.get()}건 / 후보 ${targets.size}건"
        }

        stockPickWriter.replace(
            picks = processed.map { it.toCurrentEntity() },
            history = processed.map { it.toHistoryEntity(now) },
            pickDay = now.toLocalDate(),
        )

        val counts = processed.groupingBy { it.type }.eachCount()
        return "후보 BUY ${buyCandidates.size}/SELL ${sellCandidates.size}, 저장 " +
            "STRONG_BUY ${counts["STRONG_BUY"] ?: 0}, BUY ${counts["BUY"] ?: 0}, HOLD ${counts["HOLD"] ?: 0}, " +
            "SELL ${counts["SELL"] ?: 0}, STRONG_SELL ${counts["STRONG_SELL"] ?: 0}" +
            " (52주차단→HOLD ${processed.count { it.high52wBlockedType != null }})"
    }

    private suspend fun processCandidate(
        stkCd: String,
        stkNm: String,
        position: Position,
        window: SignalWindow,
        riskMap: Map<String, RiskFlags> = emptyMap(),
        marketTypeMap: Map<String, String> = emptyMap(),
        holdingMode: Boolean = false,
        prefetched: List<KiwoomStockInvestor>? = null,
        prefetchedDefaultInfo: KiwoomStockDefaultInfoRes? = null,
        prefetchedPriceMetrics: PriceMetrics? = null,
        onFetchFailed: () -> Unit = {},
    ): ProcessedPick? {
        val items = prefetched ?: fetchInvestorSeries(stkCd, "$stkNm($stkCd) $position") ?: run {
            onFetchFailed()
            return null
        }

        if (window.requireFull && items.size < window.total) {
            log.debug { "[$stkNm($stkCd) $position] 거래일 부족 컷 — ${items.size}일 / 필요 ${window.total}일" }
            return null
        }

        val rows = items.take(window.total)
        val penfndValues = rows.map { it.penfnd_etc?.toLongOrNull() ?: 0L }
        val frgnrValues = rows.map { it.frgnr_invsr?.toLongOrNull() ?: 0L }

        if (!evaluateSignal(items, position, window)) {
            log.debug {
                "[$stkNm($stkCd) $position] 시그널 미달 컷 — 연기금 시계열=$penfndValues"
            }
            return null
        }

        val penfndK = computeK(penfndValues, position, window)
        val frgnrBlocked = isForeignerBlocked(items, position, window)
        // 외국인이 추천 반대 방향으로 매매하는 강도(K). 보유평가 3티어(≥3.0/1.5~3.0/<1.5) 판정에 사용.
        val frgnrOppositeK = computeK(frgnrValues, if (position == Position.BUY) Position.SELL else Position.BUY, window)
        // 외국인 같은방향(동조) K — 하드스톱(연기금·외국인 둘 다 강매도) 판정 + 검증 데이터.
        val frgnrSameDirK = computeK(frgnrValues, position, window)
        log.debug {
            "[$stkNm($stkCd) $position] 시그널 통과 — penfndK=${"%.2f".format(penfndK)}, frgnrBlocked=$frgnrBlocked, " +
                "연기금=$penfndValues, 외국인=$frgnrValues"
        }
        val pickPrice = abs(items[0].cur_prc?.toLongOrNull() ?: 0L)

        // ka10001 은 시총(컷 판정)과 52주 고저(가격 지표) 둘 다에 쓰이므로 한 번만 조회해 공유한다.
        val defaultInfo = prefetchedDefaultInfo ?: fetchDefaultInfo(stkCd)
        if (defaultInfo == null) onFetchFailed()
        val marketCap = defaultInfo?.mac?.toLongOrNull()

        if (marketCap == null || marketCap == 0L) {
            log.warn {
                "시총 데이터 누락으로 추천 후보 제외 stkCd=$stkCd, stkNm=$stkNm, position=$position, marketCap=$marketCap"
            }
            return null
        }

        val frgnrSignedRatio = computeForeignerSignedMcapRatio(rows.take(window.recent), marketCap)
        val effectiveRatio = effectiveForeignerRatio(frgnrSignedRatio, position)
        val prior = penfndValues.drop(window.recent)
        val priorTrendRatio = computeDominantStrengthRatio(prior)
        val foreignerAligned = isForeignerDirectionallyAligned(items, position, window)
        val type = classify(penfndK, frgnrBlocked, frgnrOppositeK, effectiveRatio, position, prior, foreignerAligned, holdingMode)
        log.debug {
            "[$stkNm($stkCd) $position] 분류=$type — penfndK=${"%.2f".format(penfndK)} " +
                "(STRONG≥$K_STRONG_OVERRIDE), frgnrSignedRatio=${"%.4f%%".format(frgnrSignedRatio * 100)}, " +
                "effectiveRatio=${"%.4f%%".format(effectiveRatio * 100)} " +
                "(BUY>0, SELL≥${MCAP_RATIO_SELL * 100}%, STRONG≥${MCAP_RATIO_STRONG * 100}%), " +
                "priorTrendRatio=${"%.2f".format(priorTrendRatio)} (STRONG격상≥$TREND_CLARITY_THRESHOLD), " +
                "foreignerAligned=$foreignerAligned, marketCap=${marketCap}억"
        }

        val baseStkCd = stkCd.substringBefore("_")
        val riskFlags = riskMap[baseStkCd] ?: RiskFlags.UNKNOWN
        val priceMetrics = prefetchedPriceMetrics ?: computePriceMetrics(stkCd, defaultInfo)
        val marketType = marketTypeMap[baseStkCd]

        // 추천: 52주 고점 대비 −20%보다 더 빠진 매수 쪽 등급은 HOLD 로 저장(급락장 받침 매수 추격 방지).
        // 외국인 강반대로 이미 HOLD 면 해당 없음. 저장 등급이 HOLD 라 회원 보정 모듈도 다시 올리지 않는다.
        // 보유평가(holdingMode)는 최종 등급에서 따로 동결하므로 여기서 바꾸지 않는다.
        val high52wBlockedType = type.takeIf {
            !holdingMode && (it == "BUY" || it == "STRONG_BUY") && high52wBuyBlocked(priceMetrics.distFromHigh52w)
        }
        val storedType = if (high52wBlockedType != null) "HOLD" else type

        // 백테스트/디버깅용 — 모든 모듈 ON 가정의 trigger 결과 + 매크로 반영 최종 등급.
        // 사용자 응답 로직과 독립적 (사용자 옵션 따라 applyAdjustments 가 별도 재계산).
        val tempPick = StockPick(
            type = type, stkCd = stkCd, stkNm = stkNm,
            marketType = marketType,
            flu5Pct = priceMetrics.flu5Pct,
            ma5 = priceMetrics.ma5,
            ma20 = priceMetrics.ma20,
            maCrossAge = priceMetrics.maCrossAge,
            avg20dVolume = priceMetrics.avg20dVolume,
            todayChangeRate = priceMetrics.todayChangeRate,
            todayVolume = priceMetrics.todayVolume,
            rsi14 = priceMetrics.rsi14,
            rsi14Breakdown70 = priceMetrics.rsi14Breakdown70,
            high52w = priceMetrics.high52w,
            low52w = priceMetrics.low52w,
            distFromHigh52w = priceMetrics.distFromHigh52w,
            distFromLow52w = priceMetrics.distFromLow52w,
            closeAboveMa20 = priceMetrics.closeAboveMa20,
        )
        val backtestMeta = evaluateBacktestMeta(tempPick)

        return ProcessedPick(
            type = storedType,
            high52wBlockedType = high52wBlockedType,
            stkCd = stkCd,
            stkNm = stkNm,
            marketType = marketType,
            penfndK = penfndK,
            frgnrBlocked = frgnrBlocked,
            frgnrK = frgnrOppositeK,
            frgnrSameDirK = frgnrSameDirK,
            frgnrMcapRatio = frgnrSignedRatio,
            priorTrendRatio = priorTrendRatio,
            foreignerAligned = foreignerAligned,
            pickPrice = pickPrice,
            marketCap = marketCap,
            originSide = position.name,
            riskFlags = riskFlags,
            priceMetrics = priceMetrics,
            backtestMeta = backtestMeta,
        )
    }

    private suspend fun fetchDefaultInfo(stkCd: String): KiwoomStockDefaultInfoRes? {
        return try {
            stockClient.stockDefaultInfo(KiwoomDefaultStockInfoReq(stk_cd = stkCd))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "stockDefaultInfo 호출 실패 stkCd=$stkCd" }
            null
        }
    }

    /** ka10081 일봉 시계열(최신일 우선). 실패/응답 오류/빈 응답은 null. */
    private suspend fun fetchDayChartRows(stkCd: String): List<KiwoomStockChartDay>? {
        return try {
            val res = stockChartClient.chartDayList(
                req = KiwoomStockChartDayReq(
                    stk_cd = stkCd,
                    base_dt = DateUtil.today("yyyyMMdd"),
                    upd_stkpc_tp = "1",
                )
            )
            if (res.return_code != 0) null else res.stk_dt_pole_chart_qry
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "가격 지표 계산 실패 stkCd=$stkCd" }
            null
        }
    }

    private suspend fun computePriceMetrics(stkCd: String, defaultInfo: KiwoomStockDefaultInfoRes?): PriceMetrics =
        buildPriceMetrics(fetchDayChartRows(stkCd), defaultInfo, stkCd)

    /** 일봉 + 기본정보로 가격 지표 계산(순수 계산, I/O 없음). */
    private fun buildPriceMetrics(
        rows: List<KiwoomStockChartDay>?,
        defaultInfo: KiwoomStockDefaultInfoRes?,
        stkCd: String,
    ): PriceMetrics {
        return try {
            if (rows == null) return PriceMetrics.UNKNOWN
            val closes = rows.mapNotNull { it.cur_prc?.toLongOrNull() }.map { abs(it) }
            if (closes.isEmpty()) return PriceMetrics.UNKNOWN

            val flu5Pct = if (closes.size >= 5) {
                (closes[0] - closes[4]).toDouble() / closes[4] * 100
            } else null

            val ma5 = if (closes.size >= 5) closes.take(5).map { it.toDouble() }.average() else null
            val ma20 = if (closes.size >= 20) closes.take(20).map { it.toDouble() }.average() else null
            val maCrossAge = computeMaCrossAge(closes)

            // 20일 실현변동성 (인접일 log수익률 std × √252, 연율화) — 변동성 스케일 캡 사이징용.
            val realizedVol = if (closes.size >= 21 && closes.take(21).all { it > 0L }) {
                val logRets = (0 until 20).map { ln(closes[it].toDouble() / closes[it + 1].toDouble()) }
                val mean = logRets.average()
                val variance = logRets.sumOf { (it - mean) * (it - mean) } / logRets.size
                sqrt(variance) * sqrt(252.0)
            } else null

            // VolumePriceModule 평가용 — 종목 당일 등락률 + 당일 거래량 + 20일 평균 거래량
            val todayChangeRate = if (closes.size >= 2 && closes[1] > 0) {
                (closes[0] - closes[1]).toDouble() / closes[1] * 100
            } else null

            val volumes = rows.mapNotNull { it.trde_qty?.toLongOrNull() }.map { abs(it) }
            val todayVolume = volumes.firstOrNull()
            // 20일 평균: 당일(idx 0) 제외하고 직전 20영업일 (idx 1~20)
            val avg20dVolume = if (volumes.size >= 21) {
                volumes.subList(1, 21).average().toLong()
            } else if (volumes.size >= 2) {
                // 데이터 부족 시 가능한 만큼 평균 (당일 제외)
                volumes.subList(1, volumes.size).average().toLong()
            } else null

            // RsiModule 평가용 — 최근 4일치 RSI 14 (오늘 + 어제 + 그제 + 3일 전).
            // Wilder smoothing 정확도 확보를 위해 RSI 한 점당 30일 가격 윈도 사용
            // (14일 초기 평균 + 15회 smoothing 누적으로 안정화).
            val rsiSeries = (0..3).mapNotNull { i ->
                val window = closes.drop(i).take(30)
                if (window.size >= 15) calculateRsi14(window) else null
            }
            val rsi14 = rsiSeries.firstOrNull()
            // 3일 전 RSI ≥ 70 + 최근 3일 모두 < 70 = "70 도달 후 3일 회복 못 함"
            val rsi14Breakdown70 = if (rsiSeries.size >= 4) {
                rsiSeries[3] >= 70.0 && rsiSeries.take(3).all { it < 70.0 }
            } else null

            val today = closes[0]

            val high52w = defaultInfo?._250hgst?.toLongOrNull()?.let { abs(it) }
            val low52w = defaultInfo?._250lwst?.toLongOrNull()?.let { abs(it) }
            val distFromHigh52w = defaultInfo?._250hgst_pric_pre_rt?.toDoubleOrNull()
            val distFromLow52w = defaultInfo?._250lwst_pric_pre_rt?.toDoubleOrNull()
            val closeAboveMa20 = ma20?.let { today.toDouble() > it }

            PriceMetrics(
                flu5Pct = flu5Pct,
                ma5 = ma5,
                ma20 = ma20,
                maCrossAge = maCrossAge,
                realizedVol = realizedVol,
                todayChangeRate = todayChangeRate,
                todayVolume = todayVolume,
                avg20dVolume = avg20dVolume,
                rsi14 = rsi14,
                rsi14Breakdown70 = rsi14Breakdown70,
                high52w = high52w,
                low52w = low52w,
                distFromHigh52w = distFromHigh52w,
                distFromLow52w = distFromLow52w,
                closeAboveMa20 = closeAboveMa20,
            )
        } catch (e: Exception) {
            log.failure(e) { "가격 지표 계산 실패 stkCd=$stkCd" }
            PriceMetrics.UNKNOWN
        }
    }

    /**
     * Wilder smoothing 기반 14일 RSI 계산 (표준).
     *
     * @param closes 종가 리스트. Kiwoom 응답 기준 [당일, 어제, 그제, ...] 순서.
     *               최소 15개 이상 필요 (14일 변화량 = 15개 가격).
     */
    private fun calculateRsi14(closes: List<Long>): Double? {
        if (closes.size < 15) return null
        // [오래된 → 최근] 순으로 정렬해서 시간 순 계산
        val sorted = closes.map { it.toDouble() }.reversed()
        val changes = (1 until sorted.size).map { sorted[it] - sorted[it - 1] }
        val gains = changes.map { if (it > 0) it else 0.0 }
        val losses = changes.map { if (it < 0) -it else 0.0 }

        // 초기 14일 단순 평균
        var avgGain = gains.take(14).average()
        var avgLoss = losses.take(14).average()
        // 15일 이후 Wilder smoothing
        for (i in 14 until changes.size) {
            avgGain = (avgGain * 13 + gains[i]) / 14
            avgLoss = (avgLoss * 13 + losses[i]) / 14
        }

        if (avgLoss == 0.0) return 100.0
        val rs = avgGain / avgLoss
        return 100.0 - (100.0 / (1.0 + rs))
    }

    internal data class PriceMetrics(
        val flu5Pct: Double?,
        val ma5: Double?,
        val ma20: Double?,
        val maCrossAge: Int? = null,
        val realizedVol: Double? = null,
        val todayChangeRate: Double? = null,
        val todayVolume: Long? = null,
        val avg20dVolume: Long? = null,
        val rsi14: Double? = null,
        val rsi14Breakdown70: Boolean? = null,
        val high52w: Long? = null,
        val low52w: Long? = null,
        val distFromHigh52w: Double? = null,
        val distFromLow52w: Double? = null,
        val closeAboveMa20: Boolean? = null,
    ) {
        companion object {
            val UNKNOWN = PriceMetrics(
                flu5Pct = null, ma5 = null, ma20 = null,
            )
        }
    }

    internal fun buildStockMetadataMaps(): Pair<Map<String, RiskFlags>, Map<String, String>> =
        runBlocking { fetchStockMetadataMapsOrEmpty() }

    /** 보유 평가용: 조회 실패 시 빈 맵으로 계속 진행 */
    private suspend fun fetchStockMetadataMapsOrEmpty(): Pair<Map<String, RiskFlags>, Map<String, String>> {
        return try {
            fetchStockMetadataMaps()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "종목 메타데이터 맵 구축 실패 - 빈 맵 반환" }
            emptyMap<String, RiskFlags>() to emptyMap()
        }
    }

    /** 조회 실패는 그대로 던진다. 추천 배치는 실패를 SchedulerLogService 가 1건 기록하도록 넘긴다 */
    private suspend fun fetchStockMetadataMaps(): Pair<Map<String, RiskFlags>, Map<String, String>> {
        val (kospi, kosdaq) = coroutineScope {
            val kospiDeferred = async { stockClient.stockInfoList(StockInfoListReq(mrkt_tp = "0")).list ?: emptyList() }
            val kosdaqDeferred = async { stockClient.stockInfoList(StockInfoListReq(mrkt_tp = "10")).list ?: emptyList() }
            kospiDeferred.await() to kosdaqDeferred.await()
        }
        val combined = kospi + kosdaq
        val riskMap = combined
            .filter { !it.code.isNullOrBlank() }
            .associate { it.code!! to RiskFlags.from(it) }
        val marketTypeMap =
            kospi.filter { !it.code.isNullOrBlank() }.associate { it.code!! to "KOSPI" } +
                kosdaq.filter { !it.code.isNullOrBlank() }.associate { it.code!! to "KOSDAQ" }
        log.debug {
            "종목 메타데이터 맵 구축 완료: kospi=${kospi.size}, kosdaq=${kosdaq.size}, " +
                "riskDistinct=${riskMap.size}, marketTypeDistinct=${marketTypeMap.size}"
        }
        return riskMap to marketTypeMap
    }

    internal data class RiskFlags(
        val isManaged: Boolean?,
        val isDelisting: Boolean?,
        val isOverheated: Boolean?,
        val isInvestmentRisk: Boolean?,
        val isInvestmentWarning: Boolean?,
        val isInvestorAlert: Boolean?,
        val isTradingHalted: Boolean?,
    ) {
        companion object {
            val UNKNOWN = RiskFlags(null, null, null, null, null, null, null)

            fun from(item: StockInfoList): RiskFlags {
                val stateValues = (item.state ?: "").split("|").map { it.trim() }
                val ow = item.orderWarning
                return RiskFlags(
                    isManaged = stateValues.contains("관리종목"),
                    isDelisting = ow == "2",
                    isOverheated = ow == "3",
                    isInvestmentRisk = ow == "4",
                    isInvestmentWarning = ow == "5",
                    isInvestorAlert = item.auditInfo == "투자주의환기종목",
                    isTradingHalted = item.auditInfo == "거래정지",
                )
            }
        }
    }

    /**
     * prior 기간 매수/매도 강도 비율 — 한 방향이 전체 강도의 몇 %를 차지하는지.
     *
     * 횡보 판정 (`< TREND_CLARITY_THRESHOLD`)에 사용. 일수가 아닌 **강도** 기반이라
     * 5일×+5000 + 5일×-500 같은 "일수 비등하지만 강도 한쪽 압도적" 케이스를
     * 추세 명확으로 인정 (false positive 방지).
     */
    internal fun computeDominantStrengthRatio(values: List<Long>): Double {
        val buyTotal = values.filter { it > 0 }.sumOf { it.toDouble() }
        val sellTotal = abs(values.filter { it < 0 }.sumOf { it.toDouble() })
        val total = buyTotal + sellTotal
        if (total == 0.0) return 0.5  // 데이터 없음 = 중립
        return maxOf(buyTotal, sellTotal) / total
    }

    /**
     * 외국인 방향성 동조 검사 — "외국인이 판정 기간 동안 추천 방향과 대체로 같은 방향으로 매매했는가"
     *
     * 시총 비중 임계 미달 종목(예: 두산 같은 시총 큰 지주사)을 구제하기 위한 보조 룰.
     * 외국인 거래량은 작아도 prior 추세가 명확(≥ 70%)하고 recent 도 그 방향 유지면
     * "조용한 매도/매수 추세" 시그널로 인정. (recent/prior 일수는 [SignalWindow])
     *
     * 3가지 조건 모두 충족 시 true:
     *   ① 외국인 prior magnitude ratio ≥ 70% (한 방향 일관)
     *   ② 외국인 prior sum 방향 = 추천 방향
     *   ③ 외국인 recent sum 방향 = 추천 방향
     */
    internal fun isForeignerDirectionallyAligned(
        items: List<KiwoomStockInvestor>,
        position: Position,
        window: SignalWindow,
    ): Boolean {
        val frgnr = items.take(window.total).map { it.frgnr_invsr?.toLongOrNull() ?: 0L }
        if (frgnr.size <= window.recent) return false
        val recent = frgnr.take(window.recent)
        val prior = frgnr.drop(window.recent)

        // 조건 ①: prior 추세 명확 (B' 와 동일 임계 재사용)
        val priorRatio = computeDominantStrengthRatio(prior)
        if (priorRatio < TREND_CLARITY_THRESHOLD) return false

        // 조건 ②③: prior + recent 둘 다 추천 방향 일치
        val priorSum = prior.sum()
        val recentSum = recent.sum()
        return when (position) {
            Position.SELL -> priorSum < 0 && recentSum < 0
            Position.BUY -> priorSum > 0 && recentSum > 0
        }
    }

    /**
     * 분류 규칙 우선순위:
     * 1. 외국인 BLOCK → **강반대(K≥3.0) HOLD / 중간반대(1.5~3.0) 방향 유지** (추천·매매 공통 방향)
     * 2. STRONG 격상 (연기금 K ≥ 3.0 또는 외국인 시총 비중 ≥ 0.1%) + prior 추세 명확(B' ≥ 70%) → STRONG
     * 3. 외국인이 일반 기준 충족 → BUY(최근 합계가 순매수) / SELL(시총의 0.05% 이상 순매도)
     * 4. **(옵션 B)** 외국인 방향성 동조 (판정 기간 추세 일관) → BUY/SELL ← 시총 비중 미달 구제 (주로 매도)
     * 5. 그 외 → HOLD
     *
     * BLOCK 처리 — 추천·매매 **방향(direction) 일치**: 외국인 강반대(K≥3.0)면 HOLD(방향 동결),
     * 중간반대(1.5~3.0)면 preBlockType(신호 방향) 유지. 매매는 여기에 더해 부분비중(10%)·하드스톱을
     * [evaluateHoldingGrade] 가 부여한다 (추천=방향 / 매매=방향+규모). holdingMode=true 는 BLOCK 시
     * preBlockType 을 그대로 둬서 evaluateHoldingGrade 가 3티어(동결/부분/전량)를 재결정하게 한다.
     *
     * @param frgnrOppositeK 외국인 추천 반대 방향 K. 강반대(≥3.0) 판정용 (매매 freeze 와 동일 지표·임계).
     * @param foreignerAligned [isForeignerDirectionallyAligned] 결과. 호출부에서 미리 계산해서 전달.
     * @param holdingMode true=BLOCK 시 preBlockType 유지(3티어는 호출부) + 매도 K≥[K_TREND_OVERRIDE] 시 B′ 무시 STRONG_SELL.
     *                    false(추천)=강반대 HOLD/중간반대 방향 유지, 폭발 오버라이드 미적용.
     */
    internal fun classify(
        penfndK: Double,
        frgnrBlocked: Boolean,
        frgnrOppositeK: Double,
        foreignerEffectiveRatio: Double,
        position: Position,
        prior: List<Long>,
        foreignerAligned: Boolean = false,
        holdingMode: Boolean = false,
    ): String {
        val sideName = position.name
        val priorTrendUnclear = computeDominantStrengthRatio(prior) < TREND_CLARITY_THRESHOLD

        // BLOCK 아닐 때의 분류 (BLOCK 격하 매핑에도 재사용)
        val preBlockType = when {
            // 보유평가 매도 한정: 폭발 강도(K≥5.0)는 B′ 미달이어도 STRONG_SELL.
            holdingMode && position == Position.SELL && penfndK >= K_TREND_OVERRIDE -> "STRONG_$sideName"
            penfndK >= K_STRONG_OVERRIDE && !priorTrendUnclear -> "STRONG_$sideName"
            foreignerEffectiveRatio >= MCAP_RATIO_STRONG && !priorTrendUnclear -> "STRONG_$sideName"
            meetsForeignerBar(foreignerEffectiveRatio, isBuy = position == Position.BUY) -> sideName
            foreignerAligned -> sideName  // 옵션 B: 시총 비중 미달이지만 외국인 일관 추세
            else -> "HOLD"
        }

        if (!frgnrBlocked) return preBlockType
        if (holdingMode) return preBlockType   // 매매: 방향 유지, 3티어(동결/부분/전량)는 evaluateHoldingGrade
        // 추천도 매매와 방향 일치: 외국인 강반대(K≥3.0) → HOLD(방향 동결), 중간반대(1.5~3.0) → 방향 유지.
        return if (frgnrOppositeK >= K_FOREIGNER_STRONG) "HOLD" else preBlockType
    }

    /** ka10059 종목별 투자자 시계열 요청 — 파라미터는 추천·보유평가 공통(수량 / 순매수 / 단주). 실패는 예외로 올린다. */
    private suspend fun requestInvestorSeries(stkCd: String): KiwoomStockInvestorRes =
        stockClient.stockInvestor(
            req = KiwoomStockInvestorReq(
                dt = DateUtil.today("yyyyMMdd"),
                stk_cd = stkCd,
                amt_qty_tp = "2",
                trde_tp = "0",
                unit_tp = "1"
            )
        )

    /** 추천용 ka10059 시계열 조회 (최신일 우선 정렬). 실패/빈 응답은 null — 호출부가 컷 처리. */
    private suspend fun fetchInvestorSeries(stkCd: String, logTag: String): List<KiwoomStockInvestor>? {
        val investorRes = try {
            requestInvestorSeries(stkCd)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.failure(e) { "stockInvestor 호출 실패 stkCd=$stkCd ($logTag)" }
            return null
        }
        if (investorRes.return_code != 0) {
            log.debug { "[$logTag] return_code=${investorRes.return_code} 컷" }
            return null
        }
        return investorRes.stk_invsr_orgn ?: run {
            log.debug { "[$logTag] stk_invsr_orgn null 컷" }
            null
        }
    }

    /**
     * 수급 판정 기간 — 최근 [recent]거래일과 그 앞 [prior]거래일.
     * [requireFull] 이 true 면 두 기간의 거래일이 다 쌓이지 않은 종목(신규 상장)은 판정하지 않는다.
     */
    internal data class SignalWindow(val recent: Int, val prior: Int, val requireFull: Boolean = false) {
        val total: Int get() = recent + prior
    }

    /** 보유평가 수급 지속 판정 결과 — 양방향 반전 K 미달 종목에만 적용. */
    internal data class FlowEval(
        val verdict: FlowVerdict,
        val days: Int,              // 매집 창 일수 (진입 이후, 최대 BASE_WINDOW.prior)
        val windowSum: Long,        // 매집 창 순매수 금액 합 (원)
        val windowAvg: Double,      // 매집 창 일평균 순매수 금액 (원)
        val todayAmt: Long,         // 창 첫 행(평가일) 순매수 금액 (원)
        val entryPace: Double?,     // 진입 신호 2일 일평균 순매수 금액 (원). 산출 불가 시 null
        val paceRatio: Double?,     // 매집 배율 = windowAvg / entryPace
        val signalSum: Double?,     // 진입 신호 2일 순매수 총량 (원)
        val cumSinceEntry: Long,    // 진입 이후 전체 누적 순매수 (원)
        val distRatio: Double?,     // 분배 배율 = −cumSinceEntry / signalSum (되판 비율)
    )

    internal enum class FlowVerdict {
        STRONG_BUY, BUY, SELL, STRONG_SELL,
        HOLD_TODAY_SELL, HOLD_BELOW_PACE, HOLD_NOT_ACCUM, HOLD_STALE, HOLD_NO_BASELINE
    }

    /**
     * 수급 지속 판정 — 반전 K 로는 보이지 않는 "진입 후 같은 방향의 지속"을 같은 시계열에서 읽는다.
     *
     * K 는 직전 10일이 반대 방향일 때만 정의되는 전환 지표라, 연기금이 같은 방향으로 계속 사면(팔면)
     * 직전 10일 평균의 부호가 바뀌는 순간 K=0 → 양방향 컷 → HOLD 가 된다. 매집 지속 구간의 보유 종목이
     * 시장 대비 +9~16%/20일, 분배 지속 구간이 −18.7%/10일(2026-08 실측)이므로 진입 이후 데이터로 별도 판정한다.
     * 두 판정의 기준값은 모두 **진입 신호 그 자체**(신호 2일의 연기금 매수) — "들어온 이유가 아직 참인가"를
     * 논제 자신으로 검증하므로 외부 임계값이 없다. 반전 K 가 한쪽이라도 통과하면 이 판정은 돌지 않는다
     * (전환은 K 의 영역, 지속은 이 판정의 영역 — 서로의 사각지대를 나눠 가진다).
     *
     * 분배(SELL, 선행 판정): 진입 이후 **누적** 순매도 ÷ 신호 2일 매수 총량 ≥ 1 → SELL, ≥ 2 → STRONG_SELL.
     *   "들어올 때 산 만큼 되팔았다 = 진입 근거 소거". 누적이므로 대량 매집 뒤의 소폭 매도는 걸리지 않는다
     *   (아직 순매집 상태). 실례: POSCO홀딩스 12일 −689억 — 기존 로직은 매일 HOLD, 이 판정은 2.7배로 STRONG_SELL.
     * 매집(BUY): 창(진입 이후 최근 10일) 순매수 합 > 0 / 평가일 순매수 ≥ 0 (파는 날엔 안 산다) /
     *   창 일평균 ÷ 신호 2일 일평균 ≥ 1 → BUY, ≥ 2 → STRONG_BUY. "들어올 때 속도가 유지되는 의미 있는 매집".
     *   소액 매수(진입 속도 미달)는 HOLD. 매수는 속도(지금 살아 있나), 매도는 총량(되돌아갔나) — 질문이 달라 측정값이 다르다.
     * - 등급 단계(1배/2배)는 양방향 대칭. 매수 신중/매도 빠름의 비대칭은 트랜치 사이클 층에만 둔다.
     * - 금액 = 부호 있는 수량 × abs(현재가) — [computeForeignerSignedMcapRatio] 와 같은 산식.
     * - 첫 행이 평가일이 아니면(응답 지연) HOLD_STALE. entryDate 없거나 신호 매수 총량 ≤ 0 이면 HOLD_NO_BASELINE.
     *
     * @param items ka10059 시계열 (최신일 우선). 누적은 이 시계열 범위(~100 거래일) 안에서 계산된다.
     * @param entryDate 체결 이력상 순보유량 0→양수 최근 시점 (재진입 대응)
     * @param evalDate 평가일 (휴일이면 직전 거래일)
     */
    internal fun evaluateFlow(
        items: List<KiwoomStockInvestor>,
        entryDate: LocalDate?,
        evalDate: LocalDate,
    ): FlowEval? {
        fun amountOf(r: KiwoomStockInvestor): Long =
            (r.penfnd_etc?.toLongOrNull() ?: 0L) * abs(r.cur_prc?.toLongOrNull() ?: 0L)

        val entry8 = entryDate?.format(DateTimeFormatter.BASIC_ISO_DATE)
        val eval8 = evalDate.format(DateTimeFormatter.BASIC_ISO_DATE)
        val dated = items.filter { !it.dt.isNullOrBlank() }
        if (dated.isEmpty()) return null

        val sinceEntry = if (entry8 != null) dated.filter { it.dt!! >= entry8 } else dated
        val window = sinceEntry.take(BASE_WINDOW.prior)
        if (window.isEmpty()) return null
        val amounts = window.map(::amountOf)
        val sum = amounts.sum()
        val avg = sum.toDouble() / amounts.size
        val today = amounts.first()
        val cum = sinceEntry.sumOf(::amountOf)

        // 추천은 5일 신호지만 보유평가는 2/10 을 유지하므로 진입 신호도 진입 직전 2일로 잰다(재현도 같은 방식)
        val signalRows = entry8?.let { e -> dated.filter { it.dt!! < e }.take(BASE_WINDOW.recent) }
            ?.takeIf { it.size == BASE_WINDOW.recent }
        val signalSum = signalRows?.sumOf(::amountOf)?.toDouble()
        val entryPace = signalSum?.let { it / BASE_WINDOW.recent }
        val paceRatio = entryPace?.takeIf { it > 0 }?.let { avg / it }
        val distRatio = signalSum?.takeIf { it > 0 }?.let { -cum / it }

        val verdict = when {
            window.first().dt != eval8 -> FlowVerdict.HOLD_STALE
            signalSum == null || signalSum <= 0 -> FlowVerdict.HOLD_NO_BASELINE
            distRatio!! >= 2.0 -> FlowVerdict.STRONG_SELL
            distRatio >= 1.0 -> FlowVerdict.SELL
            sum <= 0L -> FlowVerdict.HOLD_NOT_ACCUM
            today < 0L -> FlowVerdict.HOLD_TODAY_SELL
            paceRatio!! < 1.0 -> FlowVerdict.HOLD_BELOW_PACE
            paceRatio >= 2.0 -> FlowVerdict.STRONG_BUY
            else -> FlowVerdict.BUY
        }
        return FlowEval(verdict, window.size, sum, avg, today, entryPace, paceRatio, signalSum, cum, distRatio)
    }

    /**
     * 연기금 K값 계산 (평균/평균 비교).
     * BUY: recent 일평균 매수 / prior 일평균 매도
     * SELL: recent 일평균 매도 / prior 일평균 매수
     * 의미: K = "매수 강도가 매도 강도의 K배" (또는 그 반대).
     */
    internal fun computeK(values: List<Long>, position: Position, window: SignalWindow): Double {
        if (values.size <= window.recent) return 0.0
        val recent = values.take(window.recent)
        val prior = values.drop(window.recent)
        val priorAvg = prior.sum().toDouble() / prior.size
        val recentAvg = recent.sum().toDouble() / recent.size
        return when (position) {
            Position.BUY -> if (priorAvg < 0) recentAvg / -priorAvg else 0.0
            Position.SELL -> if (priorAvg > 0) -recentAvg / priorAvg else 0.0
        }
    }

    /**
     * recent 기간 외국인 순매수 금액(원) ÷ 시가총액(원).
     *
     * 키움 ka10001의 mac 필드는 **억원 단위**라 원으로 환산해서 분모로 사용.
     * 결과 부호: 양수=매수 방향, 음수=매도 방향.
     */
    private fun computeForeignerSignedMcapRatio(
        recent: List<KiwoomStockInvestor>,
        marketCap: Long,
    ): Double {
        if (marketCap <= 0L) return 0.0
        val signedAmount = recent.sumOf {
            val qty = it.frgnr_invsr?.toLongOrNull() ?: 0L
            val price = abs(it.cur_prc?.toLongOrNull() ?: 0L)
            qty * price
        }
        val marketCapWon = marketCap * MARKET_CAP_UNIT_WON
        return signedAmount.toDouble() / marketCapWon
    }

    /** 분류용 effective ratio: 추천 방향과 같은 부호일 때 절대값, 반대 부호면 0. */
    private fun effectiveForeignerRatio(signedRatio: Double, position: Position): Double = when (position) {
        Position.BUY -> if (signedRatio > 0) signedRatio else 0.0
        Position.SELL -> if (signedRatio < 0) -signedRatio else 0.0
    }

    private data class ProcessedPick(
        val type: String,
        val high52wBlockedType: String? = null, // 52주 차단으로 HOLD 저장되기 전 등급 (추천만, 보유평가는 null)
        val stkCd: String,
        val stkNm: String,
        val marketType: String?,
        val penfndK: Double,
        val frgnrBlocked: Boolean,
        val frgnrK: Double,             // 외국인 추천 반대 방향 K (보유평가 3티어 판정용)
        val frgnrSameDirK: Double,      // 외국인 추천 같은방향(동조) K (하드스톱 판정/검증용)
        val frgnrMcapRatio: Double?,
        val priorTrendRatio: Double,    // B′ 연기금 prior 추세 명확성 비율 (STRONG 격상 게이트)
        val foreignerAligned: Boolean,  // 옵션B: 외국인 판정 기간 추세 동조
        val pickPrice: Long,
        val marketCap: Long?,
        val originSide: String,
        val riskFlags: RiskFlags,
        val priceMetrics: PriceMetrics,
        val backtestMeta: BacktestMeta,
    ) {
        fun toCurrentEntity(): StockPick = StockPick(
            type = type,
            high52wBlockedType = high52wBlockedType,
            stkCd = stkCd,
            stkNm = stkNm,
            marketType = marketType,
            penfndK = penfndK,
            frgnrBlocked = frgnrBlocked,
            frgnrMcapRatio = frgnrMcapRatio,
            frgnrOppositeK = frgnrK,
            priorTrendRatio = priorTrendRatio,
            foreignerAligned = foreignerAligned,
            realizedVol = priceMetrics.realizedVol,
            originSide = originSide,
            isManaged = riskFlags.isManaged,
            isDelisting = riskFlags.isDelisting,
            isOverheated = riskFlags.isOverheated,
            isInvestmentRisk = riskFlags.isInvestmentRisk,
            isInvestmentWarning = riskFlags.isInvestmentWarning,
            isInvestorAlert = riskFlags.isInvestorAlert,
            isTradingHalted = riskFlags.isTradingHalted,
            flu5Pct = priceMetrics.flu5Pct,
            ma5 = priceMetrics.ma5,
            ma20 = priceMetrics.ma20,
            maCrossAge = priceMetrics.maCrossAge,
            avg20dVolume = priceMetrics.avg20dVolume,
            todayChangeRate = priceMetrics.todayChangeRate,
            todayVolume = priceMetrics.todayVolume,
            rsi14 = priceMetrics.rsi14,
            rsi14Breakdown70 = priceMetrics.rsi14Breakdown70,
            high52w = priceMetrics.high52w,
            low52w = priceMetrics.low52w,
            distFromHigh52w = priceMetrics.distFromHigh52w,
            distFromLow52w = priceMetrics.distFromLow52w,
            closeAboveMa20 = priceMetrics.closeAboveMa20,
            pvTrigger = backtestMeta.pvTrigger,
            maTrigger = backtestMeta.maTrigger,
            vpTrigger = backtestMeta.vpTrigger,
            rsiTrigger = backtestMeta.rsiTrigger,
            hl52wTrigger = backtestMeta.hl52wTrigger,
            breakoutTrigger = backtestMeta.breakoutTrigger,
        )

        fun toHistoryEntity(pickDate: LocalDateTime): StockPickHistory = StockPickHistory(
            type = type,
            high52wBlockedType = high52wBlockedType,
            stkCd = stkCd,
            stkNm = stkNm,
            marketType = marketType,
            penfndK = penfndK,
            frgnrBlocked = frgnrBlocked,
            frgnrMcapRatio = frgnrMcapRatio,
            frgnrSameDirK = frgnrSameDirK,
            frgnrOppositeK = frgnrK,
            priorTrendRatio = priorTrendRatio,
            foreignerAligned = foreignerAligned,
            realizedVol = priceMetrics.realizedVol,
            pickPrice = pickPrice,
            marketCap = marketCap,
            originSide = originSide,
            isManaged = riskFlags.isManaged,
            isDelisting = riskFlags.isDelisting,
            isOverheated = riskFlags.isOverheated,
            isInvestmentRisk = riskFlags.isInvestmentRisk,
            isInvestmentWarning = riskFlags.isInvestmentWarning,
            isInvestorAlert = riskFlags.isInvestorAlert,
            isTradingHalted = riskFlags.isTradingHalted,
            flu5Pct = priceMetrics.flu5Pct,
            ma5 = priceMetrics.ma5,
            ma20 = priceMetrics.ma20,
            maCrossAge = priceMetrics.maCrossAge,
            avg20dVolume = priceMetrics.avg20dVolume,
            todayChangeRate = priceMetrics.todayChangeRate,
            todayVolume = priceMetrics.todayVolume,
            rsi14 = priceMetrics.rsi14,
            rsi14Breakdown70 = priceMetrics.rsi14Breakdown70,
            high52w = priceMetrics.high52w,
            low52w = priceMetrics.low52w,
            distFromHigh52w = priceMetrics.distFromHigh52w,
            distFromLow52w = priceMetrics.distFromLow52w,
            closeAboveMa20 = priceMetrics.closeAboveMa20,
            pvTrigger = backtestMeta.pvTrigger,
            maTrigger = backtestMeta.maTrigger,
            vpTrigger = backtestMeta.vpTrigger,
            rsiTrigger = backtestMeta.rsiTrigger,
            hl52wTrigger = backtestMeta.hl52wTrigger,
            breakoutTrigger = backtestMeta.breakoutTrigger,
            pickDate = pickDate,
        )
    }

    /**
     * 백테스트/디버깅용 메타데이터 — 후행지표 모듈의 trigger 결과만.
     *
     * 22:00 스케줄러가 모든 **후행** 모듈 ON 가정으로 1회 계산해 영속.
     * 사용자 응답 로직 [applyAdjustments] 와 독립.
     *
     * **매크로(동행지표)는 의도적으로 제외**:
     *  - 매크로 = 사용 시점의 시장 상황 반영이 본질
     *  - 22시 시점에 적용해 저장하면 시간 lag (T일 마감 매크로 → T+1일 매수)
     *  - 동행지표가 후행지표로 변질 → 백테스트 가정 부정확
     *  - 운영 시 [applyAdjustments] 가 실시간 매크로 적용 (DB 저장 X)
     *  - 매크로 환경 영향은 확정 지수 데이터(index_investor_daily: flu_rt/수급 → AdminRecommendMonitoringService.listMarketSnapshots) 분해로 측정
     */
    private data class BacktestMeta(
        val pvTrigger: String?,
        val maTrigger: String?,
        val vpTrigger: String?,
        val rsiTrigger: String?,
        val hl52wTrigger: String?,
        val breakoutTrigger: String?,
    )

    private fun extractIntersection(
        items: List<KiwoomInvestorTradeCloseMarketItemList>,
        sortDesc: Boolean
    ): List<KiwoomInvestorTradeCloseMarketItemList> {
        val frgnrSorted = if (sortDesc) {
            items.sortedByDescending { it.frgnr_invsr?.toLongOrNull() ?: 0L }
        } else {
            items.sortedBy { it.frgnr_invsr?.toLongOrNull() ?: 0L }
        }
        val penfndSorted = if (sortDesc) {
            items.sortedByDescending { it.penfnd_etc?.toLongOrNull() ?: 0L }
        } else {
            items.sortedBy { it.penfnd_etc?.toLongOrNull() ?: 0L }
        }

        val frgnrTopCodes = frgnrSorted.take(TOP_N).mapNotNull { it.stk_cd }.toSet()
        return penfndSorted.take(TOP_N).filter { it.stk_cd in frgnrTopCodes }
    }

    /**
     * 연기금 [position] 시그널(K_SIGNAL + 부호 일관성) 만족 여부.
     * 외국인 BLOCK 검사는 별도 단계에서 수행 (분류 시 BLOCK이면 HOLD로 분류).
     *
     * 부호 일관성은 **매수(BUY) 방향에만** 요구한다(비대칭).
     * - BUY(신규 진입·보유 추가매수): 익스포저 증가 → 단발 오진입 시 실손실 → recent 전체 부호 일관성 유지(노이즈 차단).
     * - SELL(추천 매도리포트·보유 청산): 익스포저 감소 → 오진 시 기회비용뿐 → 일관성 면제로 빠른 청산 허용.
     *   (강도 게이트 K_SIGNAL 은 양방향 그대로 유지 → 약한 신호는 여전히 컷)
     *
     */
    internal fun evaluateSignal(
        items: List<KiwoomStockInvestor>,
        position: Position,
        window: SignalWindow,
    ): Boolean {
        val penfnd = items.take(window.total).map { it.penfnd_etc?.toLongOrNull() ?: 0L }
        return evaluateColumn(
            penfnd, position, K_SIGNAL,
            requireSignConsistency = (position == Position.BUY),
            window = window,
        )
    }

    /**
     * 외국인이 추천 방향과 반대로 강한 시그널(K_BLOCK + 부호 일관성)이면 차단.
     *
     */
    internal fun isForeignerBlocked(
        items: List<KiwoomStockInvestor>,
        position: Position,
        window: SignalWindow,
    ): Boolean {
        val frgnr = items.take(window.total).map { it.frgnr_invsr?.toLongOrNull() ?: 0L }
        val opposite = if (position == Position.BUY) Position.SELL else Position.BUY
        return evaluateColumn(frgnr, opposite, K_BLOCK, requireSignConsistency = true, window = window)
    }

    /**
     * 평균/평균 비교 식. K = "매수 강도가 매도 강도의 K배" (또는 매도 강도가 매수의 K배).
     *
     * 인덱스 구조 (최신일 우선):
     * - 앞 [SignalWindow.recent]개 = recent (당일부터)
     * - 그 뒤 = prior
     *
     * BUY: prior 누적 순매도 + recent 누적 순매수가 일평균 매도분의 [k]배 이상
     * SELL: prior 누적 순매수 + recent 누적 순매도가 일평균 매수분의 [k]배 이상
     * [requireSignConsistency]가 true면 recent 에 반대 방향인 날이 없어야 함 (단발 노이즈 컷).
     */
    internal fun evaluateColumn(
        values: List<Long>,
        position: Position,
        k: Double,
        requireSignConsistency: Boolean,
        window: SignalWindow,
    ): Boolean {
        if (values.size <= window.recent) return false

        val recent = values.take(window.recent)
        val prior = values.drop(window.recent)

        // signed sum: 양수면 매수 우세, 음수면 매도 우세
        val priorNetBuy = prior.sum()
        val recentNetBuy = recent.sum()

        return when (position) {
            Position.BUY -> {
                if (priorNetBuy >= 0 || recentNetBuy <= 0) return false
                if (requireSignConsistency && recent.any { it < 0 }) return false
                val priorAvgSell = -priorNetBuy.toDouble() / prior.size  // prior 일평균 매도 (양수)
                val recentAvgBuy = recentNetBuy.toDouble() / recent.size // recent 일평균 매수 (양수)
                recentAvgBuy >= priorAvgSell * k
            }
            Position.SELL -> {
                if (priorNetBuy <= 0 || recentNetBuy >= 0) return false
                if (requireSignConsistency && recent.any { it > 0 }) return false
                val priorAvgBuy = priorNetBuy.toDouble() / prior.size      // prior 일평균 매수 (양수)
                val recentAvgSell = -recentNetBuy.toDouble() / recent.size // recent 일평균 매도 (양수)
                recentAvgSell >= priorAvgBuy * k
            }
        }
    }

    companion object {
        private const val TOP_N = 100
        /** 추천 배치 실행 시각(시) — SchedulerCron.RECOMMEND */
        private const val RECOMMEND_HOUR = 22
        /** 후보/종목 단위 동시 처리 상한 — TR 간격은 제한기가 보장하므로 큐를 채울 만큼만 */
        private const val RECOMMEND_CONCURRENCY = 8
        /** 후보 조회 실패가 이 비율을 넘으면 추천을 저장하지 않고 배치를 실패 처리 */
        private const val MAX_FETCH_FAILURE_RATIO = 0.2

        internal fun exceedsFetchFailureLimit(failed: Int, total: Int): Boolean =
            total > 0 && failed.toDouble() / total > MAX_FETCH_FAILURE_RATIO

        /** 보유평가(추가 매수·매도)의 판정 기간 */
        internal val BASE_WINDOW = SignalWindow(recent = 2, prior = 10)
        /**
         * 추천(매수·매도)의 판정 기간 — 추천 생성과 사유 문장이 함께 쓴다. 신규 상장은 기간을 다 채운 뒤부터.
         * 20년 재현에서 매수는 2/10 보다 낙폭이 크게 작았고, 매도는 이후 주가가 비슷한 종목보다 더 오르는 오류가 조금 줄었다.
         */
        internal val PICK_WINDOW = SignalWindow(recent = 5, prior = 20, requireFull = true)

        private const val K_SIGNAL = 1.5          // 연기금 시그널 통과 임계 (평균/평균)
        private const val K_BLOCK = 1.5           // 외국인 차단 임계 (평균/평균)
        private const val K_STRONG_OVERRIDE = 3.0 // 연기금 STRONG 격상 임계 (평균/평균)
        private const val K_FOREIGNER_STRONG = 3.0  // 외국인 강한 반대 임계 — 보유평가 BLOCK 시 HOLD 동결
        private const val K_TREND_OVERRIDE = 5.0  // 보유평가 매도 한정: B′ 미달이어도 STRONG_SELL 강제하는 폭발 임계 (평균/평균)
        private const val BLOCK_PARTIAL_FACTOR = 0.5 // 외국인 중간반대(1.5~3.0) 시 변동성 캡에 곱하는 배수(절반)
        /** 매수 차단선 — 52주 고점 대비 이보다 더 빠진 종목은 연기금 신호가 있어도 추천은 HOLD 저장, 보유평가는 HOLD 동결(급락장 받침 매수 추격 방지) */
        private const val HIGH52W_BUY_BLOCK_PCT = -20.0
        /** 보유평가 사유 라벨 — 52주 차단으로 매수 등급을 중립으로 동결 */
        internal const val TIER_HIGH52W_BLOCK = "HIGH52W_BLOCK"

        /** 52주 고점 대비 하락률(%)이 차단선보다 더 빠졌는지. 값이 없으면 판단하지 않는다(차단 안 함), −20.00% 는 허용 */
        internal fun high52wBuyBlocked(distFromHigh52w: Double?): Boolean =
            distFromHigh52w != null && distFromHigh52w < HIGH52W_BUY_BLOCK_PCT
        private const val TREND_CLARITY_THRESHOLD = 0.7 // prior 강도 비율 임계 (미만이면 STRONG 격하)
        private const val MCAP_RATIO_SELL = 0.0005   // 0.05% — 일반 매도의 외국인 순매도 규모 기준 (일반 매수는 규모를 보지 않음)
        private const val MCAP_RATIO_STRONG = 0.001  // 0.1%

        /**
         * 외국인 매매가 일반 등급 기준을 채웠는지 — 추천·보유평가, 등급과 사유 문장이 함께 쓴다.
         * 매수는 최근 기간 합계가 순매수이기만 하면 되고, 매도는 시총의 0.05% 이상 팔아야 한다.
         * (20년 재현: 매수 쪽만 낮추면 수익이 늘었지만 보유 매도까지 낮추면 오를 종목을 일찍 팔아 줄었다)
         *
         * @param ratio 추천 방향이면 양수인 외국인 시총 비중
         */
        private fun meetsForeignerBar(ratio: Double, isBuy: Boolean): Boolean =
            if (isBuy) ratio > 0 else ratio >= MCAP_RATIO_SELL
        private const val MARKET_CAP_UNIT_WON = 100_000_000L  // 키움 ka10001 mac 필드: 억원 단위
        private const val KIWOOM_BROKER_NAME = "키움증권"
        private const val STREAK_LOOKBACK_DAYS = 45L      // history / 운영 사이클 조회 기간
        private const val INTEGRATED_SUFFIX = "_AL"       // 추천 이력의 종목 코드에 붙은 통합 시장 접미사
        // 보정 지표 판정 기준이 지금과 같아진 날(MA 사건화·절대 기준 전환). 이전 이력은 차트에 수급 등급만 보여 준다
        private val GRADE_MODULE_SINCE: LocalDate = LocalDate.of(2026, 8, 24)

        // ── Stage1 절대 방향 사다리 + 점수제 ──────────────────────────────────
        // 추천·매매 공통. STRONG_SELL(0) ─ SELL(1) ─ HOLD(2) ─ BUY(3) ─ STRONG_BUY(4).
        private val GRADE_LADDER = listOf("STRONG_SELL", "SELL", "HOLD", "BUY", "STRONG_BUY")
        private const val UP_MARGIN = 2     // 매수쪽(+1) 이동 임계 (매수 신중) — 백테스트로 확정 예정
        private const val DOWN_MARGIN = 1   // 매도쪽(-1) 이동 임계 (매도 빠르게) — 백테스트로 확정 예정

        /**
         * Stage 1 — 절대 방향 한 줄 사다리 점수제 보정 (순수 함수, 테스트 대상). 추천·매매 공통.
         *
         * 사다리: STRONG_SELL(0) ~ SELL(1) ~ HOLD(2) ~ BUY(3) ~ STRONG_BUY(4).
         * 각 모듈을 **절대 기준**으로 읽어 매수쪽(bull)/매도쪽(bear) 표를 집계한다(bullVote/bearVote).
         *   net = bull - bear
         *   net >= UP_MARGIN(2)   -> 매수쪽 +1칸 (매수 신중)
         *   net <= -DOWN_MARGIN(1) -> 매도쪽 -1칸 (매도 빠르게)
         *   그 외 -> 유지
         * 이동 후 loIdx~hiIdx 로 클램프(한 사이클 1칸).
         *   - 추천: 진영 내(매수픽 HOLD~STRONG_BUY, 매도픽 STRONG_SELL~HOLD) -> 방향 못 넘음.
         *   - 매매: 전체 0~4 -> HOLD 가 반대 진영까지 넘어감(절대 투표가 방향 결정 -> originSide 불필요).
         *
         * activeModules 빈 리스트 / 시작 등급이 사다리 밖이면 원본 유지.
         * 추천의 HOLD 는 호출 전([applyAdjustments])에서 early-return.
         */
        internal fun resolveStage1Line(
            pick: StockPick,
            activeModules: List<AdjustmentModule>,
            loIdx: Int,
            hiIdx: Int,
        ): String {
            val start = GRADE_LADDER.indexOf(pick.type)
            if (start < 0 || activeModules.isEmpty()) return pick.type

            val bull = activeModules.count { bullVote(it, pick) }
            val bear = activeModules.count { bearVote(it, pick) }
            return applyTally(start, bull, bear, loIdx, hiIdx)
        }

        /**
         * 매수쪽(상향) 절대 신호 — 모듈 코드 미변경, 기존 메서드에서 추출.
         * 골든크로스/상승+거래량/저점반등/신고가/RSI<50/급등 등. (모듈은 한 픽에 한 방향만 투표 — 상호배타)
         */
        private fun bullVote(module: AdjustmentModule, pick: StockPick): Boolean =
            module.shouldPromote(pick, Position.BUY) || module.shouldDemote(pick, Position.SELL)

        /**
         * 매도쪽(하향) 절대 신호 — 모듈 코드 미변경, 기존 메서드에서 추출.
         * 데드크로스/하락+거래량/고점하락/신저가/breakdown70/급락 등.
         */
        private fun bearVote(module: AdjustmentModule, pick: StockPick): Boolean =
            module.shouldPromote(pick, Position.SELL) || module.shouldDemote(pick, Position.BUY)

        /** net(bull−bear) 마진 판정 → ±1칸 이동 → 클램프. [resolveStage1Line] 전용. */
        private fun applyTally(start: Int, bull: Int, bear: Int, loIdx: Int, hiIdx: Int): String {
            val net = bull - bear
            val moved = when {
                net >= UP_MARGIN -> start + 1
                net <= -DOWN_MARGIN -> start - 1
                else -> start
            }
            return GRADE_LADDER[moved.coerceIn(loIdx, hiIdx)]
        }

        internal fun computeMaCrossAge(closes: List<Long>): Int? {
            if (closes.size < 21) return null
            fun goldenAt(i: Int): Boolean? {
                if (i + 20 > closes.size) return null
                val ma5 = closes.subList(i, i + 5).sumOf { it.toDouble() } / 5
                val ma20 = closes.subList(i, i + 20).sumOf { it.toDouble() } / 20
                return ma5 > ma20
            }
            val today = goldenAt(0) ?: return null
            var age = 1
            while (true) {
                val past = goldenAt(age) ?: return null  // 끝까지 교차 없음 → 미상(낡음 취급)
                if (past != today) return age
                age++
            }
        }

        private fun fmtX(v: Double): String =
            if (v == v.toLong().toDouble()) v.toLong().toString() else "%.1f".format(v)

        internal fun fmtAmount(won: Double): String {
            val a = abs(won)
            val sign = if (won < 0) "-" else ""
            return when {
                a >= 1_0000_0000 -> "$sign${"%.1f".format(a / 1_0000_0000)}억"
                a >= 1_0000 -> "$sign${"%,d".format((a / 1_0000).toLong())}만원"
                else -> "$sign${"%,d".format(a.toLong())}원"
            }
        }

        internal fun backboneReason(
            type: String,
            originSide: String?,
            penfndK: Double?,
            frgnrMcapRatio: Double?,
            priorTrendRatio: Double?,
            foreignerAligned: Boolean?,
            frgnrBlocked: Boolean?,
            frgnrOppositeK: Double?,
            window: SignalWindow,
            conflict: Boolean = false,
            holdingMode: Boolean = false,
            flow: FlowEval? = null,
            high52wBlockedType: String? = null,
            distFromHigh52w: Double? = null,
        ): String {
            // 추천 52주 차단 — 원래 등급 기준의 근거 뒤에 차단 문장을 붙인다(HOLD 로 계산하면 "일반 매수로 판단" 같은 모순 문장이 나옴)
            if (high52wBlockedType != null) {
                val base = backboneReason(
                    high52wBlockedType, originSide, penfndK, frgnrMcapRatio, priorTrendRatio, foreignerAligned,
                    frgnrBlocked, frgnrOppositeK, window, conflict, holdingMode, flow,
                )
                val dist = distFromHigh52w?.let { "%.2f%%".format(it) } ?: "-"
                val gradeKr = if (high52wBlockedType == "STRONG_BUY") "강력매수" else "매수"
                return "$base 다만 52주 고점 대비 ${dist}로 차단선(${"%.0f%%".format(HIGH52W_BUY_BLOCK_PCT)})보다 더 빠져, " +
                    "원래 ${gradeKr}였지만 중립(HOLD)으로 보류했습니다."
            }
            val signalBar = fmtX(K_SIGNAL)
            val strongKBar = fmtX(K_STRONG_OVERRIDE)
            val trendBar = "%.0f%%".format(TREND_CLARITY_THRESHOLD * 100)
            val strongBar = "%.2f%%".format(MCAP_RATIO_STRONG * 100)
            val sellBar = "%.2f%%".format(MCAP_RATIO_SELL * 100)

            // 보유평가 수급 지속 판정 — 양방향 반전 K 미달 종목. 방향 미확정 가드보다 먼저 (FLOW 등급은 originSide 가 있지만 K 가 없음).
            if (flow != null) {
                val f = flow
                val days = "${f.days}일"
                val avg = fmtAmount(f.windowAvg)
                val pace = f.entryPace?.let { fmtAmount(it) } ?: "-"
                val paceRatio = f.paceRatio?.let { "%.1f".format(it) } ?: "-"
                val signal = f.signalSum?.let { fmtAmount(it) } ?: "-"
                val sold = fmtAmount(-f.cumSinceEntry.toDouble())
                val distRatio = f.distRatio?.let { "%.1f".format(it) } ?: "-"
                return when (f.verdict) {
                    FlowVerdict.STRONG_BUY ->
                        "반전 신호는 없지만 진입 후 ${days}간 연기금이 일평균 ${avg}을 순매수해 진입 때 속도(${pace})의 ${paceRatio}배로 " +
                            "매집을 키우고 있고, 오늘도 샀습니다. 강한 매집 지속으로 보고 강력매수(STRONG_BUY)합니다."
                    FlowVerdict.BUY ->
                        "반전 신호는 없지만 진입 후 ${days}간 연기금이 일평균 ${avg}을 순매수해 진입 때 속도(${pace})의 ${paceRatio}배를 유지하고, " +
                            "오늘도 샀습니다. 매집 지속으로 보고 추가 매수(BUY)합니다."
                    FlowVerdict.STRONG_SELL ->
                        "반전 신호는 없지만 진입 후 연기금이 ${sold}을 되팔아 진입 때 산 총량(${signal})의 ${distRatio}배를 넘었습니다. " +
                            "진입 근거가 크게 소거된 분배로 보고 강력매도(STRONG_SELL)합니다."
                    FlowVerdict.SELL ->
                        "반전 신호는 없지만 진입 후 연기금이 ${sold}을 되팔아 진입 때 산 총량(${signal})의 ${distRatio}배에 달했습니다. " +
                            "진입 근거가 소거된 분배로 보고 매도(SELL)합니다."
                    FlowVerdict.HOLD_TODAY_SELL ->
                        "진입 후 ${days}간 순매수(일평균 ${avg})는 이어지지만 오늘은 팔았습니다. 파는 날에는 추가 매수하지 않아 보류(HOLD)입니다."
                    FlowVerdict.HOLD_BELOW_PACE ->
                        "진입 후 ${days}간 순매수이긴 하나 일평균 ${avg}으로 진입 때 속도(${pace})의 ${paceRatio}배에 그쳤습니다. " +
                            "의미 있는 매집으로 보지 않아 보류(HOLD)입니다."
                    FlowVerdict.HOLD_NOT_ACCUM ->
                        "진입 후 ${days}간 연기금 순매수가 이어지지 않았습니다(창 합 ${fmtAmount(f.windowSum.toDouble())}, " +
                            "진입 후 누적 ${fmtAmount(f.cumSinceEntry.toDouble())}). 되판 양이 진입 때 산 총량(${signal})에는 못 미쳐 보류(HOLD)입니다."
                    FlowVerdict.HOLD_STALE ->
                        "오늘 연기금 수급 데이터가 아직 반영되지 않아 보류(HOLD)입니다."
                    FlowVerdict.HOLD_NO_BASELINE ->
                        "진입 시점의 연기금 매수 기준을 구할 수 없어 보류(HOLD)입니다."
                }
            }

            // 방향 미확정 — 백본 지표가 아예 없는 케이스. 이유가 둘이라 구분해서 적는다(과거엔 "-" 로만 남아 원인 추적 불가).
            if (originSide != Position.BUY.name && originSide != Position.SELL.name) {
                return if (conflict) "매수와 매도 신호가 동시에 잡혀 방향을 정하지 못했습니다. 그래서 보류(HOLD)입니다."
                else "연기금 매매가 매수·매도 어느 쪽으로도 앞 ${window.prior}일 대비 ${signalBar}배에 못 미쳤습니다. " +
                    "수급 방향 자체가 잡히지 않아 보류(HOLD)입니다."
            }
            val isBuy = originSide == Position.BUY.name
            val sideKr = if (isBuy) "매수" else "매도"
            val boughtSold = if (isBuy) "샀" else "팔았"
            val oppKStr = fmtX(frgnrOppositeK ?: 0.0)

            // ① 외국인 BLOCK 2티어: 강반대(반대 K≥3.0) → HOLD 직행 / 중간반대(1.5~3.0) → 방향 유지(아래 정상 근거)
            if (frgnrBlocked == true && (frgnrOppositeK ?: 0.0) >= K_FOREIGNER_STRONG) {
                return "외국인이 연기금과 반대 방향으로 ${oppKStr}배 강하게 움직이고 있습니다. " +
                    "큰손끼리 엇갈리는 상황이라 손대지 않고 보류(HOLD)했습니다."
            }

            val k = penfndK ?: 0.0
            val kStr = fmtX(k)
            val eff = (frgnrMcapRatio ?: 0.0).let { if (isBuy) it else -it }
            val effStr = "%.3f%%".format(abs(eff) * 100)
            // 매수는 규모를 보지 않아 아주 작은 값도 등급을 가른다 — 0.000% 로 보이지 않게 한다
            val ratioStr = if (abs(eff) * 100 < 0.001) "0.001% 미만" else effStr
            val bpPct = priorTrendRatio?.let { "%.0f%%".format(it * 100) }
            val strongByK = k >= K_STRONG_OVERRIDE
            val strongByMcap = eff >= MCAP_RATIO_STRONG
            val strongStrength = strongByK || strongByMcap

            val parts = mutableListOf<String>()
            if (frgnrBlocked == true) {
                parts += "외국인이 반대 방향으로 ${oppKStr}배 움직이고 있지만 " +
                    "제동을 걸 만큼(${strongKBar}배)은 아니라 방향은 그대로 뒀습니다."
            }

            val strengthPhrase = when {
                strongByK && strongByMcap ->
                    "연기금이 앞 ${window.prior}일보다 ${kStr}배 강하게 ${boughtSold}고, 외국인도 시가총액의 ${effStr}를 ${sideKr}해 기준(${strongBar})을 넘었습니다"
                strongByK -> "연기금이 앞 ${window.prior}일보다 ${kStr}배 강하게 ${boughtSold}습니다"
                else -> "외국인이 시가총액의 ${effStr}를 ${sideKr}해 기준(${strongBar})을 넘었습니다"
            }
            val meetsBar = meetsForeignerBar(eff, isBuy)
            val mcapNormalPhrase = if (isBuy) {
                "외국인이 최근 ${window.recent}일 합계로 순매수했습니다(시가총액의 ${ratioStr})"
            } else "외국인이 시가총액의 ${effStr}를 매도해 기준(${sellBar})을 넘었습니다"
            val alignedPhrase = "외국인이 ${window.total}일 동안 대체로 같은 방향을 유지했습니다"

            when {
                // 보유평가 매도 폭발 오버라이드(K≥5.0): B′ 미달인데도 STRONG_SELL 이 된 경우 — 꾸준함 충족 문구가 아닌 전용 사유
                type.startsWith("STRONG") && holdingMode && !isBuy && k >= K_TREND_OVERRIDE
                    && (priorTrendRatio ?: 1.0) < TREND_CLARITY_THRESHOLD -> {
                    parts += strengthPhrase + "."
                    parts += if (bpPct != null)
                        "최근 매매가 ${bpPct}만 한 방향이라 꾸준함 기준(${trendBar})에는 미달하지만, " +
                            "매도 강도가 폭발 기준(${fmtX(K_TREND_OVERRIDE)}배)을 넘어 강한 매도로 판단했습니다."
                    else "꾸준함 기준(${trendBar})에는 미달하지만, " +
                        "매도 강도가 폭발 기준(${fmtX(K_TREND_OVERRIDE)}배)을 넘어 강한 매도로 판단했습니다(당시 수치는 미저장)."
                }
                type.startsWith("STRONG") -> {
                    parts += strengthPhrase + "."
                    parts += if (bpPct != null)
                        "최근 매매도 ${bpPct} 한 방향으로 꾸준해 기준(${trendBar})을 충족했습니다. 그래서 강한 ${sideKr} 신호로 판단했습니다."
                    else "꾸준함 조건도 충족해 강한 ${sideKr} 신호로 판단했습니다(당시 수치는 미저장)."
                }
                strongStrength -> {
                    parts += strengthPhrase + "."
                    parts += if (bpPct != null)
                        "다만 최근 매매가 ${bpPct}만 한 방향이라 꾸준함 기준(${trendBar})에 미달해, 강한 신호로는 인정하지 않았습니다."
                    else "다만 꾸준함 기준(${trendBar})에 미달해 강한 신호로는 인정하지 않았습니다(당시 수치는 미저장)."
                    parts += when {
                        meetsBar -> "$mcapNormalPhrase. 그래서 일반 ${sideKr}로 판단했습니다."
                        foreignerAligned == true -> "$alignedPhrase. 그래서 일반 ${sideKr}로 판단했습니다."
                        else -> "받쳐줄 다른 근거도 없어 보류(HOLD)했습니다."
                    }
                }
                meetsBar -> {
                    parts += "연기금 ${sideKr} 강도가 ${kStr}배로 기준(${strongKBar}배)에 못 미쳤습니다."
                    parts += "$mcapNormalPhrase. 그래서 일반 ${sideKr}로 판단했습니다."
                }
                foreignerAligned == true -> {
                    parts += "연기금 ${sideKr} 강도가 ${kStr}배로 기준(${strongKBar}배)에 못 미쳤습니다."
                    parts += "$alignedPhrase. 그래서 일반 ${sideKr}로 판단했습니다."
                }
                else -> {
                    parts += "연기금 ${sideKr} 강도가 ${kStr}배로 기준(${strongKBar}배)에 못 미쳤습니다."
                    parts += when {
                        eff < 0 -> "외국인은 오히려 반대 방향으로 움직였습니다(시가총액의 ${ratioStr}). 근거가 없어 보류(HOLD)했습니다."
                        isBuy -> "외국인도 최근 ${window.recent}일 합계로 순매수하지 않아 보류(HOLD)했습니다."
                        else -> "외국인 매도 규모도 시가총액의 ${effStr}로 기준(${sellBar})에 못 미쳐 보류(HOLD)했습니다."
                    }
                }
            }
            return parts.joinToString(" ")
        }
    }

    fun listRecommendations(): RecommendListRes {
        val allPicks = stockPickRepository.findAll()
        val filteredPicks = applyRiskFilter(allPicks)
        val setting = resolveCurrentSetting()
        val effectiveTypes = computeEffectiveTypes(filteredPicks, setting)

        fun typeOf(pick: StockPick): String = effectiveTypes[pick.stkCd] ?: pick.type

        val holdingCodes = loadHoldingStkCds()
        val historyByStkCd = loadRecentHistoryByStkCd(filteredPicks.map { it.stkCd })
        val operatingDates = loadOperatingDates()

        fun toItem(entity: StockPick): RecommendListItem {
            val effectiveType = typeOf(entity)
            return RecommendListItem(
                type = effectiveType,
                stkCd = entity.stkCd,
                stkNm = entity.stkNm,
                // HOLD 는 매매 추천 X 라 당일 매매 동향 정보는 사용자에게 노이즈 → 마스킹
                todayDirection = if (effectiveType == "HOLD") null else entity.todayDirection,
                isHolding = entity.stkCd in holdingCodes,
                streakDays = computeStreakDays(
                    histories = historyByStkCd[entity.stkCd] ?: emptyList(),
                    currentType = effectiveType,
                    operatingDates = operatingDates,
                ),
            )
        }

        val recommendList = filteredPicks.filter { typeOf(it) == "STRONG_BUY" || typeOf(it) == "BUY" }
            .map(::toItem).toMutableList()
        val avoidList = filteredPicks.filter { typeOf(it) == "STRONG_SELL" || typeOf(it) == "SELL" }
            .map(::toItem).toMutableList()
        val holdList = filteredPicks.filter { typeOf(it) == "HOLD" }
            .map(::toItem).toMutableList()

        val allItems = recommendList + avoidList + holdList
        val allCodes = allItems.mapNotNull { it.stkCd?.substringBefore("_") }.distinct().joinToString("|")
        if (allCodes.isNotBlank()) {
            val kiwoomStockInterestRes = runBlocking { stockClient.stockInterest(req = KiwoomStockInterestReq(stk_cd = allCodes)) }
            if (kiwoomStockInterestRes.return_code == 0) {
                val infoMap = kiwoomStockInterestRes.atn_stk_infr
                    ?.associateBy { it.stk_cd?.substringBefore("_") } ?: emptyMap()
                allItems.forEach { item ->
                    infoMap[item.stkCd?.substringBefore("_")]?.let { info ->
                        item.curPrc = info.cur_prc
                        item.fluRt = info.flu_rt
                        item.preSig = info.pred_pre_sig
                        item.predPre = info.pred_pre
                    }
                }
            }
        }

        return RecommendListRes(
            recommendList = recommendList, avoidList = avoidList, holdList = holdList,
            pickedDate = stockPickHistoryRepository.findMaxPickDate()?.toLocalDate(),
            stale = !isPickCurrent(),
        )
    }

    /**
     * 한 종목의 날짜별 추천 등급(차트 표시용). 추천 후보에 든 날만 있다.
     * 수급 등급에 로그인 회원이 켠 보정 지표를 적용한다(진영 안에서만 이동, HOLD 는 그대로).
     * 장 분위기(매크로) 보정은 동행지표라 지난 날짜에 다시 적용하지 않는다.
     * [GRADE_MODULE_SINCE] 이전 이력은 보정 지표 판정에 쓰는 값이 지금과 달라 수급 등급만 준다.
     * 추천 목록처럼 회원의 위험 설정에 걸린 날(거래정지 포함)은 뺀다.
     * 같은 날 여러 번 저장됐으면 가장 늦은 것을 쓴다.
     */
    fun listGradeHistory(stkCd: String): RecommendGradeHistoryRes {
        val setting = resolveCurrentSetting()
        val modules = activeModules(setting)
        val blocked = setting.riskPreset.blockedCategories()
        // 이력의 종목 코드는 통합 시장 접미사(_AL)가 붙어 있다
        val grades = stockPickHistoryRepository
            .findByStkCdInOrderByPickDateAsc(listOf(stkCd, "${stkCd}$INTEGRATED_SUFFIX"))
            .groupBy { it.pickDate.toLocalDate() }
            .toSortedMap()
            .mapNotNull { (date, rows) ->
                val pick = rows.maxBy { it.pickDate }.toModulePick()
                if (isRiskBlocked(pick, blocked)) return@mapNotNull null
                val type = if (date.isBefore(GRADE_MODULE_SINCE)) pick.type else campLine(pick, modules)
                RecommendGrade(date = date.format(DateTimeFormatter.BASIC_ISO_DATE), type = type)
            }
        return RecommendGradeHistoryRes(grades = grades)
    }

    /** 직전 거래일 22:00 이후 추천 배치가 성공했으면 지금 추천. 모의투자 08:50 매매 보류 판정과 같은 기준 */
    private fun isPickCurrent(): Boolean {
        val priorTradingDay = holidayService.lastTradingDay(LocalDate.now().minusDays(1))
        return schedulerLogService.isSucceededSince(SchedulerName.RecommendScheduler, priorTradingDay.atTime(RECOMMEND_HOUR, 0))
    }

    /**
     * 로그인 사용자의 RiskPreset 에 따라 위험 카테고리 종목을 제외한다.
     * - 거래정지 종목은 preset 무관 항상 제외 (매매 자체 불가능)
     * - preset 별 추가 제외 카테고리는 [RiskPreset.blockedCategories] 참조
     * - 비로그인/preference 미설정 사용자는 NORMAL 적용
     */
    private fun applyRiskFilter(picks: List<StockPick>): List<StockPick> {
        val blocked = resolveCurrentSetting().riskPreset.blockedCategories()
        return picks.filterNot { pick -> isRiskBlocked(pick, blocked) }
    }

    private fun isRiskBlocked(pick: StockPick, blocked: Set<RiskCategory>): Boolean =
        pick.isTradingHalted == true || blocked.any { category -> category.matches(pick) }

    /**
     * 사용자 옵션 ON 인 보정 모듈들을 다수결로 평가해 effectiveType 결정.
     *
     * 룰:
     *   1. 수급 분류는 백본 — 분류 방향 (BUY ↔ SELL) 절대 못 뒤집음
     *   2. 격상은 최대 한 단계 (수익 추구는 신중)
     *   3. 격하는 다수결 1단계 / 만장일치 2단계 (손실 보호는 강하게)
     */
    private fun computeEffectiveTypes(
        picks: List<StockPick>,
        setting: RecommendSetting,
    ): Map<String, String> {
        return picks.associate { pick ->
            pick.stkCd to applyAdjustments(pick, setting)
        }
    }

    /**
     * 후행지표 보정: 1단계 다수결 → 2단계 매크로(동행지표) 순차 적용.
     *
     * 매크로(동행지표)는 다수결 밖에서 별도 한 단계 보정 추가 — 모듈 6가지 케이스 자체가
     * 내부 만장일치(지수 등락률 + 기관 + 외국인 합의) 메커니즘이라 단독 발동 정당.
     * 매크로 누적으로 최악 격하해도 HOLD 바닥에서 정지 (백본 횡단 없음).
     */
    private fun applyAdjustments(pick: StockPick, setting: RecommendSetting): String {
        // 추천은 진영(방향)을 못 넘는다 → 자기 진영 내로 클램프. HOLD 는 보정 대상 X(early-return).
        val (loIdx, hiIdx) = when (pick.type) {
            "STRONG_BUY", "BUY" -> 2 to 4    // [HOLD .. STRONG_BUY]
            "STRONG_SELL", "SELL" -> 0 to 2  // [STRONG_SELL .. HOLD]
            else -> return pick.type         // HOLD는 보정 대상 X
        }

        val afterScoring = resolveStage1Line(pick, activeModules(setting), loIdx, hiIdx)

        // 2단계: 매크로 보정 (동행지표, 별도 처리). 캐시 미스 시 무보정.
        return if (setting.marketIndexEnabled) {
            marketIndexAdjustmentModule.adjust(afterScoring, pick)
        } else {
            afterScoring
        }
    }

    /**
     * 사용자 옵션 ON 상태인 보정 모듈만 필터링. 새 모듈은 `@Component` 로 만들면
     * [adjustmentModules] 에 자동 합류하므로 본 메서드 수정 불필요.
     */
    private fun activeModules(setting: RecommendSetting): List<AdjustmentModule> {
        return adjustmentModules.filter { it.isEnabled(setting) }
    }

    internal data class HoldingEvalResult(
        val stkCd: String,
        val stkNm: String,
        val type: String,
        val originSide: String?,
        val penfndK: Double?,
        val frgnrMcapRatio: Double?,
        // 결정 근거 (왜 이 등급/비중/사유인지 추적용)
        val frgnrOppositeK: Double? = null,
        val frgnrSameDirK: Double? = null,
        val priorTrendRatio: Double? = null,
        val foreignerAligned: Boolean? = null,
        val marketType: String?,
        val evaluationReason: String? = null,
        val targetWeightRatio: Double? = null,
        val high52wBlockedType: String? = null, // 52주 차단으로 중립 동결되기 전 등급(차단 안 됐으면 null)
        val distFromHigh52w: Double? = null,   // 평가일 52주 고점 대비 하락률(%)
        val preAdjustmentType: String? = null,
        val backboneReason: String? = null,
        val pvTrigger: String? = null,
        val maTrigger: String? = null,
        val vpTrigger: String? = null,
        val rsiTrigger: String? = null,
        val hl52wTrigger: String? = null,
        val breakoutTrigger: String? = null,
        val maCrossAge: Int? = null,
    )

    private fun applyAdjustmentsForTrading(
        pick: StockPick,
        setting: RecommendSetting,
        loIdx: Int = 0,
        hiIdx: Int = 4,
    ): String = resolveStage1Line(pick, activeModules(setting), loIdx, hiIdx)

    fun newEntryGrade(pick: StockPick): String = campLine(pick, adjustmentModules)

    /** 보정 지표 투표로 한 칸 옮긴 등급. 추천처럼 진영(매수·매도) 안에서만 움직이고 HOLD 는 그대로 둔다 */
    private fun campLine(pick: StockPick, modules: List<AdjustmentModule>): String {
        val (loIdx, hiIdx) = when (pick.type) {
            "STRONG_BUY", "BUY" -> 2 to 4
            "STRONG_SELL", "SELL" -> 0 to 2
            else -> return pick.type   // HOLD 는 보정 대상 X
        }
        return resolveStage1Line(pick, modules, loIdx, hiIdx)
    }

    fun moduleAbsoluteTriggers(pick: StockPick): Map<String, String> =
        adjustmentModules.associate { m ->
            val bull = m.shouldPromote(pick, Position.BUY) || m.shouldDemote(pick, Position.SELL)
            val bear = m.shouldPromote(pick, Position.SELL) || m.shouldDemote(pick, Position.BUY)
            m.name to when {
                bull -> "PROMOTE"
                bear -> "DEMOTE"
                else -> "NONE"
            }
        }

    /** 동기 진입점(HoldingGradeService 종목 루프용). 종목당 코루틴 경계를 여기 두어 루프의 종목별 auto-commit 격리를 유지한다. */
    internal fun evaluateHoldingGrade(
        stkCd: String,
        stkNm: String,
        meta: Pair<Map<String, RiskFlags>, Map<String, String>>? = null,
        entryDate: LocalDate? = null,
        evalDate: LocalDate = LocalDate.now(),
    ): HoldingEvalResult = runBlocking { evaluateHoldingGradeSuspend(stkCd, stkNm, meta, entryDate, evalDate) }

    private suspend fun evaluateHoldingGradeSuspend(
        stkCd: String,
        stkNm: String,
        meta: Pair<Map<String, RiskFlags>, Map<String, String>>?,
        entryDate: LocalDate?,
        evalDate: LocalDate,
    ): HoldingEvalResult {
        val setting = RecommendSetting(memberId = 0L)
        val (riskMap, marketTypeMap) = meta ?: fetchStockMetadataMapsOrEmpty()
        // 종목당 필요한 TR 3개(ka10059 시계열 · ka10001 기본정보 · ka10081 일봉)는 서로 독립 — 한 번에 조회해
        // BUY/SELL 양방향 판정과 HOLD 경로의 가격 지표가 공유한다 (양방향 컷 시에도 시계열·지표를 잃지 않는다).
        val (series, firstInfo, chartRows) = coroutineScope {
            // 수급 조회 실패는 잡지 않는다 → 평가 실패(결과 미저장) → 다음 날 주문 없음.
            // HOLD 로 이어 가면 수급을 모른 채 보조지표만으로 사고팔게 된다.
            val seriesDeferred = async { requestInvestorSeries(stkCd).stk_invsr_orgn }
            val infoDeferred = async { fetchDefaultInfo(stkCd) }
            val chartDeferred = async { fetchDayChartRows(stkCd) }
            Triple(seriesDeferred.await(), infoDeferred.await(), chartDeferred.await())
        }
        check(!series.isNullOrEmpty()) { "종목별 투자자 응답이 비어 있어 보유평가 불가 stkCd=$stkCd, stkNm=$stkNm" }
        // 시총이 없으면 수급 신호를 통과한 종목도 양방향 컷돼 중립에서 시작하므로 이것도 평가 실패로 본다.
        // 조회 실패는 한 번 더 조회하고, 그래도 실패하면 잡지 않는다.
        val defaultInfo = firstInfo ?: stockClient.stockDefaultInfo(KiwoomDefaultStockInfoReq(stk_cd = stkCd))
        check((defaultInfo.mac?.toLongOrNull() ?: 0L) != 0L) {
            "시총이 비어 있어 보유평가 불가 stkCd=$stkCd, stkNm=$stkNm, mac=${defaultInfo.mac}"
        }
        val pm = buildPriceMetrics(chartRows, defaultInfo, stkCd)
        val buy = processCandidate(stkCd, stkNm, Position.BUY, BASE_WINDOW, riskMap, marketTypeMap, holdingMode = true,
            prefetched = series, prefetchedDefaultInfo = defaultInfo, prefetchedPriceMetrics = pm)
        val sell = processCandidate(stkCd, stkNm, Position.SELL, BASE_WINDOW, riskMap, marketTypeMap, holdingMode = true,
            prefetched = series, prefetchedDefaultInfo = defaultInfo, prefetchedPriceMetrics = pm)

        val conflict = buy != null && sell != null && buy.type != "HOLD" && sell.type != "HOLD"
        val chosen: ProcessedPick? = when {
            conflict -> null
            buy != null && buy.type != "HOLD" -> buy
            sell != null && sell.type != "HOLD" -> sell
            buy != null -> buy
            sell != null -> sell
            else -> null
        }

        val stockPick: StockPick
        val originSide: String?
        val penfndK: Double?
        val frgnrMcapRatio: Double?
        val marketType: String?

        // 수급 지속 판정 — 양방향 컷(충돌 제외)일 때만. 반전 K 가 통과했다가 HOLD 로 끝난 경우는 의도된 보류라 적용 안 함.
        val flow: FlowEval? =
            if (chosen == null && !conflict) evaluateFlow(series, entryDate, evalDate) else null
        if (flow?.verdict == FlowVerdict.HOLD_STALE) {
            log.warn { "[$stkNm($stkCd)] 수급 지속 판정 보류 — 시계열 첫 행이 평가일($evalDate)이 아님" }
        }
        // 수급이 준 백본 등급 (FLOW_BUY / FLOW_SELL). HOLD 계열은 null → 기존 HOLD 경로.
        val flowType: String? = when (flow?.verdict) {
            FlowVerdict.STRONG_BUY -> "STRONG_BUY"
            FlowVerdict.BUY -> "BUY"
            FlowVerdict.SELL -> "SELL"
            FlowVerdict.STRONG_SELL -> "STRONG_SELL"
            else -> null
        }
        val flowBuy = flowType == "BUY" || flowType == "STRONG_BUY"
        val flowSell = flowType == "SELL" || flowType == "STRONG_SELL"
        if (chosen != null) {
            stockPick = chosen.toCurrentEntity()
            originSide = chosen.originSide
            penfndK = chosen.penfndK
            frgnrMcapRatio = chosen.frgnrMcapRatio
            marketType = chosen.marketType
        } else {
            // 양방향 컷/충돌 → 기본 HOLD. 단 수급 지속 판정이 매집(BUY/STRONG_BUY)·분배(SELL/STRONG_SELL)를 주면 그 등급.
            // 모듈이 등급을 움직일 수 있도록 지표 확보.
            // 시장 구분은 수급 판정과 무관한 정적 정보 — 양쪽 다 컷돼도 메타 맵으로 채운다(없으면 화면 "-").
            marketType = buy?.marketType ?: sell?.marketType ?: marketTypeMap[stkCd.substringBefore("_")]
            originSide = when {
                flowBuy -> Position.BUY.name
                flowSell -> Position.SELL.name
                else -> null
            }
            penfndK = null
            frgnrMcapRatio = null
            stockPick = StockPick(
                type = flowType ?: "HOLD",
                stkCd = stkCd,
                stkNm = stkNm,
                marketType = marketType,
                flu5Pct = pm.flu5Pct,
                ma5 = pm.ma5,
                ma20 = pm.ma20,
                maCrossAge = pm.maCrossAge,
                realizedVol = pm.realizedVol,
                avg20dVolume = pm.avg20dVolume,
                todayChangeRate = pm.todayChangeRate,
                todayVolume = pm.todayVolume,
                rsi14 = pm.rsi14,
                rsi14Breakdown70 = pm.rsi14Breakdown70,
                high52w = pm.high52w,
                low52w = pm.low52w,
                distFromHigh52w = pm.distFromHigh52w,
                distFromLow52w = pm.distFromLow52w,
                closeAboveMa20 = pm.closeAboveMa20,
            )
        }

        val volCap = TrancheCalculator.volCap(pm.realizedVol)

        val hardStop = chosen != null
            && chosen.originSide == Position.SELL.name
            && chosen.type == "STRONG_SELL"
            && chosen.penfndK >= K_STRONG_OVERRIDE
            && chosen.frgnrSameDirK >= K_FOREIGNER_STRONG
            && (chosen.frgnrMcapRatio ?: 0.0) <= -MCAP_RATIO_STRONG
        val blocked = chosen != null && chosen.type != "HOLD" && chosen.frgnrBlocked
        val finalType: String
        val targetWeightRatio: Double?
        val tier: String?
        when {
            hardStop -> {
                finalType = "HARD_SELL"
                targetWeightRatio = null
                tier = "HARD_SELL"
            }
            blocked && chosen!!.frgnrK >= K_FOREIGNER_STRONG -> {
                finalType = "HOLD"
                targetWeightRatio = null
                tier = "BLOCK_FREEZE"
            }
            blocked -> {
                val (lo, hi) = if (chosen!!.originSide == Position.SELL.name) 0 to 1 else 3 to 4
                finalType = applyAdjustmentsForTrading(stockPick, setting, lo, hi)
                targetWeightRatio = (volCap * BLOCK_PARTIAL_FACTOR)
                    .coerceIn(TrancheCalculator.VOL_FLOOR, TrancheCalculator.W_MAX_RATIO)   // 변동성 캡 × 부분배수, floor 클램프
                tier = "BLOCK_PARTIAL"
            }
            else -> {
                // 수급 지속 등급(FLOW_*) 위에서도 모듈은 기존대로 ±1칸 (비대칭은 트랜치 사이클 층에만 둔다).
                finalType = applyAdjustmentsForTrading(stockPick, setting)  // 기본 풀 클램프 [0..4]
                val buyGrade = finalType == "BUY" || finalType == "STRONG_BUY"
                // 비중은 수급(백본)이, 속도는 최종 등급이 정한다 — 백본 HOLD 에서 모듈 승급만으로
                // 만들어진 매수 등급은 반 비중(순추세 모듈의 매수 방향 발산 제한. 매도 방향 권한은 무제한 유지
                // — 매도는 보유량 소진으로 자기제한). VOL_FLOOR 재클램프 없음: floor 고착(5%) 종목에서
                // 클램프하면 반 비중이 무효화됨(×0.5 결과 2.5% 가 의도).
                // 수급 지속(FLOW_BUY) 매수는 수급이 준 백본 BUY 이므로 전체 volCap.
                targetWeightRatio = when {
                    !buyGrade -> null
                    stockPick.type == "HOLD" -> volCap * BLOCK_PARTIAL_FACTOR
                    else -> volCap
                }
                tier = when {
                    buyGrade && stockPick.type == "HOLD" -> "MODULE_HALF"
                    flowBuy -> "FLOW_BUY"    // 모듈이 움직여도 태그 유지 — 수급 지속 경로 추적용
                    flowSell -> "FLOW_SELL"
                    else -> null
                }
            }
        }
        // 52주 고점 대비 −20% 넘게 빠진 종목은 매수 등급을 중립으로 동결(추가 매수 없음, 현금회수 대상). 매도 등급은 그대로.
        // 기존 사유(MODULE_HALF·FLOW_BUY 등)는 경로 추적용으로 남기고 차단 사유를 덧붙인다 — 원래 등급은 high52wBlockedType.
        // 집행은 HOLD 행의 MODULE_HALF 를 회수 4티어로 보지 않는다(PaperTradeExecutionService.buildExecContext).
        val high52wBlocked = (finalType == "BUY" || finalType == "STRONG_BUY") &&
            high52wBuyBlocked(pm.distFromHigh52w)
        val evaluationReason = listOfNotNull(
            tier,
            TIER_HIGH52W_BLOCK.takeIf { high52wBlocked },
            if (conflict) "CONFLICT" else null,
        ).joinToString("|").ifEmpty { null }

        val triggers = moduleAbsoluteTriggers(stockPick)
        val backboneReasonStr = backboneReason(
            type = stockPick.type,
            originSide = originSide,
            penfndK = penfndK,
            frgnrMcapRatio = frgnrMcapRatio,
            priorTrendRatio = chosen?.priorTrendRatio,
            foreignerAligned = chosen?.foreignerAligned,
            frgnrBlocked = chosen?.frgnrBlocked,
            frgnrOppositeK = chosen?.frgnrK,
            window = BASE_WINDOW,
            conflict = conflict,
            holdingMode = true,
            flow = flow,
        )

        return HoldingEvalResult(
            stkCd = stkCd, stkNm = stkNm, type = if (high52wBlocked) "HOLD" else finalType,
            originSide = originSide, penfndK = penfndK, frgnrMcapRatio = frgnrMcapRatio,
            frgnrOppositeK = chosen?.frgnrK, frgnrSameDirK = chosen?.frgnrSameDirK,
            priorTrendRatio = chosen?.priorTrendRatio, foreignerAligned = chosen?.foreignerAligned,
            marketType = marketType, evaluationReason = evaluationReason,
            targetWeightRatio = if (high52wBlocked) null else targetWeightRatio,
            high52wBlockedType = finalType.takeIf { high52wBlocked },
            distFromHigh52w = pm.distFromHigh52w,
            preAdjustmentType = stockPick.type,
            backboneReason = backboneReasonStr,
            pvTrigger = triggers["PriceVolatility"],
            maTrigger = triggers["MovingAverage"],
            vpTrigger = triggers["VolumePrice"],
            rsiTrigger = triggers["Rsi"],
            hl52wTrigger = triggers["HighLow52w"],
            breakoutTrigger = triggers["Breakout"],
            maCrossAge = pm.maCrossAge,
        )
    }

    /**
     * 2026-08-24 이후 **절대 기준** 기록 (holding_grade 와 동일 규약): PROMOTE=매수쪽 표, DEMOTE=매도쪽 표.
     * 이전 행은 진영 상대 기록이라 SELL 픽의 매수표가 NONE 으로 남아 있음 — 백테스트 시 날짜로 구분할 것.
     * (구 방식은 격상 원인 추적 불가: SELL 픽을 SELL 로 끌어올린 매수표가 기록에서 사라졌다.)
     */
    private fun evaluateBacktestMeta(pick: StockPick): BacktestMeta {
        val triggers = moduleAbsoluteTriggers(pick)
        return BacktestMeta(
            pvTrigger = triggers["PriceVolatility"] ?: "NONE",
            maTrigger = triggers["MovingAverage"] ?: "NONE",
            vpTrigger = triggers["VolumePrice"] ?: "NONE",
            rsiTrigger = triggers["Rsi"] ?: "NONE",
            hl52wTrigger = triggers["HighLow52w"] ?: "NONE",
            breakoutTrigger = triggers["Breakout"] ?: "NONE",
        )
    }

    private fun resolveCurrentSetting(): RecommendSetting {
        val default = RecommendSetting(memberId = 0L)
        val loginId = currentLoginIdOrNull() ?: return default
        val member = memberRepository.findByLoginId(loginId).orElse(null) ?: return default
        return recommendSettingService.getSettingByMemberIdOrDefault(member.id)
    }

    private fun loadHoldingStkCds(): Set<String> {
        val loginId = currentLoginIdOrNull() ?: return emptySet()
        val member = memberRepository.findByLoginId(loginId).orElse(null) ?: return emptySet()
        val broker = brokerRepository.findByName(KIWOOM_BROKER_NAME) ?: return emptySet()
        return memberHoldingRepository
            .findByMemberIdAndBrokerIdOrderByDisplayOrderAsc(member.id, broker.id)
            .map { it.stkCd }
            .toSet()
    }

    private fun loadRecentHistoryByStkCd(stkCds: List<String>): Map<String, List<StockPickHistory>> {
        if (stkCds.isEmpty()) return emptyMap()
        val after = LocalDateTime.now().minusDays(STREAK_LOOKBACK_DAYS)
        return stockPickHistoryRepository
            .findByStkCdInAndPickDateAfterOrderByStkCdAscPickDateDesc(stkCds, after)
            .groupBy { it.stkCd }
    }

    private fun loadOperatingDates(): List<LocalDate> {
        val after = LocalDateTime.now().minusDays(STREAK_LOOKBACK_DAYS)
        return stockPickHistoryRepository
            .findDistinctPickDatesAfter(after)
            .distinct()
            .sortedDescending()
    }

    private fun currentLoginIdOrNull(): String? {
        val auth = SecurityContextHolder.getContext().authentication ?: return null
        if (!auth.isAuthenticated) return null
        if (auth.name == "anonymousUser") return null
        return auth.name
    }

    internal fun computeStreakDays(
        histories: List<StockPickHistory>,
        currentType: String,
        operatingDates: List<LocalDate>,
    ): Int {
        val camp = when (currentType) {
            "STRONG_BUY", "BUY" -> setOf("STRONG_BUY", "BUY")
            "STRONG_SELL", "SELL" -> setOf("STRONG_SELL", "SELL")
            else -> return 0
        }

        // 같은 날짜의 가장 늦은 시각 row 만 사용. 입력 정렬 순서에 의존하지 않도록 명시적으로 maxBy.
        val typeByDate: Map<LocalDate, String> = histories
            .groupBy { it.pickDate.toLocalDate() }
            .mapValues { (_, rows) -> rows.maxBy { it.pickDate }.type }

        var streak = 0
        for (opDate in operatingDates) {
            val type = typeByDate[opDate] ?: break
            if (type !in camp) break
            streak++
        }
        return streak
    }

    fun streamRecommendations(
        req: RecommendListStreamReq
    ) {
        kiwoomStreamClient.register(
            StreamEntry(
                market = StreamMarket.NXT,
                items = req.items,
                types = listOf("0B")
            )
        )
    }


    private fun setSchedulerSecurityContext() {
        val auth = UsernamePasswordAuthenticationToken(schedulerLoginId, null, emptyList())
        SecurityContextHolder.getContext().authentication = auth
    }
}
