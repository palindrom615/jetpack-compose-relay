package io.relaykotlin.runtime.store

expect class StoreLock() {
    fun <T> withLock(block: () -> T): T
}

/**
 * Identity token for the calling thread, used to detect re-entrant calls
 * (e.g. [RelayPublishQueue.run] from inside a subscriber callback) without
 * blocking unrelated threads. Compared by reference/equality only.
 */
expect fun currentThreadToken(): Any
