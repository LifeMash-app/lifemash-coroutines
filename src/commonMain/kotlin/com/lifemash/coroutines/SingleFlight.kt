package com.lifemash.coroutines

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

/**
 * 같은 키로 동시에 들어온 요청을 하나의 진행 중 실행으로 합류시킵니다.
 *
 * 서로 다른 키의 요청은 독립적으로 동시에 실행됩니다.
 * 실행을 시작한 호출자의 [ContinuationInterceptor]를 작업 코루틴에 유지하므로
 * `runTest` 가상 시간 스케줄러와 함께 동작합니다.
 *
 * 대기자 중 일부가 취소되어도 남은 대기자가 있으면 공유 실행은 계속 진행됩니다.
 * 마지막 대기자까지 모두 취소되면 공유 실행도 취소되고 해당 키 슬롯이 비워집니다.
 * 실행이 예외로 실패하면 해당 키 슬롯을 비우고 대기 중인 모든 호출자에게 예외를 전달합니다.
 */
public class KeyedSingleFlight<K : Any, V> {
    private val lock = InternalLock()
    private val flights = mutableMapOf<K, Flight<V>>()

    /**
     * [key]에 대해 진행 중인 실행이 있으면 그 결과에 합류하고,
     * 없으면 [block]을 시작해 결과를 반환합니다.
     */
    public suspend fun joinOrRun(
        key: K,
        block: suspend () -> V,
    ): V {
        currentCoroutineContext().ensureActive()
        val interceptor = currentCoroutineContext()[ContinuationInterceptor]
        val flight = lock.withLock {
            val existing = flights[key]
            if (existing != null) {
                existing.waiters += 1
                existing
            } else {
                val created = createFlight(key, interceptor, block)
                created.waiters = 1
                flights[key] = created
                created
            }
        }

        try {
            return flight.deferred.await()
        } finally {
            var jobToCancel: CompletableJob? = null
            lock.withLock {
                flight.waiters -= 1
                if (flight.waiters == 0 && !flight.finished) {
                    if (flights[key] === flight) {
                        flights.remove(key)
                    }
                    jobToCancel = flight.workerJob
                }
            }
            jobToCancel?.cancel()
        }
    }

    private fun createFlight(
        key: K,
        interceptor: ContinuationInterceptor?,
        block: suspend () -> V,
    ): Flight<V> {
        val workerJob = SupervisorJob()
        val workerContext: CoroutineContext = if (interceptor != null) {
            workerJob + interceptor
        } else {
            workerJob
        }
        lateinit var flight: Flight<V>
        val deferred = CoroutineScope(workerContext).async(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                lock.withLock {
                    flight.finished = true
                    if (flights[key] === flight) {
                        flights.remove(key)
                    }
                }
            }
        }
        workerJob.complete()
        flight = Flight(workerJob = workerJob, deferred = deferred)
        return flight
    }

    private class Flight<V>(
        val workerJob: CompletableJob,
        val deferred: Deferred<V>,
        var waiters: Int = 0,
        var finished: Boolean = false,
    )
}

/**
 * 키 구분 없이 동시에 들어온 요청을 하나의 진행 중 실행으로 합류시킵니다.
 *
 * 내부적으로 [KeyedSingleFlight]에 위임하며, 취소와 예외 전파, 슬롯 정리 규칙이 같습니다.
 */
public class SingleFlight<V> {
    private val keyed = KeyedSingleFlight<Unit, V>()

    /**
     * 진행 중인 실행이 있으면 그 결과에 합류하고,
     * 없으면 [block]을 시작해 결과를 반환합니다.
     */
    public suspend fun joinOrRun(block: suspend () -> V): V =
        keyed.joinOrRun(Unit, block)
}
