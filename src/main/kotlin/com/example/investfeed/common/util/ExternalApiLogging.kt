package com.example.investfeed.common.util

import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.fasterxml.jackson.core.JacksonException
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import mu.KLogger
import mu.KotlinLogging
import org.springframework.core.codec.CodecException
import org.springframework.dao.DataAccessException
import org.springframework.web.reactive.function.UnsupportedMediaTypeException
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.springframework.web.reactive.function.client.WebClientResponseException
import org.xml.sax.SAXException
import java.io.IOException
import java.net.URI
import java.time.DateTimeException
import java.util.concurrent.TimeoutException

/*
 * 외부 API 오류 로그의 문구는 모두 "{출처} API {종류}: {값}" 이다 (예: "키움 API 응답 오류: api=stockInfo, return_code=1700").
 * 모니터링의 에러 묶음은 콜론 앞만 보고, 이 형식이면 Logger 가 달라도 한 묶음으로 본다(ErrorLogGroupQuery).
 * 그래서 API 이름·코드·시간처럼 건마다 다른 값은 반드시 콜론 뒤에 둔다.
 */

private val log = KotlinLogging.logger {}

/** 외부 API 실패의 종류. 문구를 바꾸면 이미 쌓인 로그와 묶음이 나뉜다 */
enum class ExternalApiErrorKind(val label: String) {
    /** 응답을 받지 못함 (끊김·시간 초과) */
    CONNECTION("연결 실패"),

    /** 200번대가 아닌 상태 코드 (302 같은 이동 응답 포함) */
    HTTP("HTTP 오류"),

    /** 200번대인데 오류 코드가 들었거나, 비었거나, 필요한 항목이 빠짐 */
    RESPONSE("응답 오류"),

    /** 응답 형식이 예상과 다름 (JSON 대신 HTML 등) */
    PARSE("해석 실패"),

    /** 그 밖 (우리 코드 버그, 내부 저장소 오류 등) */
    UNKNOWN("처리 실패"),
}

/** 같은 출처라도 시세 조회 오류에 묻히면 안 돼 따로 묶는 API */
enum class ExternalApiArea(val label: String?) {
    GENERAL(null),

    /** 매수·매도·취소 (미체결·잔고 조회는 GENERAL) */
    ORDER("주문"),

    /** 토큰 발급. 실패하면 그 증권사 조회가 모두 막힌다 */
    TOKEN("토큰"),
    ;

    companion object {
        private val KIWOOM_ORDER_API_ID_PREFIXES = listOf("kt10", "kt5000")   // kt5002x·3x·75 는 금현물 계좌 조회
        private const val TOKEN_PATH = "/oauth2/token"

        fun isKiwoomOrder(apiId: String?): Boolean =
            apiId != null && KIWOOM_ORDER_API_ID_PREFIXES.any { apiId.startsWith(it) }

        fun of(uri: URI, apiId: String?): ExternalApiArea = when {
            isKiwoomOrder(apiId) -> ORDER
            uri.path.orEmpty().endsWith(TOKEN_PATH) -> TOKEN
            else -> GENERAL
        }
    }
}

/** 로그의 콜론 앞부분. 예: "키움 주문 API 응답 오류" */
fun externalApiErrorTitle(
    provider: ApiProvider,
    kind: ExternalApiErrorKind,
    area: ExternalApiArea = ExternalApiArea.GENERAL,
): String = listOfNotNull(provider.logName, area.label, "API", kind.label).joinToString(" ")

/** [externalApiErrorTitle] 이 만드는 문구 전부와 맞는 정규식. 묶음 쿼리(PostgreSQL)와 Kotlin 양쪽에서 쓰므로 공통 문법만 쓴다 */
val EXTERNAL_API_ERROR_TITLE_PATTERN: String = run {
    val providers = ApiProvider.entries.joinToString("|") { it.logName }
    val areas = ExternalApiArea.entries.mapNotNull { it.label }.joinToString("") { " $it|" }   // 끝의 빈 갈래 = 구분 없음
    val kinds = ExternalApiErrorKind.entries.joinToString("|") { it.label }
    "^($providers)($areas) API ($kinds)$"
}

/** 예외로 실패의 종류를 정한다. 원인 사슬 전체를 본다 */
fun Throwable.externalApiErrorKind(): ExternalApiErrorKind {
    val chain = generateSequence(this) { it.cause }.take(10).toList()
    return when {
        // Redis·DB 오류도 원인에 IOException·시간 초과가 들어 있어 먼저 거른다
        chain.any { it is DataAccessException } -> ExternalApiErrorKind.UNKNOWN
        chain.any { it is WebClientRequestException } -> ExternalApiErrorKind.CONNECTION
        chain.any { it is WebClientResponseException && !it.statusCode.is2xxSuccessful } -> ExternalApiErrorKind.HTTP
        chain.any { it.isEmptyOrMissingField() } -> ExternalApiErrorKind.RESPONSE
        // JacksonException 은 IOException 이라 연결 실패보다 먼저 본다
        chain.any {
            it is CodecException || it is JacksonException || it is UnsupportedMediaTypeException ||
                it is SAXException || it is DateTimeException || it is NumberFormatException
        } -> ExternalApiErrorKind.PARSE
        chain.any { it is IOException || it is TimeoutException || it is io.netty.handler.timeout.TimeoutException } ->
            ExternalApiErrorKind.CONNECTION
        else -> ExternalApiErrorKind.UNKNOWN
    }
}

/**
 * 빈 본문이거나 필수 항목이 없는 JSON. 형식이 깨진 것과 같은 예외로 오므로 Jackson 문구로 구분한다
 * (문구가 바뀌면 "해석 실패"로 남을 뿐 기록이 빠지지는 않는다)
 */
private fun Throwable.isEmptyOrMissingField(): Boolean =
    this is MismatchedInputException && originalMessage.orEmpty().let {
        it.startsWith("No content to map") || "due to missing (therefore NULL) value" in it
    }

/**
 * HTTP 오류 1건을 error 로 남긴다. 모든 외부 API 클라이언트의 onStatus 에서 쓴다.
 * 주문·토큰 API 는 요청(api-id·경로)을 보고 스스로 구분한다.
 * [asWarn]: 호출부가 실패를 모아 error 1건으로 따로 남기는 경우(여러 건 동시 조회 등)에만 true
 * [secrets]: 요청 주소에 들어간 API 키·토큰. 로그에서 *** 로 가린다 (ECOS 경로, FRED·공공데이터 쿼리 등)
 * [detail]: 출처 안에서 더 나눠 적을 값 (보도자료의 기관 등)
 */
fun ClientResponse.logHttpError(
    provider: ApiProvider,
    asWarn: Boolean = false,
    secrets: List<String> = emptyList(),
    detail: String? = null,
) {
    val req = request()
    val apiId = req.headers.getFirst("api-id")
    val uri = secrets.filter { it.isNotBlank() }.fold(req.uri.toString()) { acc, secret -> acc.replace(secret, "***") }

    val title = externalApiErrorTitle(provider, ExternalApiErrorKind.HTTP, ExternalApiArea.of(req.uri, apiId))
    val message = "$title: " + (detail?.let { "$it, " } ?: "") + "status=${statusCode()}, ${req.method} $uri" +
        (apiId?.let { ", api-id=$it" } ?: "")
    if (asWarn) log.warn { message } else log.error { message }
}

/** 200번대 응답인데 오류 코드가 들었거나 비었거나 항목이 빠진 경우. 호출 클래스가 예외를 던지기 전에 error 1건을 남긴다 */
fun KLogger.apiResponseError(
    provider: ApiProvider,
    area: ExternalApiArea = ExternalApiArea.GENERAL,
    detail: () -> String,
) = error { "${externalApiErrorTitle(provider, ExternalApiErrorKind.RESPONSE, area)}: ${detail()}" }

/**
 * 외부 API 호출 클래스의 마지막 catch 에서 쓴다. 종류(HTTP 오류·해석 실패 등)는 예외를 보고 정한다.
 * 연결 실패(WebClientRequestException)는 ApiCallMetricsFilter 가 이미 error 1건을 남겼으므로 warn,
 * 이미 기록된 실패도 warn, 그 밖(응답 해석 실패 등)은 여기서 error 1건.
 * 필터가 없는 WebClient·HttpURLConnection 에는 쓰지 말 것 (연결 실패가 0건이 된다).
 *
 * [secretInUrl]: URL 에 API 키가 들어가는 클라이언트(ECOS·FRED·공공데이터). WebClient 예외의 메시지·스택(checkpoint)에
 * 요청 URL 이 붙으므로 메시지·스택 없이 예외 종류만 남긴다. 이때 던지는 예외에도 cause 를 넣지 말 것
 * [detail]: 어떤 API 인지와 요청 값 ("api=stockInfo, stkCd=005930")
 */
fun KLogger.apiFailure(
    e: Throwable,
    provider: ApiProvider,
    area: ExternalApiArea = ExternalApiArea.GENERAL,
    secretInUrl: Boolean = false,
    detail: () -> String,
) {
    val kind = e.externalApiErrorKind()
    val status = generateSequence(e) { it.cause }.take(10).filterIsInstance<WebClientResponseException>().firstOrNull()
        ?.let { ", status=${it.statusCode.value()}" } ?: ""
    val message = "${externalApiErrorTitle(provider, kind, area)}: ${detail()}$status, ${e.javaClass.simpleName}"

    val alreadyLogged = e is WebClientRequestException || e.isAlreadyLogged()
    when {
        secretInUrl -> if (alreadyLogged) warn { message } else error { message }
        alreadyLogged -> warn { "$message: ${e.message}" }
        else -> error(e) { message }
    }
}
