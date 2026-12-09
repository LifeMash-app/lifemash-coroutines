package com.lifemash.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * 여러 코루틴에서 들어오는 명령을 도착 순서대로 하나씩 직렬 실행합니다.
 *
 * 생성자로 `CoroutineScope`를 받지 않으며, 실행 수명은 호출자가 [run]을 실행하는 스코프가 정합니다.
 * [run]은 인스턴스당 한 번만 실행할 수 있으며, 중복 실행이나 종료 후 재실행은 `IllegalStateException`을 던집니다.
 * [submit]은 처리 결과를 기다리고, [trySend]는 결과 없이 비차단으로 명령을 넣습니다.
 *
 * [run]이 취소되거나 치명적 `Error`로 종료되면 채널을 닫고 처리 중이거나 대기 중인 모든 [submit] 요청을 취소합니다.
 */
public class SerialRunner<C, R> {
    private val lock = InternalLock()
    private var state: RunnerState = RunnerState.IDLE
    private val channel = Channel<Entry<C, R>>(capacity = Channel.UNLIMITED)

    /**
     * [command]를 대기열에 넣고 처리가 끝날 때까지 일시 중단한 뒤 결과를 반환합니다.
     *
     * 대기 중 호출자가 취소되면 해당 요청을 취소하며, 아직 실행 전이라면 [run]은 이 명령을 건너뜁니다.
     * 이미 실행 중인 명령의 [handler]는 호출자 취소만으로 중단되지 않습니다.
     * [run]이 이미 종료되어 채널이 닫혀 있으면 취소 예외를 던집니다.
     */
    public suspend fun submit(command: C): R {
        currentCoroutineContext().ensureActive()
        val result = CompletableDeferred<R>()
        channel.send(Entry(command = command, result = result))
        return try {
            result.await()
        } catch (cancelled: CancellationException) {
            result.cancel(cancelled)
            throw cancelled
        }
    }

    /**
     * 결과를 기다리지 않고 [command]를 대기열에 넣습니다.
     *
     * 실행 루프가 종료되어 채널이 닫혀 있으면 `false`를 반환합니다.
     */
    public fun trySend(command: C): Boolean =
        channel.trySend(Entry(command = command, result = null)).isSuccess

    /**
     * 대기열에 들어온 명령을 FIFO 순서로 [handler]에 전달해 끝없이 처리합니다.
     *
     * [handler]에서 발생한 일반 `Exception`은 [submit] 요청의 경우 호출자에게 전달하고,
     * [trySend] 요청의 경우 무시해 루프를 유지합니다. 치명적 `Error`는 루프를 종료하고 전파합니다.
     *
     * @throws IllegalStateException 이미 [run]이 실행 중이거나 종료된 인스턴스에서 다시 호출할 때 던집니다.
     */
    public suspend fun run(handler: suspend (C) -> R): Nothing =
        run(onDroppedError = {}, handler = handler)

    /**
     * 대기열에 들어온 명령을 FIFO 순서로 [handler]에 전달해 끝없이 처리합니다.
     *
     * [handler]에서 발생한 일반 `Exception`은 [submit] 요청의 경우 호출자에게 전달하고,
     * [trySend] 요청의 경우 [onDroppedError]에 전달해 루프를 유지합니다.
     * 치명적 `Error`는 삼키지 않고 대기 중인 요청을 취소한 뒤 그대로 전파합니다.
     * [run] 코루틴이 취소되면 채널을 닫고 남은 모든 [submit] 대기자를 취소한 뒤 취소 예외를 다시 던집니다.
     *
     * @throws IllegalStateException 이미 [run]이 실행 중이거나 종료된 인스턴스에서 다시 호출할 때 던집니다.
     */
    public suspend fun run(
        onDroppedError: (Throwable) -> Unit,
        handler: suspend (C) -> R,
    ): Nothing {
        lock.withLock {
            check(state == RunnerState.IDLE) {
                when (state) {
                    RunnerState.RUNNING -> "SerialRunner.run은 동시에 둘 이상 실행할 수 없습니다."
                    RunnerState.CLOSED -> "이미 종료된 SerialRunner는 다시 실행할 수 없습니다."
                    RunnerState.IDLE -> ""
                }
            }
            state = RunnerState.RUNNING
        }
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = channel.receive()
                val result = entry.result
                if (result != null && result.isCancelled) continue
                try {
                    val value = handler(entry.command)
                    result?.complete(value)
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive) {
                        result?.cancel(cancelled)
                        throw cancelled
                    }
                    if (result != null) {
                        result.completeExceptionally(cancelled)
                    } else {
                        onDroppedError(cancelled)
                    }
                } catch (error: Exception) {
                    if (result != null) {
                        result.completeExceptionally(error)
                    } else {
                        onDroppedError(error)
                    }
                } catch (fatal: Throwable) {
                    result?.completeExceptionally(fatal)
                    throw fatal
                }
            }
        } catch (cancelled: CancellationException) {
            closeAndDrain(cancelled)
            throw cancelled
        } catch (error: Throwable) {
            closeAndDrain(CancellationException("SerialRunner stopped", error))
            throw error
        }
    }

    private fun closeAndDrain(stopCause: CancellationException) {
        lock.withLock {
            state = RunnerState.CLOSED
        }
        channel.close(stopCause)
        while (true) {
            val pending = channel.tryReceive().getOrNull() ?: break
            pending.result?.cancel(stopCause)
        }
    }

    private enum class RunnerState {
        IDLE,
        RUNNING,
        CLOSED,
    }

    private class Entry<C, R>(
        val command: C,
        val result: CompletableDeferred<R>?,
    )
}
