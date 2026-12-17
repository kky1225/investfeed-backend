package com.example.investfeed.global.constant

/**
 * 프로젝트에서 사용하는 Redis key prefix 목록.
 *
 * 각 서비스는 이 enum 을 참조하여 key 를 생성하고,
 * 모니터링 페이지는 `values()` 로 전체 prefix 를 순회해 캐시 현황을 집계한다.
 *
 * 새로운 Redis 캐시/상태가 추가되면 반드시 이 enum 에 항목을 추가해야
 * 관리자 페이지에서 자동으로 추적된다.
 */
enum class RedisKeyPrefix(
    val prefix: String,
    val description: String,
) {
    ECONOMIC_CALENDAR("ECON:", "경제 캘린더 캐시"),
    MARKET_INDEX("market-index:", "주요 시장 지수 캐시"),
    MARKET_MACRO("market-macro:", "코스피/코스닥 매크로 보정용 실시간 시그널 캐시"),
    NEWS("NEWS:", "네이버 뉴스 캐시"),
    INVESTOR_CLOSE_MARKET("investor:closeMarket:", "투자자별 장마감 데이터 캐시"),
    STOCK_INVESTOR_FLOW("stock:investor_flow:", "차트 수급 지표 최근 페이지 (종목별, 장중·확정 대기는 그 분 동안, 22:00 이후는 다음 거래일 NXT 시작까지)"),
    KIWOOM_ACCESS_TOKEN("kiwoom:access_token:", "키움 OAuth access token"),
    KIWOOM_ACCESS_TOKEN_LOCK("lock:kiwoom:access_token:", "키움 OAuth access token 갱신 락"),
    TOSS_ACCESS_TOKEN("toss:access_token:", "토스 OAuth access token"),
    TOSS_ACCESS_TOKEN_LOCK("lock:toss:access_token:", "토스 OAuth access token 갱신 락"),
    US_REGULAR_CLOSE("us:regular_close:", "미국 종목 정규장 공식 종가 (토스 일봉, 종목·거래일별)"),
    ETF_DIVIDEND_FETCH("etf_dividend:fetch:", "ETF 분배금 외부 수집 상태 (성공 시 그날 자정까지, 실패 시 10분 동안 다시 부르지 않음)"),
    PRE_AUTH_TOKEN("PRE_AUTH:", "TOTP 등록 전 임시 토큰"),
    PRE_AUTH_SECRET("PRE_AUTH_SECRET:", "TOTP 등록 전 임시 secret"),
    PRE_AUTH_SECONDARY_SETUP("PRE_AUTH_SEC_SETUP:", "TOTP 를 통과하고 2차 비밀번호 첫 설정을 기다리는 로그인 (값=loginId)"),
    SECONDARY_AUTH("SEC_AUTH:", "관리자 2차 인증 세션"),
    REFRESH_TOKEN("RT:", "JWT refresh token"),
    REFRESH_ROTATE("RTROT:", "JWT refresh token 재발급 유예 매핑"),
    REFRESH_RETIRED("RTRET:", "로그인·로그아웃으로 폐기된 JWT refresh token (값=폐기 사유)"),
    BLACKLIST("BL:", "JWT access token 블랙리스트"),
    API_CALL("api_call:", "외부 API 일별 호출 카운터"),
    API_CALL_HEALTH("api_call_health:", "외부 API 일별 실패·재시도·응답 시간"),
    ASSISTANT("ASSISTANT:", "AI 비서 상태 (카드·채팅 세션·지수 알림·텔레그램·요청 횟수·월 비용 누계). 무효화하면 이번 달 비용 한도도 처음부터 다시 셈"),
}
