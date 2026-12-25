package com.example.investfeed.global.ratelimit

import com.example.investfeed.domain.monitoring.enum.ApiProvider
import com.example.investfeed.domain.monitoring.service.ApiCallCounterService
import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.ClientRequest
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.ExchangeFilterFunction
import org.springframework.web.reactive.function.client.ExchangeFunction
import reactor.core.publisher.Mono
import java.time.Duration

/**
 * [RETRY_ATTR] 를 붙인 바이낸스 요청만 일시 장애(5xx·408·연결 실패·응답 시간 초과) 때 한 번 더 부른다.
 * 응답이 오기 시작한 뒤 본문에서 끊긴 것은 여기서 알 수 없어 재시도하지 않는다.
 * 하루 한 번만 만드는 브리핑용이다. 1분마다 도는 시세 수집은 다음 실행에서 다시 받으므로 붙이지 않는다.
 *
 * 첫 실패는 warn 만 남기고 마지막 결과는 그대로 넘긴다 → error 1건은 ApiCallMetricsFilter·BinanceFuturesClient 가 남긴다.
 * 429 는 다시 부르지 않는다 (한도를 넘긴 채 계속 부르면 바이낸스가 IP 를 차단한다).
 * 바이낸스는 호출 간격 제한이 없어 재시도 때 줄을 다시 서지 않는다
 */
@Component
class BinanceRetryFilter(
    private val apiCallCounterService: ApiCallCounterService,
) : ExchangeFilterFunction {

    private val log = KotlinLogging.logger {}

    override fun filter(request: ClientRequest, next: ExchangeFunction): Mono<ClientResponse> {
        if (request.attribute(RETRY_ATTR).orElse(false) != true) return next.exchange(request)

        val path = request.url().path
        // 첫 시도의 응답·실패를 한곳에서 갈라야 재시도에서 난 실패를 또 재시도하지 않는다
        return next.exchange(request).materialize().flatMap { first ->
            val error = first.throwable
            val response = first.get()
            when {
                error != null -> {
                    log.warn { "바이낸스 연결 실패 — 재시도: path=$path, ${error.javaClass.simpleName}: ${error.message}" }
                    retry(request, next)
                }
                response == null -> Mono.empty()
                isRetryableStatus(response.statusCode().value()) -> {
                    log.warn { "바이낸스 ${response.statusCode().value()} 수신 — 재시도: path=$path" }
                    // 버릴 본문을 비우다 끊겨도 재시도는 한다
                    response.releaseBody().onErrorComplete().then(Mono.defer { retry(request, next) })
                }
                else -> Mono.just(response)
            }
        }
    }

    private fun retry(request: ClientRequest, next: ExchangeFunction): Mono<ClientResponse> {
        apiCallCounterService.recordRetry(ApiProvider.BINANCE)
        apiCallCounterService.incrementAsync(ApiProvider.BINANCE)
        return Mono.delay(BACKOFF).then(Mono.defer { next.exchange(request) })
    }

    companion object {
        /** 요청 attribute: true 면 일시 장애 때 한 번 더 부른다 */
        const val RETRY_ATTR = "binance.retry"
        private const val REQUEST_TIMEOUT = 408
        private val BACKOFF: Duration = Duration.ofMillis(300)

        private fun isRetryableStatus(status: Int): Boolean = status == REQUEST_TIMEOUT || status >= 500
    }
}
