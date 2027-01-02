package com.example.investfeed.internal.assistant.tool

import java.time.LocalDateTime

data class ToolResponse<T>(
    val ok: Boolean,
    val data: T? = null,
    val error: String? = null,
    val candidates: List<StockCandidate>? = null,   // 종목 후보 복수
    val query: String? = null,                      // 후보를 낸 종목 검색어
    val asOf: LocalDateTime? = null,
    val source: String? = null,                     // 데이터 출처
) {
    companion object {
        fun <T> ok(data: T, source: String? = null, asOf: LocalDateTime = LocalDateTime.now()) = ToolResponse(ok = true, data = data, asOf = asOf, source = source)
        fun <T> fail(error: String, candidates: List<StockCandidate>? = null, query: String? = null) = ToolResponse<T>(ok = false, error = error, candidates = candidates, query = query)
    }
}

enum class StockMarket { KR, US, CRYPTO }

data class StockCandidate(
    val code: String, val name: String, val market: StockMarket,
    val similar: Boolean = false,   // 정확히 일치하지 않아 제안하는 후보 ("이 종목이 맞나요?")
    val tradeMarket: String? = null, // 코인만 — 화면에 보이는 실제 거래 마켓 (웹 검색과 같음). 고를 때 보내는 값은 code
)

/** 종목명 해석 결과 */
data class ResolvedStock(
    val code: String,          // 005930 / TLT / KRW-BTC
    val name: String,          // 목록형 표기 — 미국 ETF 는 티커 (UsEtfService.displayName 과 같은 규칙)
    val market: StockMarket,
    val stexTp: String? = null,   // 미국만 (ND/NY/NA)
    val fullName: String = name,  // 미국만 의미 있음 — 종목 마스터 이름 (ETF 도 풀네임)
    val etf: Boolean = false,
    val tradeMarket: String? = null, // 코인만 — 실제로 거래되는 마켓. 원화 마켓에 없는 코인은 BTC-XXX·USDT-XXX (code 는 그대로 KRW-XXX)
) {
    /**
     * 카드 제목 — 미국 종목 상세 페이지 제목과 같은 규칙: 이름만 (ETF 도 풀네임). 티커는 화면이 제목 옆 회색 칸으로 따로 그린다 (2026-12-04).
     * 국내·코인은 이름 그대로 (fullName 기본값이 name)
     */
    val title: String get() = fullName

    /** 코인 시세를 조회할 마켓과 그 거래 화폐 (KRW·BTC·USDT) */
    val coinMarket: String get() = tradeMarket ?: code
    val coinCurrency: String get() = coinMarket.substringBefore('-')

    /** 원화 마켓에 없고 BTC·USDT 마켓에만 있는 코인인지 */
    val noKrwMarket: Boolean get() = market == StockMarket.CRYPTO && coinCurrency != "KRW"

    val link: String get() = when (market) {
        StockMarket.KR -> "/stock/detail/$code"
        StockMarket.US -> "/us-stock/detail/$stexTp/$code"
        StockMarket.CRYPTO -> "/crypto/detail/$code"
    }
    /** 알림·보유 테이블의 자산 코드 (국내 _AL, 미국 _US, 코인 그대로) */
    val assetCode: String get() = when (market) {
        StockMarket.KR -> "${code}_AL"
        StockMarket.US -> "${code}_US"
        StockMarket.CRYPTO -> code
    }
}

/** 표시 도구 결과 — 카드 참조만 */
data class CardRef(val cardRef: String, val kind: String)

/** 도구 인자 오류·종목 미확정. 컨트롤러가 fail 봉투로 바꾼다 */
class ToolException(message: String, val candidates: List<StockCandidate>? = null, val query: String? = null) : RuntimeException(message)
