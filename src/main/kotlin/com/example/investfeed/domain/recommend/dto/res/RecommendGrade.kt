package com.example.investfeed.domain.recommend.dto.res

/** 한 종목의 하루 추천 등급. 그날(T) 22시 추천 배치가 산출한 등급에 회원의 보정 지표 설정을 적용한 값 */
data class RecommendGrade(
    val date: String,   // 등급을 산출한 거래일 (yyyyMMdd)
    val type: String,   // STRONG_BUY / BUY / HOLD / SELL / STRONG_SELL
)
