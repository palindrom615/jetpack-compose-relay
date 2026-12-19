package io.relaykotlin.runtime.store

/**
 * Mirrors Meta Relay `RelayPublishQueue`: batches pending store updates and
 * payloads and drains them in deterministic FIFO order (parity item 19).
 *
 * This is the store's actual publish path, not a standalone helper:
 * [RelayStore.publish] and [RelayStore.commitUpdate] enqueue onto
 * [RelayStore.publishQueue] and drain it immediately, so a single publish
 * behaves exactly as a direct merge+notify. Explicit staging
 * (`queue.commitUpdate { ... }; queue.commitSource(...); queue.run()`)
 * batches several works into one merge and one subscriber notification
 * round. Work enqueued re-entrantly from a subscriber callback during a
 * drain is deferred until the current batch's notifications finish, then
 * drained in order — subscribers never observe nested/interleaved states.
 *
 * If a work item throws (e.g. a `commitUpdate` updater), works already
 * applied in that batch stay applied and their notifications fire; the
 * failing work is dropped, later queued works stay queued for the next
 * [run], and the exception propagates to the caller whose [run] drained it.
 * Note this means a re-entrantly enqueued work's failure surfaces from the
 * outermost publish/commit call, not from the enqueueing callback.
 *
 * Thread-safe: enqueue/drain state is serialized on internal locks. A
 * [run] from another thread blocks until the active drain finishes (and
 * then drains anything left), so `publish`/`commitUpdate` stay synchronous
 * for the calling thread; only same-thread re-entrant [run] calls defer.
 */
public class RelayPublishQueue(
    private val store: RelayStore,
) {
    internal sealed interface PendingWork {
        data class SourceWork(val source: RecordSource) : PendingWork
        data class UpdaterWork(val updater: (RecordSourceProxy) -> Unit) : PendingWork
    }

    private val lock = StoreLock()
    private val drainLock = StoreLock()
    private val queue = ArrayDeque<PendingWork>()
    private val runningThreads = mutableSetOf<Any>()

    public fun commitSource(source: RecordSource) {
        lock.withLock { queue.addLast(PendingWork.SourceWork(source)) }
    }

    public fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
        lock.withLock { queue.addLast(PendingWork.UpdaterWork(updater)) }
    }

    /** Puts unapplied works back at the front, preserving FIFO order. */
    internal fun requeueFront(works: List<PendingWork>) {
        if (works.isEmpty()) return
        lock.withLock {
            for (work in works.asReversed()) queue.addFirst(work)
        }
    }

    public fun run() {
        val token = currentThreadToken()
        val alreadyRunning = lock.withLock {
            if (token in runningThreads) {
                true
            } else {
                runningThreads.add(token)
                false
            }
        }
        if (alreadyRunning) return
        try {
            drainLock.withLock {
                while (true) {
                    val batch = lock.withLock {
                        if (queue.isEmpty()) {
                            null
                        } else {
                            val drained = ArrayList<PendingWork>(queue.size)
                            while (queue.isNotEmpty()) drained.add(queue.removeFirst())
                            drained
                        }
                    } ?: break
                    store.applyPublishBatch(batch)
                }
            }
        } finally {
            lock.withLock { runningThreads.remove(token) }
        }
    }
}
