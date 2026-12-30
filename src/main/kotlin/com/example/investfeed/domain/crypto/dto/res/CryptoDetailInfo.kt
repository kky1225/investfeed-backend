package com.example.investfeed.domain.crypto.dto.res

/** 가격은 모두 market 의 거래 화폐(KRW·BTC·USDT) 단위 */
data class CryptoDetailInfo(
    var market: String? = null,             // 실제로 조회한 마켓. 원화 마켓에 없는 코인은 요청한 KRW-XXX 대신 BTC-XXX·USDT-XXX
    var koreanName: String? = null,
    var englishName: String? = null,
    var tradePrice: Double? = null,         // null 이면 어느 마켓에도 없는 코인
    var openingPrice: Double? = null,
    var highPrice: Double? = null,
    var lowPrice: Double? = null,
    var prevClosingPrice: Double? = null,
    var change: String? = null,
    var signedChangeRate: Double? = null,
    var signedChangePrice: Double? = null,
    var accTradePrice24h: Double? = null,
    var accTradeVolume24h: Double? = null,
    var highest52WeekPrice: Double? = null,
    var highest52WeekDate: String? = null,
    var lowest52WeekPrice: Double? = null,
    var lowest52WeekDate: String? = null,
    var tradeDateTimeKst: String? = null,
    var krwRate: Double? = null,            // 거래 화폐 1개의 원화 가격 (원화 추산용). BTC·USDT 마켓만 값 존재
)
