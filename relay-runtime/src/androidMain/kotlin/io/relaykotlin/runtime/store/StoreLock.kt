package io.relaykotlin.runtime.store

import java.util.concurrent.locks.ReentrantLock

actual class StoreLock {
    private val lock = ReentrantLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }
}

actual fun currentThreadToken(): Any = Thread.currentThread()
