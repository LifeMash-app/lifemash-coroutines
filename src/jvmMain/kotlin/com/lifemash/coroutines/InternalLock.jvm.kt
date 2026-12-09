package com.lifemash.coroutines

internal actual class InternalLock actual constructor() {
    actual fun <T> withLock(action: () -> T): T = synchronized(this) { action() }
}
