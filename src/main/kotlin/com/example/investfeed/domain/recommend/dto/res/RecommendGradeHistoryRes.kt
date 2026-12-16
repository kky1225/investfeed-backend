package com.example.investfeed.domain.recommend.dto.res

/** 한 종목의 추천 등급 이력. 추천 후보에 든 날만 있다(오래된 순) */
data class RecommendGradeHistoryRes(
    val grades: List<RecommendGrade>,
)
