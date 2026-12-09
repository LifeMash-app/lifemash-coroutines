package com.lifemash.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * 같은 키로 동시에 들어온 요청을 하나의 진행 중 실행으로 합류시킵니다.
 *
 * 별도의 내부 `CoroutineScope`나 `SupervisorJob`을 만들지 않고 최초 진입 호출자의 코루틴에서
 * [block]을 직접 실행해 구조적 동시성과 호출자 컨텍스트를 유지합니다.
 * 서로 다른 키의 요청은 독립적으로 동시에 실행됩니다.
 *
 * 실행을 주도하던 호출자(리더)가 취소되면 리더의 정리(`finally`)가 끝난 뒤 대기 중인 다른 호출자가
 * 새 리더로 실행을 이어받습니다.
 * 대기자만 취소되면 리더의 실행은 그대로 유지됩니다.
 * 리더가 살아 있는 상태에서 [block] 내부가 [CancellationException](예: `withTimeout`)이나 일반 예외로
 * 실패하면 해당 키 슬롯을 비우고 대기 중인 모든 호출자에게 예외를 전달합니다.
 *
 * 리더 취소와 무관하게 단일 요청을 유지해야 하는 장기 세션 작업은 별도의 수명 소유 경계를 사용합니다.
 */
public class KeyedSingleFlight<K : Any, V> {
    private val lock = InternalLock()
    private val flights = mutableMapOf<K, Slot<V>>()

    /**
     * [key]에 대해 진행 중인 실행이 있으면 그 결과에 합류하고,
     * 없으면 현재 코루틴에서 [block]을 실행해 결과를 반환합니다.
     */
    public suspend fun joinOrRun(
        key: K,
        block: suspend () -> V,
    ): V {
        while (true) {
            currentCoroutineContext().ensureActive()
            var isLeader = false
            val slot = lock.withLock {
                val existing = flights[key]
                if (existing != null) {
                    existing
                } else {
                    isLeader = true
                    Slot<V>().also { flights[key] = it }
                }
            }

            if (isLeader) {
                return runAsLeader(key, slot, block)
            }

            try {
                return slot.deferred.await()
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                val shouldRetry = lock.withLock { slot.leaderCancelled }
                if (!shouldRetry) throw cancelled
                slot.cleanupDone.await()
            }
        }
    }

    private suspend fun runAsLeader(
        key: K,
        slot: Slot<V>,
        block: suspend () -> V,
    ): V {
        try {
            val value = block()
            lock.withLock {
                if (flights[key] === slot) {
                    flights.remove(key)
                }
            }
            slot.deferred.complete(value)
            slot.cleanupDone.complete(Unit)
            return value
        } catch (cancelled: CancellationException) {
            val leaderCancelled = !currentCoroutineContext().isActive
            lock.withLock {
                if (leaderCancelled) {
                    slot.leaderCancelled = true
                }
                if (flights[key] === slot) {
                    flights.remove(key)
                }
            }
            if (leaderCancelled) {
                slot.deferred.cancel(cancelled)
            } else {
                slot.deferred.completeExceptionally(cancelled)
            }
            slot.cleanupDone.complete(Unit)
            throw cancelled
        } catch (error: Throwable) {
            lock.withLock {
                if (flights[key] === slot) {
                    flights.remove(key)
                }
            }
            slot.deferred.completeExceptionally(error)
            slot.cleanupDone.complete(Unit)
            throw error
        }
    }

    private class Slot<V> {
        val deferred: CompletableDeferred<V> = CompletableDeferred()
        val cleanupDone: CompletableDeferred<Unit> = CompletableDeferred()
        var leaderCancelled: Boolean = false
    }
}

/**
 * 키 구분 없이 동시에 들어온 요청을 하나의 진행 중 실행으로 합류시킵니다.
 *
 * 내부적으로 [KeyedSingleFlight]에 위임하며, 구조적 동시성, 리더 승계, 예외 전파와 슬롯 정리 규칙이 같습니다.
 */
public class SingleFlight<V> {
    private val keyed = KeyedSingleFlight<Unit, V>()

    /**
     * 진행 중인 실행이 있으면 그 결과에 합류하고,
     * 없으면 현재 코루틴에서 [block]을 실행해 결과를 반환합니다.
     */
    public suspend fun joinOrRun(block: suspend () -> V): V =
        keyed.joinOrRun(Unit, block)
}
