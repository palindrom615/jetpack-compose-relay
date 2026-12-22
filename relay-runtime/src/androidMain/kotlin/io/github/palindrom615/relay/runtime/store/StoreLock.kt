package io.github.palindrom615.relay.runtime.store

import java.util.concurrent.locks.ReentrantLock

public actual class StoreLock {
    private val lock = ReentrantLock()

    public actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }
}

public actual fun currentThreadToken(): Any = Thread.currentThread()
