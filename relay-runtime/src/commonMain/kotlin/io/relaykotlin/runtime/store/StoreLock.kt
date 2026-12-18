package io.relaykotlin.runtime.store

expect class StoreLock() {
    fun <T> withLock(block: () -> T): T
}
