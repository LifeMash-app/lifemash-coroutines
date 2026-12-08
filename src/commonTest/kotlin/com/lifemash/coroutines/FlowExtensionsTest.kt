package com.lifemash.coroutines

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class FlowExtensionsTest {
    @Test
    fun `다음 방출은 값을 버리지 않고 소비자가 받을 때까지 기다린다`() = runTest {
        // 준비
        val releaseFirstValue = CompletableDeferred<Unit>()
        val firstEmissionReturned = CompletableDeferred<Unit>()
        val secondEmissionReturned = CompletableDeferred<Unit>()
        val received = mutableListOf<Int>()

        // 실행
        val collection = launch {
            flowOf(Unit).flatMapLatestUnbuffered {
                flow {
                    emit(1)
                    firstEmissionReturned.complete(Unit)
                    emit(2)
                    secondEmissionReturned.complete(Unit)
                    emit(3)
                }
            }.collect { value ->
                received += value
                if (value == 1) releaseFirstValue.await()
            }
        }
        runCurrent()

        // 검증
        val expectedInitial = listOf(1)
        assertEquals(expectedInitial, received)
        assertTrue(firstEmissionReturned.isCompleted)
        assertFalse(secondEmissionReturned.isCompleted)

        // 실행
        releaseFirstValue.complete(Unit)
        collection.join()

        // 검증
        val expectedAll = listOf(1, 2, 3)
        assertEquals(expectedAll, received)
        assertTrue(secondEmissionReturned.isCompleted)
    }

    @Test
    fun `상위 값이 바뀌면 대기 중인 방출은 취소하고 소비자의 현재 처리는 유지한다`() = runTest {
        // 준비
        val accounts = MutableStateFlow("A")
        val releaseFirstValue = CompletableDeferred<Unit>()
        val oldSubscriptionCancelled = CompletableDeferred<Unit>()
        val pendingEmissionStarted = CompletableDeferred<Unit>()
        val pendingEmissionReturned = CompletableDeferred<Unit>()
        val received = mutableListOf<String>()
        val completed = mutableListOf<String>()

        // 실행
        val collection = launch {
            accounts.flatMapLatestUnbuffered { account ->
                flow {
                    if (account == "A") {
                        try {
                            emit("A1")
                            pendingEmissionStarted.complete(Unit)
                            emit("A2")
                            pendingEmissionReturned.complete(Unit)
                        } finally {
                            oldSubscriptionCancelled.complete(Unit)
                        }
                    } else {
                        emit("B1")
                    }
                }
            }.collect { value ->
                received += value
                if (value == "A1") releaseFirstValue.await()
                completed += value
            }
        }
        runCurrent()

        // 검증
        assertTrue(pendingEmissionStarted.isCompleted)
        assertFalse(pendingEmissionReturned.isCompleted)

        // 실행
        accounts.value = "B"
        runCurrent()

        // 검증
        val expectedWhileBlocked = listOf("A1")
        assertTrue(oldSubscriptionCancelled.isCompleted)
        assertEquals(expectedWhileBlocked, received)
        assertTrue(completed.isEmpty())

        // 실행
        releaseFirstValue.complete(Unit)
        runCurrent()

        // 검증
        val expectedAfterRelease = listOf("A1", "B1")
        assertEquals(expectedAfterRelease, received)
        assertEquals(expectedAfterRelease, completed)
        assertFalse(pendingEmissionReturned.isCompleted)
        collection.cancelAndJoin()
    }

    @Test
    fun `소비자를 취소하면 상위와 내부 구독이 모두 취소된다`() = runTest {
        // 준비
        val upstreamCancelled = CompletableDeferred<Unit>()
        val innerCancelled = CompletableDeferred<Unit>()
        val received = mutableListOf<Int>()

        // 실행
        val collection = launch {
            flow {
                try {
                    emit(Unit)
                    awaitCancellation()
                } finally {
                    upstreamCancelled.complete(Unit)
                }
            }.flatMapLatestUnbuffered {
                flow {
                    try {
                        emit(1)
                        awaitCancellation()
                    } finally {
                        innerCancelled.complete(Unit)
                    }
                }
            }.collect { received += it }
        }
        runCurrent()
        val receivedBeforeCancel = received.toList()
        collection.cancelAndJoin()

        // 검증
        val expected = listOf(1)
        assertEquals(expected, receivedBeforeCancel)
        assertTrue(upstreamCancelled.isCompleted)
        assertTrue(innerCancelled.isCompleted)
    }

    @Test
    fun `내부 Flow의 예외는 소비자에게 전달된다`() = runTest {
        // 준비
        val failure = IllegalStateException("내부 실패")

        // 실행
        val thrown = assertFailsWith<IllegalStateException> {
            flowOf(Unit).flatMapLatestUnbuffered {
                flow<Int> { throw failure }
            }.collect()
        }

        // 검증
        assertEquals(failure.message, thrown.message)
    }

    @Test
    fun `상위 Flow가 실패하면 활성 내부 구독을 취소하고 예외를 전달한다`() = runTest {
        // 준비
        val innerStarted = CompletableDeferred<Unit>()
        val innerCancelled = CompletableDeferred<Unit>()
        val failure = IllegalStateException("상위 실패")

        // 실행
        val thrown = assertFailsWith<IllegalStateException> {
            flow {
                emit("A")
                innerStarted.await()
                throw failure
            }.flatMapLatestUnbuffered {
                flow<String> {
                    try {
                        innerStarted.complete(Unit)
                        awaitCancellation()
                    } finally {
                        innerCancelled.complete(Unit)
                    }
                }
            }.collect()
        }

        // 검증
        assertTrue(innerCancelled.isCompleted)
        assertEquals(failure.message, thrown.message)
    }

    @Test
    fun `transform 블록의 예외는 소비자에게 전달된다`() = runTest {
        // 준비
        val failure = IllegalArgumentException("변환 실패")

        // 실행
        val thrown = assertFailsWith<IllegalArgumentException> {
            flowOf("A").flatMapLatestUnbuffered<String, Int> {
                throw failure
            }.collect()
        }

        // 검증
        assertEquals(failure.message, thrown.message)
    }

    @Test
    fun `transform이 중단된 상태에서 새 상위 값이 오면 이전 transform을 취소한다`() = runTest {
        // 준비
        val upstream = MutableSharedFlow<String>()
        val firstTransformStarted = CompletableDeferred<Unit>()
        val firstTransformCancelled = CompletableDeferred<Unit>()
        val received = mutableListOf<String>()

        // 실행
        val collection = launch {
            upstream.flatMapLatestUnbuffered { key ->
                if (key == "A") {
                    try {
                        firstTransformStarted.complete(Unit)
                        awaitCancellation()
                    } finally {
                        firstTransformCancelled.complete(Unit)
                    }
                }
                flowOf("$key-1")
            }.collect { received += it }
        }
        runCurrent()
        upstream.emit("A")
        firstTransformStarted.await()
        upstream.emit("B")
        runCurrent()

        // 검증
        val expected = listOf("B-1")
        assertTrue(firstTransformCancelled.isCompleted)
        assertEquals(expected, received)
        collection.cancelAndJoin()
    }

    @Test
    fun `상위 값이 A에서 B와 C로 연속 전환되면 A와 B를 취소하고 C만 전달한다`() = runTest {
        // 준비
        val upstream = MutableSharedFlow<String>()
        val aStarted = CompletableDeferred<Unit>()
        val aCancelled = CompletableDeferred<Unit>()
        val bStarted = CompletableDeferred<Unit>()
        val bCancelled = CompletableDeferred<Unit>()
        val received = mutableListOf<String>()

        // 실행
        val collection = launch {
            upstream.flatMapLatestUnbuffered { key ->
                flow {
                    when (key) {
                        "A" -> try {
                            aStarted.complete(Unit)
                            awaitCancellation()
                        } finally {
                            aCancelled.complete(Unit)
                        }

                        "B" -> try {
                            bStarted.complete(Unit)
                            awaitCancellation()
                        } finally {
                            bCancelled.complete(Unit)
                        }

                        else -> emit("C1")
                    }
                }
            }.collect { received += it }
        }
        runCurrent()
        upstream.emit("A")
        aStarted.await()
        upstream.emit("B")
        bStarted.await()
        upstream.emit("C")
        runCurrent()

        // 검증
        val expected = listOf("C1")
        assertTrue(aCancelled.isCompleted)
        assertTrue(bCancelled.isCompleted)
        assertEquals(expected, received)
        collection.cancelAndJoin()
    }

    @Test
    fun `상위 Flow가 먼저 완료되어도 활성 내부 Flow는 끝까지 방출한다`() = runTest {
        // 준비
        val upstreamCompleted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val received = mutableListOf<Int>()

        // 실행
        val collection = launch {
            flow {
                emit("A")
                upstreamCompleted.complete(Unit)
            }.flatMapLatestUnbuffered {
                flow {
                    emit(1)
                    releaseSecond.await()
                    emit(2)
                }
            }.collect { received += it }
        }
        runCurrent()
        val completedBeforeRelease = upstreamCompleted.isCompleted
        val receivedBeforeRelease = received.toList()
        releaseSecond.complete(Unit)
        collection.join()

        // 검증
        val expectedBefore = listOf(1)
        val expectedAfter = listOf(1, 2)
        assertTrue(completedBeforeRelease)
        assertEquals(expectedBefore, receivedBeforeRelease)
        assertEquals(expectedAfter, received)
    }

    @Test
    fun `내부 Flow가 먼저 끝난 뒤 새 상위 값이 와도 다음 내부 Flow를 구독한다`() = runTest {
        // 준비
        val upstream = MutableSharedFlow<String>()
        val received = mutableListOf<String>()

        // 실행
        val collection = launch {
            upstream.flatMapLatestUnbuffered { key ->
                flowOf("$key-1")
            }.collect { received += it }
        }
        runCurrent()
        upstream.emit("A")
        runCurrent()
        val afterFirst = received.toList()
        upstream.emit("B")
        runCurrent()

        // 검증
        val expectedAfterFirst = listOf("A-1")
        val expectedAfterSecond = listOf("A-1", "B-1")
        assertEquals(expectedAfterFirst, afterFirst)
        assertEquals(expectedAfterSecond, received)
        collection.cancelAndJoin()
    }

    @Test
    fun `소비자가 던진 예외는 가로채지 않고 그대로 전파되며 상위와 내부 구독을 취소한다`() = runTest {
        // 준비
        val upstreamCancelled = CompletableDeferred<Unit>()
        val innerCancelled = CompletableDeferred<Unit>()
        val consumerFailure = IllegalStateException("소비자 실패")

        // 실행
        val thrown = assertFailsWith<IllegalStateException> {
            flow {
                try {
                    emit("A")
                    awaitCancellation()
                } finally {
                    upstreamCancelled.complete(Unit)
                }
            }.flatMapLatestUnbuffered {
                flow {
                    try {
                        emit(1)
                        awaitCancellation()
                    } finally {
                        innerCancelled.complete(Unit)
                    }
                }
            }.collect {
                throw consumerFailure
            }
        }

        // 검증
        assertEquals(consumerFailure.message, thrown.message)
        assertTrue(upstreamCancelled.isCompleted)
        assertTrue(innerCancelled.isCompleted)
    }

    @Test
    fun `같은 Flow를 두 번 수집하면 서로 독립적으로 처음부터 실행된다`() = runTest {
        // 준비
        var subscriptions = 0
        val coldFlow = flow {
            subscriptions += 1
            val currentSubscription = subscriptions
            emit(currentSubscription)
        }.flatMapLatestUnbuffered { subscriptionId ->
            flowOf(subscriptionId * 10 + 1, subscriptionId * 10 + 2)
        }

        // 실행
        val firstRun = coldFlow.toList()
        val secondRun = coldFlow.toList()

        // 검증
        val expectedFirst = listOf(11, 12)
        val expectedSecond = listOf(21, 22)
        assertEquals(expectedFirst, firstRun)
        assertEquals(expectedSecond, secondRun)
        assertEquals(2, subscriptions)
    }
}
