package com.lifemash.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SingleFlightTest {
    @Test
    fun `같은 키로 동시에 호출하면 블록은 한 번만 실행되고 같은 결과를 받는다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        val gate = CompletableDeferred<Unit>()
        var executions = 0

        // 실행
        val first = async {
            singleFlight.joinOrRun("token") {
                executions += 1
                gate.await()
                "access-token-1"
            }
        }
        val second = async {
            singleFlight.joinOrRun("token") {
                executions += 1
                "access-token-2"
            }
        }
        val third = async {
            singleFlight.joinOrRun("token") {
                executions += 1
                "access-token-3"
            }
        }
        runCurrent()
        gate.complete(Unit)
        val results = awaitAll(first, second, third)

        // 검증
        val expectedResults = listOf("access-token-1", "access-token-1", "access-token-1")
        assertEquals(1, executions)
        assertEquals(expectedResults, results)
    }

    @Test
    fun `SingleFlight는 키 없이 동시 호출을 하나의 실행으로 합류시킨다`() = runTest {
        // 준비
        val singleFlight = SingleFlight<Int>()
        val gate = CompletableDeferred<Unit>()
        var executions = 0

        // 실행
        val first = async {
            singleFlight.joinOrRun {
                executions += 1
                gate.await()
                42
            }
        }
        val second = async {
            singleFlight.joinOrRun {
                executions += 1
                99
            }
        }
        runCurrent()
        gate.complete(Unit)
        val results = awaitAll(first, second)

        // 검증
        val expectedResults = listOf(42, 42)
        assertEquals(1, executions)
        assertEquals(expectedResults, results)
    }

    @Test
    fun `서로 다른 키는 기다리지 않고 동시에 실행된다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        val aStarted = CompletableDeferred<Unit>()
        val bStarted = CompletableDeferred<Unit>()
        val releaseAll = CompletableDeferred<Unit>()

        // 실행
        val first = async {
            singleFlight.joinOrRun("A") {
                aStarted.complete(Unit)
                releaseAll.await()
                "result-A"
            }
        }
        val second = async {
            singleFlight.joinOrRun("B") {
                bStarted.complete(Unit)
                releaseAll.await()
                "result-B"
            }
        }
        runCurrent()
        val bothRunningConcurrently = aStarted.isCompleted && bStarted.isCompleted
        releaseAll.complete(Unit)
        val results = awaitAll(first, second)

        // 검증
        val expectedResults = listOf("result-A", "result-B")
        assertTrue(bothRunningConcurrently)
        assertEquals(expectedResults, results)
    }

    @Test
    fun `대기자 하나가 취소되어도 남은 대기자는 공유 실행 결과를 받는다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        val workerStarted = CompletableDeferred<Unit>()
        val releaseWorker = CompletableDeferred<Unit>()
        var workerCancelled = false

        // 실행
        val first = launch {
            singleFlight.joinOrRun("refresh") {
                try {
                    workerStarted.complete(Unit)
                    releaseWorker.await()
                    "fresh"
                } catch (cancelled: CancellationException) {
                    workerCancelled = true
                    throw cancelled
                }
            }
        }
        runCurrent()
        workerStarted.await()

        val second = async {
            singleFlight.joinOrRun("refresh") {
                "unexpected"
            }
        }
        runCurrent()

        first.cancelAndJoin()
        runCurrent()
        val cancelledAfterFirstLeft = workerCancelled
        releaseWorker.complete(Unit)
        val secondResult = second.await()

        // 검증
        assertFalse(cancelledAfterFirstLeft)
        assertEquals("fresh", secondResult)
    }

    @Test
    fun `마지막 대기자까지 모두 취소되면 공유 실행을 취소하고 다음 호출은 새로 시작한다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        val workerStarted = CompletableDeferred<Unit>()
        val workerCancelled = CompletableDeferred<Unit>()
        var executions = 0

        // 실행
        val first = launch {
            singleFlight.joinOrRun("refresh") {
                executions += 1
                try {
                    workerStarted.complete(Unit)
                    awaitCancellation()
                } finally {
                    workerCancelled.complete(Unit)
                }
            }
        }
        val second = launch {
            singleFlight.joinOrRun("refresh") {
                executions += 1
                awaitCancellation()
            }
        }
        runCurrent()
        workerStarted.await()

        first.cancelAndJoin()
        runCurrent()
        val cancelledWhileOneRemains = workerCancelled.isCompleted

        second.cancelAndJoin()
        runCurrent()
        val cancelledAfterAllLeft = workerCancelled.isCompleted

        val nextResult = singleFlight.joinOrRun("refresh") {
            executions += 1
            "restarted"
        }

        // 검증
        assertFalse(cancelledWhileOneRemains)
        assertTrue(cancelledAfterAllLeft)
        assertEquals(2, executions)
        assertEquals("restarted", nextResult)
    }

    @Test
    fun `블록이 예외를 던지면 모든 대기자에게 전달하고 다음 호출은 새로 실행한다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        val gate = CompletableDeferred<Unit>()
        val failure = IllegalStateException("네트워크 오류")
        var executions = 0

        // 실행
        val first = async {
            assertFailsWith<IllegalStateException> {
                singleFlight.joinOrRun("sync") {
                    executions += 1
                    gate.await()
                    throw failure
                }
            }
        }
        val second = async {
            assertFailsWith<IllegalStateException> {
                singleFlight.joinOrRun("sync") {
                    executions += 1
                    "unused"
                }
            }
        }
        runCurrent()
        gate.complete(Unit)
        val firstError = first.await()
        val secondError = second.await()
        val retryResult = singleFlight.joinOrRun("sync") {
            executions += 1
            "recovered"
        }

        // 검증
        assertEquals(failure.message, firstError.message)
        assertEquals(failure.message, secondError.message)
        assertEquals(2, executions)
        assertEquals("recovered", retryResult)
    }

    @Test
    fun `블록 내부 withTimeout 실패가 대기자에게 전달되고 슬롯을 비워 다음 호출을 막지 않는다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        var executions = 0
        var firstFailure: Throwable? = null
        var secondFailure: Throwable? = null

        // 실행
        val first = launch {
            try {
                singleFlight.joinOrRun("slow") {
                    executions += 1
                    withTimeout(100.milliseconds) {
                        delay(1.seconds)
                        "never"
                    }
                }
            } catch (error: TimeoutCancellationException) {
                firstFailure = error
            }
        }
        val second = launch {
            try {
                singleFlight.joinOrRun("slow") {
                    executions += 1
                    "unused"
                }
            } catch (error: TimeoutCancellationException) {
                secondFailure = error
            }
        }
        runCurrent()
        advanceTimeBy(100.milliseconds)
        runCurrent()
        first.join()
        second.join()

        val retryResult = singleFlight.joinOrRun("slow") {
            executions += 1
            "after-timeout"
        }

        // 검증
        assertTrue(firstFailure is TimeoutCancellationException)
        assertTrue(secondFailure is TimeoutCancellationException)
        assertEquals(2, executions)
        assertEquals("after-timeout", retryResult)
    }

    @Test
    fun `가상 시간 스케줄러에서 delay가 포함된 공유 실행이 advanceTimeBy로 완료된다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, String>()
        var completed = false

        // 실행
        val first = async {
            singleFlight.joinOrRun("delayed") {
                delay(500.milliseconds)
                completed = true
                "done"
            }
        }
        val second = async {
            singleFlight.joinOrRun("delayed") {
                "unused"
            }
        }
        runCurrent()
        advanceTimeBy(499.milliseconds)
        runCurrent()
        val completedBeforeDelay = completed

        advanceTimeBy(1.milliseconds)
        runCurrent()
        val results = awaitAll(first, second)

        // 검증
        val expectedResults = listOf("done", "done")
        assertFalse(completedBeforeDelay)
        assertTrue(completed)
        assertEquals(expectedResults, results)
    }

    @Test
    fun `이전 실행이 끝난 뒤 같은 키로 다시 호출하면 새 실행을 시작한다`() = runTest {
        // 준비
        val singleFlight = KeyedSingleFlight<String, Int>()
        var executions = 0

        // 실행
        val firstResult = singleFlight.joinOrRun("page") {
            executions += 1
            executions
        }
        val secondResult = singleFlight.joinOrRun("page") {
            executions += 1
            executions
        }

        // 검증
        assertEquals(1, firstResult)
        assertEquals(2, secondResult)
        assertEquals(2, executions)
    }

    @Test
    fun `이미 취소된 호출자는 블록을 시작하지 않고 취소 예외를 던진다`() = runTest {
        // 준비
        val singleFlight = SingleFlight<String>()
        var executions = 0
        var caughtCancellation = false

        // 실행
        val job = launch {
            cancel()
            try {
                singleFlight.joinOrRun {
                    executions += 1
                    "should-not-run"
                }
            } catch (cancelled: CancellationException) {
                caughtCancellation = true
                throw cancelled
            }
        }
        job.join()

        // 검증
        assertTrue(caughtCancellation)
        assertEquals(0, executions)
    }
}
