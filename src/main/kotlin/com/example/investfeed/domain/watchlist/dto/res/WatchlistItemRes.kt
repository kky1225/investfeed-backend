package com.example.investfeed.domain.watchlist.dto.res

data class WatchlistItemRes(
    val id: Long,
    val stkCd: String,
    val stkNm: String,
    val stexTp: String? = null, // NULL: 국내, ND/NY/NA: 미국 거래소
    var curPrc: String? = null,
    var fluRt: String? = null,
    var preSig: String? = null,
    var mrktNm: String? = null, // 국내 시장명
)
