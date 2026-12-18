package com.example.investfeed.common.util

import com.example.investfeed.common.exception.AlreadyLogged
import mu.KLogger

/*
 * 실패 1건에 error 로그 1건 원칙.
 * - 처음 알아챈 곳이 error 1건을 남긴다: 연결 실패는 ApiCallMetricsFilter, HTTP 오류는 logHttpError,
 *   return_code 는 apiResponseError, 응답 해석 실패는 호출 클래스의 apiFailure (외부 API 용은 모두 ExternalApiLogging.kt).
 * - 그 뒤로는 AlreadyLogged 표시가 있는 예외(ExternalApiException 계열)로 넘기고, 받은 곳은 warn 으로만 남긴다 (error_log 에 저장되지 않음).
 * - DB 오류·NPE·기록 없이 던진 InvestFeedException 등 아직 아무도 기록하지 않은 예외는 받은 곳에서 error 로 남긴다.
 */

/** 이미 기록된 실패인지. AlreadyLogged 표시가 원인 사슬 어디에든 있으면 기록된 것으로 본다 */
fun Throwable.isAlreadyLogged(): Boolean =
    generateSequence(this) { it.cause }.take(10).any { it is AlreadyLogged }

/** 넘겨받은 예외를 기록한다. 이미 기록된 실패면 warn, 처음 보는 예외면 error(스택 포함) */
fun KLogger.failure(e: Throwable, msg: () -> String) {
    if (e.isAlreadyLogged()) {
        warn { "${msg()}: ${e.javaClass.simpleName}: ${e.message}" }
    } else {
        error(e) { msg() }
    }
}
