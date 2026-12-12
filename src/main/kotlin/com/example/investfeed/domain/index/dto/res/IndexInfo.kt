package com.example.investfeed.domain.index.dto.res

data class IndexInfo(
    var indsCd: String? = null, // 지수코드
    var indsNm: String? = null, // 지수명
    var curPrc: String? = null, // 현재가
    var predPreSig: String? = null, // 전일대비기호
    var predPre: String? = null, // 전일대비
    var fluRt: String? = null, // 등락률
    var trdeQty: String? = null, // 거래량
    var trdePrica: String? = null, // 거래대금
    var highPric: String? = null, // 고가
    var openPric: String? = null, // 시가
    var lowPric: String? = null, // 저가
    var _250hgst: String? = null, // 250최고
    var _250lwst: String? = null, // 250최저
    var dt: String? = null, // 시세 기준 일자(yyyyMMdd). 차트 종류와 상관없이 마지막 거래일
    var tmN: String? = null, // 시간
    var indNetprps: String? = null, // 개인순매수
    var frgnrNetprps: String? = null, // 외국인순매수
    var orgnNetprps: String? = null, // 기관계순매수
    var dfrtTrdeNetprps: String? = null, // 프로그램 차익 순매수
    var ndiffproTrdeNetprps: String? = null, // 프로그램 비차익 순매수
    var allNetprps: String? = null, // 프로그램 전체 순매수
)