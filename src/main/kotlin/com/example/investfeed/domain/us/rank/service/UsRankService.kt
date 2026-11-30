package com.example.investfeed.domain.us.rank.service

import com.example.investfeed.domain.us.rank.dto.req.UsRankListReq
import com.example.investfeed.domain.us.rank.dto.req.UsStockStreamReq
import com.example.investfeed.domain.us.rank.dto.res.UsRankListItem
import com.example.investfeed.domain.us.rank.dto.res.UsRankListRes
import com.example.investfeed.domain.us.stock.service.UsEtfService
import com.example.investfeed.domain.us.stock.service.UsSessionBaseService
import kotlinx.coroutines.runBlocking
import com.example.investfeed.kiwoom.socket.KiwoomStreamClient
import com.example.investfeed.toss.socket.TossStreamClient
import com.example.investfeed.kiwoom.socket.dto.KiwoomUsStreamItem
import com.example.investfeed.kiwoom.socket.dto.StreamEntry
import com.example.investfeed.kiwoom.socket.dto.StreamMarket
import com.example.investfeed.kiwoom.us.rank.client.UsRankClient
import com.example.investfeed.kiwoom.us.rank.dto.req.KiwoomUsStockTradeValueListReq
import com.example.investfeed.kiwoom.us.rank.dto.req.KiwoomUsStockTradeVolumeListReq
import com.example.investfeed.kiwoom.us.rank.dto.req.KiwoomUsSurgeTradeVolumeListReq
import org.springframework.stereotype.Service

@Service
class UsRankService(
    private val kiwoomStreamClient: KiwoomStreamClient,
    private val tossStreamClient: TossStreamClient,
    private val usRankClient: UsRankClient,
    private val usEtfService: UsEtfService,
    private val usSessionBaseService: UsSessionBaseService,
) {

    /** 순위는 키움 그대로. 토스 연동 회원은 실시간이 토스 기준이라 첫 등락률도 같은 기준으로 맞춘다 */
    fun listUsRanks(
        req: UsRankListReq
    ): UsRankListRes {
        val res = fetchUsRanks(req)
        val items = res.rankList.orEmpty().filter { it.stkCd != null }
        val changes = runBlocking {
            usSessionBaseService.streamPriceChanges(items.associate { it.stkCd!! to it.curPrc?.trimStart('+', '-')?.toDoubleOrNull() })
        }
        items.forEach { item -> changes[item.stkCd]?.let { item.fluRt = it.fluRt } }
        return res
    }

    private fun fetchUsRanks(
        req: UsRankListReq
    ): UsRankListRes {
        when (req.type) {
            "0" -> {
                val kiwoomUsStockTradeValueListRes = usRankClient.usStockTradeValueList(
                    req = KiwoomUsStockTradeValueListReq(
                        stex_tp = "0",
                        inds_cd = "",
                        stk_tp = "0",
                        trde_qty_tp = "0",
                        stk_cnd = "0",
                        pric_cnd = "0",
                        trde_prica_cnd = "0"
                    )
                )

                val rows = kiwoomUsStockTradeValueListRes.result_list.orEmpty()
                val etfTickers = usEtfService.etfTickers(rows.mapNotNull { it.stk_cd })

                return UsRankListRes(
                    return_code = kiwoomUsStockTradeValueListRes.return_code,
                    return_msg = kiwoomUsStockTradeValueListRes.return_msg,
                    rankList = rows.map {
                        UsRankListItem(
                            stkCd = it.stk_cd,
                            stexTp = it.stex_tp,
                            rank = it.rank,
                            stkNm = usEtfService.displayName(it.stk_cd, it.stk_nm, etfTickers),
                            fluRt = it.flu_rt,
                            curPrc = it.cur_prc,
                            trdePrica = it.trde_prica,
                        )
                    }
                )
            }
            "1" -> {
                val kiwoomUsStockTradeVolumeListRes = usRankClient.usStockTradeVolumeList(
                    req = KiwoomUsStockTradeVolumeListReq(
                        stex_tp = "0",
                        inds_cd = "",
                        stk_tp = "0",
                        trde_qty_tp = "0",
                        qry_tp = "0",
                        stk_cnd = "0",
                        pric_cnd = "0",
                        trde_prica_cnd = "0"
                    )
                )

                val rows = kiwoomUsStockTradeVolumeListRes.result_list.orEmpty()
                val etfTickers = usEtfService.etfTickers(rows.mapNotNull { it.stk_cd })

                return UsRankListRes(
                    return_code = kiwoomUsStockTradeVolumeListRes.return_code,
                    return_msg = kiwoomUsStockTradeVolumeListRes.return_msg,
                    rankList = rows.map {
                        UsRankListItem(
                            stkCd = it.stk_cd,
                            stexTp = it.stex_tp,
                            rank = it.rank,
                            stkNm = usEtfService.displayName(it.stk_cd, it.stk_nm, etfTickers),
                            fluRt = it.flu_rt,
                            curPrc = it.cur_prc,
                            trdePrica = it.acc_trde_qty,
                        )
                    }
                )
            }
            else -> {
                val kiwoomUsSurgeTradeVolumeListRes = usRankClient.usStockSurgeTradeVolumeList(
                    req = KiwoomUsSurgeTradeVolumeListReq(
                        stex_tp = "0",
                        inds_cd = "",
                        tm = "5",
                        stk_tp = "0",
                        stk_cnd = "0",
                        pric_cnd = "0",
                        trde_prica_cnd = "0",
                        trde_qty_tp = "0"
                    )
                )

                val rows = kiwoomUsSurgeTradeVolumeListRes.result_list.orEmpty()
                val etfTickers = usEtfService.etfTickers(rows.mapNotNull { it.stk_cd })

                return UsRankListRes(
                    return_code = kiwoomUsSurgeTradeVolumeListRes.return_code,
                    return_msg = kiwoomUsSurgeTradeVolumeListRes.return_msg,
                    rankList = rows.map {
                        UsRankListItem(
                            stkCd = it.stk_cd,
                            stexTp = it.stex_tp,
                            rank = it.rank,
                            stkNm = usEtfService.displayName(it.stk_cd, it.stk_nm, etfTickers),
                            fluRt = it.flu_rt,
                            curPrc = it.cur_prc,
                            trdePrica = it.sdnin_rt,
                        )
                    }
                )
            }
        }
    }

    fun streamUsStocks(
        req: UsStockStreamReq
    ) {
        // 토스로 받는 종목만 빼고 나머지(토스 코드나 기준 종가가 없는 종목)는 키움으로 받는다
        val byToss = tossStreamClient.register(req.items.map { it.stkCd })
        val usItems = req.items.filterNot { it.stkCd in byToss }
        kiwoomStreamClient.register(
            StreamEntry(
                market = StreamMarket.US,
                items = usItems.map { KiwoomUsStreamItem(jmcode = it.stkCd, stex_tp = it.stexTp) },
                types = listOf("FE")
            )
        )
    }
}
