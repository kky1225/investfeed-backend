package com.example.investfeed.global.ratelimit

import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.ClientRequest
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.ExchangeFilterFunction
import org.springframework.web.reactive.function.client.ExchangeFunction
import reactor.core.publisher.Mono
import java.time.Duration

/**
 * 외부 API 호출 간격 제한. 줄(RateLimitPolicy)과 대기 계산(MinIntervalRateLimiter)은 이 클래스에서만 부른다.
 *
 * 재시도 필터는 이 필터보다 안쪽에 있어(ExternalWebClientFactory 참고) 재시도가 이 필터를 다시 지나지 않으므로,
 * 키움·FRED 재시도는 [awaitSlot] 으로 다시 줄을 선다 (토스 재시도는 Retry-After 대기만 하고, 한도 소진 때 [holdLanes] 를 쓴다).
 */
@Component
class RateLimitExchangeFilter(
    private val limiter: MinIntervalRateLimiter,
    private val policy: RateLimitPolicy,
    private val props: RateLimitProperties,
) : ExchangeFilterFunction {

    private val log = KotlinLogging.logger {}

    override fun filter(request: ClientRequest, next: ExchangeFunction): Mono<ClientResponse> =
        awaitSlot(request).then(Mono.defer { next.exchange(request) })

    /** 이 요청이 설 줄마다 자리를 잡고, 그중 가장 늦은 차례까지 기다린다 (구독할 때 자리를 잡는다) */
    fun awaitSlot(request: ClientRequest): Mono<Void> = Mono.defer {
        val rules = policy.resolve(request)
        val delayMs = rules.maxOfOrNull { limiter.reserve(it.key, it.intervalMs) } ?: 0L

        if (delayMs <= 0) {
            Mono.empty()
        } else {
            if (props.logDelaysOverMs > 0 && delayMs > props.logDelaysOverMs) {
                log.debug { "rate-limit 대기 ${delayMs}ms: ${rules.joinToString { it.key }}" }
            }
            Mono.delay(Duration.ofMillis(delayMs)).then()
        }
    }

    /** 이 요청이 서는 줄을 [holdMs] 동안 막는다 (토스가 남은 한도 0을 알려 줄 때) */
    fun holdLanes(request: ClientRequest, holdMs: Long) {
        policy.resolve(request).forEach { limiter.holdFor(it.key, holdMs) }
    }
}
