package com.lifemash.coroutines

import kotlin.test.Test
import kotlin.test.assertEquals

class InternalLockTest {
    @Test
    fun `JVM과 iOS 모두에서 같은 스레드의 중첩 withLock 재진입이 교착 없이 동작한다`() {
        // 준비
        val lock = InternalLock()

        // 실행
        val result = lock.withLock {
            lock.withLock {
                "reentrant-ok"
            }
        }

        // 검증
        assertEquals("reentrant-ok", result)
    }
}
