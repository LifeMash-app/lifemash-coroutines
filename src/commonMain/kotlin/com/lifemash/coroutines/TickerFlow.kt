package com.lifemash.coroutines

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration

/**
 * [initialDelay]가 지난 뒤부터 [interval] 간격으로 [Unit]을 방출하는 콜드 Flow를 만듭니다.
 *
 * 수집을 시작할 때마다 타이머를 새로 시작하며, 수집이 취소되거나 종료되면 타이머도 함께 멈춥니다.
 *
 * @throws IllegalArgumentException [interval]이 0 이하이거나 [initialDelay]가 음수일 때 던집니다.
 */
public fun tickerFlow(
    interval: Duration,
    initialDelay: Duration = Duration.ZERO,
): Flow<Unit> {
    require(interval > Duration.ZERO) { "interval은 0보다 커야 합니다. 입력값: $interval" }
    require(initialDelay >= Duration.ZERO) { "initialDelay는 0 이상이어야 합니다. 입력값: $initialDelay" }

    return flow {
        if (initialDelay > Duration.ZERO) {
            delay(initialDelay)
        }
        while (true) {
            emit(Unit)
            delay(interval)
        }
    }
}
