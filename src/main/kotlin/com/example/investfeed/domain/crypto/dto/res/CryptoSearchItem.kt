package com.example.investfeed.domain.crypto.dto.res

data class CryptoSearchItem(
    val market: String,         // 저장·이동에 쓰는 코드. 원화 마켓에 없는 코인도 KRW-XXX
    val tradeMarket: String,    // 실제로 거래되는 마켓. 원화 마켓에 없는 코인은 BTC-XXX·USDT-XXX
    val koreanName: String,
    val englishName: String,
)
