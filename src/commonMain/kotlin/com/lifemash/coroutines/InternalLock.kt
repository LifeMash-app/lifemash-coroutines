package com.lifemash.coroutines

internal expect class InternalLock() {
    fun <T> withLock(action: () -> T): T
}
