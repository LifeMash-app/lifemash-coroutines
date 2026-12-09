package com.lifemash.coroutines

import platform.Foundation.NSRecursiveLock

internal actual class InternalLock actual constructor() {
    private val lock = NSRecursiveLock()

    actual fun <T> withLock(action: () -> T): T {
        lock.lock()
        try {
            return action()
        } finally {
            lock.unlock()
        }
    }
}
