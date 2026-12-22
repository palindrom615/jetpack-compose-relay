package io.github.palindrom615.relay.runtime.store

public expect class StoreLock() {
    public fun <T> withLock(block: () -> T): T
}

/**
 * Identity token for the calling thread, used to detect re-entrant calls
 * (e.g. [RelayPublishQueue.run] from inside a subscriber callback) without
 * blocking unrelated threads. Compared by reference/equality only.
 */
public expect fun currentThreadToken(): Any
