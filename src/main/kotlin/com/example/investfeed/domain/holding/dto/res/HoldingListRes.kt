package com.example.investfeed.domain.holding.dto.res

data class HoldingListRes(
    val totPurAmt: String, // 총매입금액
    val totEvltAmt: String, // 총평가금액
    val totEvltPl: String, // 총평가손익금액
    val totPrftRt: String, // 총수익률(%)
    val balance: String = "0", // 계좌 잔액(예수금)
    val balanceUsd: String? = null,
    val balanceUsdKrw: String? = null,
    val holdingList: List<HoldingItem>,
    val estimateEnabled: Boolean? = null, // 추산 금액 포함 설정. 코인 보유만 값 존재
)

data class HoldingItem(
    val id: Long = 0, // MemberHolding ID (DnD 정렬용)
    val stkCd: String, // 종목번호
    val stkNm: String, // 종목명
    val curPrc: String, // 현재가
    val purPric: String, // 매입가
    val purAmt: String, // 매입금액
    val evltAmt: String, // 평가금액
    val evltvPrft: String, // 평가손익
    val prftRt: String, // 수익률(%)
    val rmndQty: String, // 보유수량
    val possRt: String, // 보유비중(%)
    val predClosePric: String, // 전일종가
    val dayPl: String = "0", // 당일 손익(원). 증권사 API가 직접 제공하는 경우 사용(예: 토스), 미제공 시 0
    val stexTp: String? = null, // 거래소구분 NA:AMEX, ND:NASDAQ, NY:NYSE. 미국 종목만 값 존재(국내는 null)
    val usStkCd: String? = null, // 미국 상세 조회용 티커(stkCd 의 _US 접미사 제외). 미국 종목만 값 존재
    val curPrcUsd: String? = null, // 현재가 (USD)
    val purPricUsd: String? = null, // 매입단가 (USD)
    val evltAmtUsd: String? = null, // 평가금액 (USD)
    val evltvPrftUsd: String? = null, // 평가손익 (USD)
    val sessionLabel: String? = null, // 미국 데이·프리·애프터마켓 (토스 연동 회원만)
    val regularClose: Double? = null, // 장구분 등락률 기준 정규장 종가 (USD)
    val noQuote: Boolean = false, // 원화 시세가 없는 코인. 가격 칸은 "-" 로 보여 주고 합계에서 뺀다
    val noMarket: Boolean = false, // 어느 마켓에도 없어 상세 화면을 열 수 없는 코인. 추산을 꺼서 시세가 없는 코인은 false
    val estimated: Boolean = false, // 원화 마켓에 없어 BTC·USDT 마켓 가격으로 추산한 코인
    val tradedAt: Long? = null, // 마지막 거래 시각(epoch ms). 추산한 코인만 값 존재
    val purCurrency: String? = null, // 원화가 아닌 돈으로 산 코인의 매입 화폐(BTC·USDT). 매입가·매입금액·평가손익은 "-", 수익률은 이 화폐 기준
)
