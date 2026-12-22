package io.github.palindrom615.relay.runtime.store

import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSThread

/**
 * iOS actual (loop6 L6-3): [NSRecursiveLock] matches the JVM/Android
 * `ReentrantLock` semantics the store relies on — the same thread may
 * re-enter (e.g. publish from inside a subscriber callback) while other
 * threads block.
 */
public actual class StoreLock {
    private val lock = NSRecursiveLock()

    public actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }
}

/**
 * The calling thread's `NSThread` object; Foundation returns the same
 * underlying object for a given thread, and Kotlin/Native Objective-C
 * interop equality is by underlying object, so set membership in
 * [RelayPublishQueue] detects same-thread re-entry. Compared by
 * equality only, never inspected.
 */
public actual fun currentThreadToken(): Any = NSThread.currentThread
