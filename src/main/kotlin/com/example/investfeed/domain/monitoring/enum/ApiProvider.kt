package com.example.investfeed.domain.monitoring.enum

/**
 * [label]: 모니터링 "외부 API" 탭에 보이는 이름
 * [logName]: 로그 문구의 출처 이름. 에러 로그 묶음 이름이 되므로(ExternalApiLogging) 바꾸면 이미 쌓인 로그와 묶음이 나뉜다
 */
enum class ApiProvider(val label: String, val logName: String, val dailyLimit: Long?) {
    KIWOOM("키움증권", "키움", null),
    TOSS("토스증권", "토스", null),
    UPBIT("Upbit", "업비트", null),
    BINANCE("Binance", "바이낸스", null),                            // 공개 시세 조회, IP당 분당 가중치 2,400 (일일 한도 없음)
    FRED("FRED", "FRED", null),
    ECOS("ECOS (한국은행)", "ECOS", null),                          // 공식 문서상 일일 한도 미공개 (rate limit 위주로 추정)
    FEAR_GREED("Fear & Greed", "Fear&Greed", null),
    NAVER_NEWS("Naver 뉴스 검색", "네이버 뉴스", 25_000),                // 일반 등급 25,000건/일 (Open API)
    NAVER_CRAWL("Naver (크롤링)", "네이버 지수", null),                  // 비공식 크롤링, 공식 한도 없음 (남용 시 IP 차단)
    PUBLIC_DATA_HOLIDAY("공공데이터 (휴일)", "공휴일", 10_000),       // 공공데이터포털 SpcdeInfoService /getRestDeInfo 10,000건/일
    PUBLIC_DATA_DIVIDEND("공공데이터 (주식배당)", "주식 배당", 10_000),  // 공공데이터포털 GetStocDiviInfoService 10,000건/일
    SEARCH_ETF("Search ETF", "ETF 분배금", null),                       // 비공식 사이트, 알려진 한도 없음
    PRESS_RELEASE("보도자료 RSS (한은·연준·국가데이터처)", "보도자료", null),       // 공개 구독용 피드, 공식 한도 없음
    TELEGRAM("Telegram 봇", "텔레그램", null),                       // 발송 한도는 채팅별 초당 1건 수준, 일일 한도 없음
}
