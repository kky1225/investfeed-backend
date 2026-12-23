package com.example.investfeed.binance.exception

import com.example.investfeed.common.exception.ExternalApiException

class BinanceApiException : ExternalApiException(code = "BINANCE_9999", message = "바이낸스 API 통신 오류가 발생하였습니다.")
class BinanceResponseException : ExternalApiException(code = "BINANCE_0001", message = "바이낸스 시세 조회에 실패하였습니다.")
