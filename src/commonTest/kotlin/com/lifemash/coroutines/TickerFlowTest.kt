package com.lifemash.coroutines

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class TickerFlowTest {
    @Test
    fun `initialDelay가 0이면 즉시 첫 틱을 방출하고 이후 interval마다 방출한다`() = runTest {
        // 준비
        val tickTimes = mutableListOf<Long>()

        // 실행
        tickerFlow(interval = 1.seconds)
            .take(4)
            .collect { tickTimes += currentTime }

        // 검증
        val expectedTimes = listOf(0L, 1_000L, 2_000L, 3_000L)
        assertEquals(expectedTimes, tickTimes)
    }

    @Test
    fun `initialDelay가 주어지면 그 시간이 지난 뒤 첫 틱을 방출한다`() = runTest {
        // 준비
        val tickTimes = mutableListOf<Long>()

        // 실행
        val collection = launch {
            tickerFlow(interval = 1.seconds, initialDelay = 500.milliseconds)
                .collect { tickTimes += currentTime }
        }
        runCurrent()
        val beforeInitialDelay = tickTimes.toList()

        advanceTimeBy(499.milliseconds)
        runCurrent()
        val justBeforeInitialDelay = tickTimes.toList()

        advanceTimeBy(1.milliseconds)
        runCurrent()
        val atInitialDelay = tickTimes.toList()

        advanceTimeBy(2.seconds)
        runCurrent()
        collection.cancelAndJoin()

        // 검증
        val expectedEmpty = emptyList<Long>()
        val expectedFirstTick = listOf(500L)
        val expectedAllTicks = listOf(500L, 1_500L, 2_500L)
        assertEquals(expectedEmpty, beforeInitialDelay)
        assertEquals(expectedEmpty, justBeforeInitialDelay)
        assertEquals(expectedFirstTick, atInitialDelay)
        assertEquals(expectedAllTicks, tickTimes)
    }

    @Test
    fun `소비자를 취소하면 추가 틱을 방출하지 않고 종료한다`() = runTest {
        // 준비
        var tickCount = 0

        // 실행
        val collection = launch {
            tickerFlow(interval = 200.milliseconds).collect { tickCount += 1 }
        }
        runCurrent()
        advanceTimeBy(400.milliseconds)
        runCurrent()
        val countBeforeCancel = tickCount

        collection.cancelAndJoin()
        advanceTimeBy(2.seconds)
        runCurrent()

        // 검증
        assertEquals(3, countBeforeCancel)
        assertEquals(3, tickCount)
    }

    @Test
    fun `같은 tickerFlow를 두 번 수집하면 각각 처음부터 독립적으로 틱을 방출한다`() = runTest {
        // 준비
        val ticker = tickerFlow(interval = 100.milliseconds, initialDelay = 50.milliseconds)
        val firstRun = mutableListOf<Long>()
        val secondRun = mutableListOf<Long>()

        // 실행
        ticker.take(2).collect { firstRun += currentTime }
        val startOfSecond = currentTime
        ticker.take(2).collect { secondRun += (currentTime - startOfSecond) }

        // 검증
        val expected = listOf(50L, 150L)
        assertEquals(expected, firstRun)
        assertEquals(expected, secondRun)
    }

    @Test
    fun `interval이 0 이하이거나 initialDelay가 음수이면 예외를 던진다`() {
        // 준비 및 실행 및 검증
        assertFailsWith<IllegalArgumentException> {
            tickerFlow(interval = Duration.ZERO)
        }
        assertFailsWith<IllegalArgumentException> {
            tickerFlow(interval = (-100).milliseconds)
        }
        assertFailsWith<IllegalArgumentException> {
            tickerFlow(interval = 100.milliseconds, initialDelay = (-1).milliseconds)
        }
    }
}
