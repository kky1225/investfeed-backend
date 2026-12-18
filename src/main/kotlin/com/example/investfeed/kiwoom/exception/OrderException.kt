package com.example.investfeed.kiwoom.exception

import com.example.investfeed.common.exception.ExternalApiException

class BuyOrderException() : ExternalApiException(code = "ORDER_0001", message = "매수 주문에 실패하였습니다.")
class SellOrderException() : ExternalApiException(code = "ORDER_0002", message = "매도 주문에 실패하였습니다.")
class CancelOrderException() : ExternalApiException(code = "ORDER_0003", message = "주문 취소에 실패하였습니다.")
class PendingOrderException() : ExternalApiException(code = "ORDER_0004", message = "미체결 조회에 실패하였습니다.")
class TradeFillsException() : ExternalApiException(code = "ORDER_0005", message = "체결내역 조회에 실패하였습니다.")
class TradeHistoryException() : ExternalApiException(code = "ORDER_0007", message = "거래내역 조회에 실패하였습니다.")

/** 주문 요청 후 결과를 알 수 없음(시간 초과·연결 끊김·서버 오류 5xx 등). 키움이 접수했을 수도 있다 */
class OrderResultUnknownException(cause: Throwable? = null) : ExternalApiException(code = "ORDER_0006", message = "주문 결과를 확인하지 못했습니다.", cause = cause)