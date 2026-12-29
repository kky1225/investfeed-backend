package com.example.investfeed.domain.cryptowatchlist.dto.res

data class CryptoWatchlistItemRes(
    val id: Long,
    val market: String,
    val koreanName: String,
    var tradePrice: Double? = null,
    var signedChangeRate: Double? = null,
    var change: String? = null,
    var estimated: Boolean = false, // 원화 마켓에 없어 BTC·USDT 마켓 가격으로 추산한 코인
    var tradedAt: Long? = null, // 마지막 거래 시각(epoch ms). 추산한 코인만 값 존재
)
