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
import kotlinx.coroutines.test.currentTime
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
class SerialRunnerTest {
    @Test
    fun `명령은 도착 순서대로 겹치지 않고 하나씩 처리된다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        val firstGate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        var activeHandlers = 0
        var maxConcurrentHandlers = 0

        // 실행
        val loop = launch {
            runner.run { command ->
                activeHandlers += 1
                if (activeHandlers > maxConcurrentHandlers) {
                    maxConcurrentHandlers = activeHandlers
                }
                events += "start:$command"
                if (command == "A") {
                    firstGate.await()
                }
                events += "end:$command"
                activeHandlers -= 1
                "done:$command"
            }
        }
        val first = async { runner.submit("A") }
        val second = async { runner.submit("B") }
        val third = async { runner.submit("C") }
        runCurrent()

        val eventsWhileFirstBlocked = events.toList()
        firstGate.complete(Unit)
        val results = awaitAll(first, second, third)
        loop.cancelAndJoin()

        // 검증
        val expectedBeforeRelease = listOf("start:A")
        val expectedEvents = listOf("start:A", "end:A", "start:B", "end:B", "start:C", "end:C")
        val expectedResults = listOf("done:A", "done:B", "done:C")
        assertEquals(expectedBeforeRelease, eventsWhileFirstBlocked)
        assertEquals(1, maxConcurrentHandlers)
        assertEquals(expectedEvents, events)
        assertEquals(expectedResults, results)
    }

    @Test
    fun `trySend로 넣은 명령도 도착 순서대로 처리되고 채널이 열려 있으면 true를 반환한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, Unit>()
        val handled = mutableListOf<String>()

        // 실행
        val loop = launch {
            runner.run { command ->
                handled += command
            }
        }
        val sentFirst = runner.trySend("refresh")
        val sentSecond = runner.trySend("clearAccount")
        runner.submit("sync")
        loop.cancelAndJoin()

        // 검증
        val expectedOrder = listOf("refresh", "clearAccount", "sync")
        assertTrue(sentFirst)
        assertTrue(sentSecond)
        assertEquals(expectedOrder, handled)
    }

    @Test
    fun `submit 처리 중 예외가 나도 해당 호출만 실패하고 다음 명령을 계속 처리한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        val failure = IllegalStateException("명령 실패")

        // 실행
        val loop = launch {
            runner.run { command ->
                if (command == "bad") throw failure
                "ok:$command"
            }
        }
        val thrown = assertFailsWith<IllegalStateException> {
            runner.submit("bad")
        }
        val nextResult = runner.submit("good")
        loop.cancelAndJoin()

        // 검증
        assertEquals(failure.message, thrown.message)
        assertEquals("ok:good", nextResult)
    }

    @Test
    fun `trySend 처리 중 예외가 나면 onDroppedError에 전달하고 루프를 유지한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        val droppedErrors = mutableListOf<Throwable>()
        val failure = IllegalArgumentException("비동기 명령 실패")

        // 실행
        val loop = launch {
            runner.run(onDroppedError = { droppedErrors += it }) { command ->
                if (command == "bad") throw failure
                "ok:$command"
            }
        }
        runner.trySend("bad")
        val nextResult = runner.submit("good")
        loop.cancelAndJoin()

        // 검증
        assertEquals(1, droppedErrors.size)
        assertEquals(failure.message, droppedErrors.single().message)
        assertEquals("ok:good", nextResult)
    }

    @Test
    fun `handler 내부 withTimeout 실패는 해당 명령만 실패시키고 루프를 유지한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()

        // 실행
        val loop = launch {
            runner.run { command ->
                if (command == "slow") {
                    withTimeout(100.milliseconds) {
                        delay(1.seconds)
                        "never"
                    }
                } else {
                    "ok:$command"
                }
            }
        }
        assertFailsWith<TimeoutCancellationException> {
            runner.submit("slow")
        }
        val nextResult = runner.submit("fast")
        loop.cancelAndJoin()

        // 검증
        assertEquals("ok:fast", nextResult)
    }

    @Test
    fun `대기 중인 submit 호출자가 취소되면 해당 명령의 handler 실행을 건너뛴다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        val firstGate = CompletableDeferred<Unit>()
        val executed = mutableListOf<String>()

        // 실행
        val loop = launch {
            runner.run { command ->
                executed += command
                if (command == "first") firstGate.await()
                "done:$command"
            }
        }
        val first = async { runner.submit("first") }
        val cancelledWaiter = launch { runner.submit("skipped") }
        val third = async { runner.submit("third") }
        runCurrent()

        cancelledWaiter.cancelAndJoin()
        firstGate.complete(Unit)
        val firstResult = first.await()
        val thirdResult = third.await()
        loop.cancelAndJoin()

        // 검증
        val expectedExecuted = listOf("first", "third")
        assertEquals(expectedExecuted, executed)
        assertEquals("done:first", firstResult)
        assertEquals("done:third", thirdResult)
    }

    @Test
    fun `run이 취소되면 진행 중과 대기 중인 submit이 모두 취소되고 이후 trySend는 false를 반환한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        val firstStarted = CompletableDeferred<Unit>()
        var inFlightCancelled = false
        var queuedCancelled = false

        // 실행
        val loop = launch {
            runner.run { command ->
                if (command == "in-flight") {
                    firstStarted.complete(Unit)
                    awaitCancellation()
                }
                "done:$command"
            }
        }
        val inFlight = launch {
            try {
                runner.submit("in-flight")
            } catch (cancelled: CancellationException) {
                inFlightCancelled = true
                throw cancelled
            }
        }
        val queued = launch {
            try {
                runner.submit("queued")
            } catch (cancelled: CancellationException) {
                queuedCancelled = true
                throw cancelled
            }
        }
        runCurrent()
        firstStarted.await()

        loop.cancelAndJoin()
        inFlight.join()
        queued.join()

        val trySendAfterStop = runner.trySend("after-stop")
        val submitAfterStopCancelled = try {
            runner.submit("after-stop")
            false
        } catch (_: CancellationException) {
            true
        }

        // 검증
        assertTrue(inFlightCancelled)
        assertTrue(queuedCancelled)
        assertFalse(trySendAfterStop)
        assertTrue(submitAfterStopCancelled)
    }

    @Test
    fun `run 시작 전에 넣은 명령도 시작 후 도착 순서대로 처리된다`() = runTest {
        // 준비
        val runner = SerialRunner<Int, Int>()
        val handled = mutableListOf<Int>()

        // 실행
        runner.trySend(1)
        val pendingSubmit = async { runner.submit(2) }
        runCurrent()
        runner.trySend(3)
        runCurrent()

        val loop = launch {
            runner.run { value ->
                handled += value
                value * 10
            }
        }
        val submitResult = pendingSubmit.await()
        runCurrent()
        loop.cancelAndJoin()

        // 검증
        val expectedOrder = listOf(1, 2, 3)
        assertEquals(20, submitResult)
        assertEquals(expectedOrder, handled)
    }

    @Test
    fun `가상 시간 스케줄러에서 handler의 delay가 순차적으로 누적 진행된다`() = runTest {
        // 준비
        val runner = SerialRunner<String, Long>()

        // 실행
        val loop = launch {
            runner.run {
                delay(100.milliseconds)
                currentTime
            }
        }
        val first = async { runner.submit("1") }
        val second = async { runner.submit("2") }
        runCurrent()
        advanceTimeBy(100.milliseconds)
        runCurrent()
        val firstTime = first.await()
        val secondDoneAt100 = second.isCompleted

        advanceTimeBy(100.milliseconds)
        runCurrent()
        val secondTime = second.await()
        loop.cancelAndJoin()

        // 검증
        assertEquals(100L, firstTime)
        assertFalse(secondDoneAt100)
        assertEquals(200L, secondTime)
    }

    @Test
    fun `run이 실행 중이거나 종료된 뒤 다시 호출하면 IllegalStateException을 던진다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()

        // 실행
        val loop = launch { runner.run { it } }
        runCurrent()
        val duplicateError = assertFailsWith<IllegalStateException> {
            runner.run { it }
        }
        loop.cancelAndJoin()
        val restartError = assertFailsWith<IllegalStateException> {
            runner.run { it }
        }

        // 검증
        assertTrue(duplicateError.message?.contains("동시에") == true)
        assertTrue(restartError.message?.contains("종료") == true)
    }

    @Test
    fun `handler에서 치명적 Error가 발생하면 삼키지 않고 대기 명령을 취소한 뒤 전파한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        var droppedCalled = false
        var queuedCancelled = false
        var caughtError: AssertionError? = null

        // 실행
        val loop = launch {
            try {
                runner.run(onDroppedError = { droppedCalled = true }) { command ->
                    if (command == "fatal") throw AssertionError("치명 오류")
                    "ok:$command"
                }
            } catch (error: AssertionError) {
                caughtError = error
            }
        }
        runner.trySend("fatal")
        val queued = launch {
            try {
                runner.submit("after-fatal")
            } catch (cancelled: CancellationException) {
                queuedCancelled = true
                throw cancelled
            }
        }
        runCurrent()
        loop.join()
        queued.join()

        // 검증
        assertEquals("치명 오류", caughtError?.message)
        assertFalse(droppedCalled)
        assertTrue(queuedCancelled)
        assertFalse(runner.trySend("closed"))
    }

    @Test
    fun `이미 취소된 호출자가 submit하면 명령을 넣지 않고 즉시 취소 예외를 던진다`() = runTest {
        // 준비
        val runner = SerialRunner<String, String>()
        val handled = mutableListOf<String>()
        var caughtCancellation = false

        // 실행
        val loop = launch {
            runner.run { command ->
                handled += command
                "ok:$command"
            }
        }
        val cancelledCaller = launch {
            cancel()
            try {
                runner.submit("should-not-enqueue")
            } catch (cancelled: CancellationException) {
                caughtCancellation = true
                throw cancelled
            }
        }
        runCurrent()
        cancelledCaller.join()
        val liveResult = runner.submit("live")
        loop.cancelAndJoin()

        // 검증
        assertTrue(caughtCancellation)
        assertEquals(listOf("live"), handled)
        assertEquals("ok:live", liveResult)
    }

    @Test
    fun `run이 취소된 상태에서는 버퍼에 쌓인 동기 명령을 더 처리하지 않고 즉시 종료한다`() = runTest {
        // 준비
        val runner = SerialRunner<String, Unit>()
        val handled = mutableListOf<String>()
        runner.trySend("first")
        runner.trySend("second")
        runner.trySend("third")

        // 실행
        val loop = launch {
            runner.run { command ->
                handled += command
                if (command == "first") {
                    cancel()
                }
            }
        }
        loop.join()

        // 검증
        assertEquals(listOf("first"), handled)
        assertFalse(runner.trySend("after-cancel"))
    }
}
