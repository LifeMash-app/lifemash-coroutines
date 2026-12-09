package com.lifemash.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import kotlin.math.pow
import kotlin.time.Duration

/**
 * 상위 Flow가 예외로 실패하면 지수 백오프 지연 뒤에 최대 [maxAttempts]번까지 다시 수집합니다.
 *
 * 지연 시간은 `initialDelay * factor^attempt`로 계산하며 [maxDelay]를 넘지 않습니다.
 * 수집 코루틴이 취소되었거나 치명적 `Error`가 발생하면 [shouldRetry]를 부르지 않고 즉시 전파합니다.
 * 기본 [shouldRetry]는 [CancellationException]을 제외한 `Exception`만 재시도하며,
 * 업스트림 내부 타임아웃(`TimeoutCancellationException`)을 재시도하려면 [shouldRetry]에서 명시적으로 허용합니다.
 *
 * @throws IllegalArgumentException 인자 범위가 올바르지 않을 때 던집니다.
 */
public fun <T> Flow<T>.retryWithBackoff(
    maxAttempts: Int,
    initialDelay: Duration,
    maxDelay: Duration = Duration.INFINITE,
    factor: Double = 2.0,
    shouldRetry: (Throwable) -> Boolean = { it is Exception && it !is CancellationException },
): Flow<T> {
    require(maxAttempts >= 0) { "maxAttempts는 0 이상이어야 합니다. 입력값: $maxAttempts" }
    require(initialDelay >= Duration.ZERO) { "initialDelay는 0 이상이어야 합니다. 입력값: $initialDelay" }
    require(maxDelay >= initialDelay) {
        "maxDelay는 initialDelay 이상이어야 합니다. initialDelay=$initialDelay, maxDelay=$maxDelay"
    }
    require(factor.isFinite() && factor >= 1.0) { "factor는 1.0 이상의 유한한 수여야 합니다. 입력값: $factor" }

    return retryWhen { cause, attempt ->
        if (!currentCoroutineContext().isActive) return@retryWhen false
        if (cause is CancellationException && cause !is TimeoutCancellationException) return@retryWhen false
        if (cause is Error) return@retryWhen false
        if (attempt >= maxAttempts.toLong()) return@retryWhen false
        if (!shouldRetry(cause)) return@retryWhen false

        val backoffDelay = computeBackoffDelay(
            initialDelay = initialDelay,
            maxDelay = maxDelay,
            factor = factor,
            attempt = attempt,
        )
        delay(backoffDelay)
        true
    }
}

private fun computeBackoffDelay(
    initialDelay: Duration,
    maxDelay: Duration,
    factor: Double,
    attempt: Long,
): Duration {
    if (initialDelay == Duration.ZERO) return Duration.ZERO
    val multiplier = factor.pow(attempt.toDouble())
    if (multiplier.isInfinite()) return maxDelay
    return (initialDelay * multiplier).coerceAtMost(maxDelay)
}
