package com.lifemash.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RetryWithBackoffTest {
    @Test
    fun `일시적 실패 뒤 지수 백오프 지연을 거쳐 성공하면 값을 전달한다`() = runTest {
        // 준비
        val attemptTimes = mutableListOf<Long>()
        var attempts = 0
        val source = flow {
            attempts += 1
            attemptTimes += currentTime
            if (attempts <= 3) {
                throw IllegalStateException("시도 $attempts 실패")
            }
            emit("성공")
        }.retryWithBackoff(
            maxAttempts = 3,
            initialDelay = 100.milliseconds,
            factor = 2.0,
        )

        // 실행
        val value = source.single()

        // 검증
        val expectedTimes = listOf(0L, 100L, 300L, 700L)
        assertEquals("성공", value)
        assertEquals(expectedTimes, attemptTimes)
    }

    @Test
    fun `지연 시간이 maxDelay를 넘으면 maxDelay로 제한한다`() = runTest {
        // 준비
        val attemptTimes = mutableListOf<Long>()
        var attempts = 0
        val source = flow {
            attempts += 1
            attemptTimes += currentTime
            if (attempts <= 4) {
                throw IllegalStateException("실패 $attempts")
            }
            emit("완료")
        }.retryWithBackoff(
            maxAttempts = 4,
            initialDelay = 100.milliseconds,
            maxDelay = 250.milliseconds,
            factor = 2.0,
        )

        // 실행
        val value = source.single()

        // 검증
        val expectedTimes = listOf(0L, 100L, 300L, 550L, 800L)
        assertEquals("완료", value)
        assertEquals(expectedTimes, attemptTimes)
    }

    @Test
    fun `maxAttempts를 모두 소진하면 마지막 예외를 그대로 전파한다`() = runTest {
        // 준비
        var attempts = 0
        val source = flow<Int> {
            attempts += 1
            throw IllegalStateException("실패-$attempts")
        }.retryWithBackoff(
            maxAttempts = 2,
            initialDelay = 50.milliseconds,
        )

        // 실행
        val thrown = assertFailsWith<IllegalStateException> {
            source.collect()
        }

        // 검증
        assertEquals(3, attempts)
        assertEquals("실패-3", thrown.message)
        assertEquals(150L, currentTime)
    }

    @Test
    fun `maxAttempts가 0이면 재시도 없이 즉시 예외를 전파한다`() = runTest {
        // 준비
        var attempts = 0
        var shouldRetryCalled = false
        val source = flow<Int> {
            attempts += 1
            throw IllegalStateException("즉시 실패")
        }.retryWithBackoff(
            maxAttempts = 0,
            initialDelay = 100.milliseconds,
            shouldRetry = {
                shouldRetryCalled = true
                true
            },
        )

        // 실행
        val thrown = assertFailsWith<IllegalStateException> {
            source.collect()
        }

        // 검증
        assertEquals(1, attempts)
        assertEquals("즉시 실패", thrown.message)
        assertEquals(0L, currentTime)
        assertEquals(false, shouldRetryCalled)
    }

    @Test
    fun `shouldRetry가 false를 반환하면 지연 없이 즉시 예외를 전파한다`() = runTest {
        // 준비
        var attempts = 0
        val source = flow<Int> {
            attempts += 1
            if (attempts == 1) {
                throw IllegalStateException("일시 오류")
            }
            throw IllegalArgumentException("재시도 불가")
        }.retryWithBackoff(
            maxAttempts = 5,
            initialDelay = 100.milliseconds,
            shouldRetry = { it is IllegalStateException },
        )

        // 실행
        val thrown = assertFailsWith<IllegalArgumentException> {
            source.collect()
        }

        // 검증
        assertEquals(2, attempts)
        assertEquals("재시도 불가", thrown.message)
        assertEquals(100L, currentTime)
    }

    @Test
    fun `기본 shouldRetry는 CancellationException과 TimeoutCancellationException과 Error를 재시도하지 않는다`() = runTest {
        // 준비
        var plainCancelAttempts = 0
        var timeoutAttempts = 0
        var errorAttempts = 0
        var errorShouldRetryCalls = 0

        val cancelSource = flow<Int> {
            plainCancelAttempts += 1
            throw CancellationException("상위 취소")
        }.retryWithBackoff(
            maxAttempts = 3,
            initialDelay = 100.milliseconds,
        )

        val timeoutSource = flow<Int> {
            timeoutAttempts += 1
            withTimeout(50.milliseconds) {
                delay(1.seconds)
                emit(1)
            }
        }.retryWithBackoff(
            maxAttempts = 3,
            initialDelay = 100.milliseconds,
        )

        val fatalSource = flow<Int> {
            errorAttempts += 1
            throw AssertionError("치명 오류")
        }.retryWithBackoff(
            maxAttempts = 3,
            initialDelay = 100.milliseconds,
            shouldRetry = {
                errorShouldRetryCalls += 1
                true
            },
        )

        // 실행
        val cancelThrown = assertFailsWith<CancellationException> {
            cancelSource.collect()
        }
        assertFailsWith<TimeoutCancellationException> {
            timeoutSource.collect()
        }
        val fatalThrown = assertFailsWith<AssertionError> {
            fatalSource.collect()
        }

        // 검증
        assertEquals("상위 취소", cancelThrown.message)
        assertEquals("치명 오류", fatalThrown.message)
        assertEquals(1, plainCancelAttempts)
        assertEquals(1, timeoutAttempts)
        assertEquals(1, errorAttempts)
        assertEquals(0, errorShouldRetryCalls)
    }

    @Test
    fun `수집자가 활성일 때 shouldRetry로 업스트림 TimeoutCancellationException을 명시적으로 재시도할 수 있다`() = runTest {
        // 준비
        var attempts = 0
        val source = flow {
            attempts += 1
            if (attempts == 1) {
                withTimeout(50.milliseconds) {
                    delay(1.seconds)
                    emit("never")
                }
            }
            emit("recovered")
        }.retryWithBackoff(
            maxAttempts = 2,
            initialDelay = 100.milliseconds,
            shouldRetry = { it is TimeoutCancellationException },
        )

        // 실행
        val result = source.single()

        // 검증
        assertEquals("recovered", result)
        assertEquals(2, attempts)
        assertEquals(150L, currentTime)
    }

    @Test
    fun `타임아웃이 아닌 CancellationException은 커스텀 shouldRetry를 부르지 않고 즉시 전파한다`() = runTest {
        // 준비
        var attempts = 0
        var shouldRetryCalls = 0
        val source = flow<Int> {
            attempts += 1
            throw CancellationException("내부 취소")
        }.retryWithBackoff(
            maxAttempts = 3,
            initialDelay = 100.milliseconds,
            shouldRetry = {
                shouldRetryCalls += 1
                true
            },
        )

        // 실행
        val thrown = assertFailsWith<CancellationException> {
            source.collect()
        }

        // 검증
        assertEquals("내부 취소", thrown.message)
        assertEquals(1, attempts)
        assertEquals(0, shouldRetryCalls)
    }

    @Test
    fun `백오프 지연 중에 소비자를 취소하면 즉시 중단되고 추가 재시도를 하지 않는다`() = runTest {
        // 준비
        var attempts = 0
        val source = flow<Int> {
            attempts += 1
            throw IllegalStateException("재시도 대기")
        }.retryWithBackoff(
            maxAttempts = 5,
            initialDelay = 1.seconds,
        )

        // 실행
        val collection = launch { source.collect() }
        runCurrent()
        val attemptsBeforeCancel = attempts
        advanceTimeBy(500.milliseconds)
        collection.cancelAndJoin()
        advanceTimeBy(10.seconds)

        // 검증
        assertEquals(1, attemptsBeforeCancel)
        assertEquals(1, attempts)
    }

    @Test
    fun `같은 Flow를 두 번 수집하면 재시도 횟수가 수집마다 처음부터 계산된다`() = runTest {
        // 준비
        var runCounter = 0
        val source = flow {
            runCounter += 1
            val current = runCounter
            if (current % 2 == 1) {
                throw IllegalStateException("홀수 실패")
            }
            emit(current)
        }.retryWithBackoff(
            maxAttempts = 1,
            initialDelay = 50.milliseconds,
        )

        // 실행
        val firstValue = source.single()
        val secondValue = source.single()

        // 검증
        assertEquals(2, firstValue)
        assertEquals(4, secondValue)
        assertEquals(100L, currentTime)
    }

    @Test
    fun `initialDelay가 0이거나 큰 지수에서도 오버플로 없이 동작한다`() = runTest {
        // 준비
        var zeroAttempts = 0
        val zeroDelayFlow = flow {
            zeroAttempts += 1
            if (zeroAttempts <= 2) throw IllegalStateException("재시도")
            emit("ok-zero")
        }.retryWithBackoff(
            maxAttempts = 1_500,
            initialDelay = Duration.ZERO,
            maxDelay = 1.seconds,
            factor = 2.0,
        )

        var clampedAttempts = 0
        val clampedFlow = flow {
            clampedAttempts += 1
            if (clampedAttempts <= 1_100) throw IllegalStateException("계속 실패")
            emit("ok-clamped")
        }.retryWithBackoff(
            maxAttempts = 1_100,
            initialDelay = 1.milliseconds,
            maxDelay = 10.milliseconds,
            factor = 2.0,
        )

        // 실행
        val zeroResult = zeroDelayFlow.single()
        val timeAfterZero = currentTime
        val clampedResult = clampedFlow.single()

        // 검증
        assertEquals("ok-zero", zeroResult)
        assertEquals(0L, timeAfterZero)
        assertEquals("ok-clamped", clampedResult)
        assertEquals(1_101, clampedAttempts)
    }

    @Test
    fun `잘못된 maxAttempts와 initialDelay와 maxDelay와 factor 인자는 생성 시 거부한다`() {
        // 준비
        val base = flowOf(1)

        // 실행 및 검증
        assertFailsWith<IllegalArgumentException> {
            base.retryWithBackoff(maxAttempts = -1, initialDelay = 10.milliseconds)
        }
        assertFailsWith<IllegalArgumentException> {
            base.retryWithBackoff(maxAttempts = 1, initialDelay = (-1).milliseconds)
        }
        assertFailsWith<IllegalArgumentException> {
            base.retryWithBackoff(
                maxAttempts = 1,
                initialDelay = 100.milliseconds,
                maxDelay = 50.milliseconds,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            base.retryWithBackoff(maxAttempts = 1, initialDelay = 10.milliseconds, factor = 0.5)
        }
        assertFailsWith<IllegalArgumentException> {
            base.retryWithBackoff(maxAttempts = 1, initialDelay = 10.milliseconds, factor = Double.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            base.retryWithBackoff(
                maxAttempts = 1,
                initialDelay = 10.milliseconds,
                factor = Double.POSITIVE_INFINITY,
            )
        }
    }
}
