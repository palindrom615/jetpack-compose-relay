package io.relaykotlin.runtime.store

/**
 * Mirrors Meta Relay `RelayPublishQueue`: batches pending store updates and payloads
 * and drains them in deterministic FIFO order, safely handling re-entrant updates
 * triggered from inside subscriber callbacks.
 */
class RelayPublishQueue(
    private val store: RelayStore,
) {
    private sealed interface PendingWork {
        data class SourceWork(val source: RecordSource) : PendingWork
        data class UpdaterWork(val updater: (RecordSourceProxy) -> Unit) : PendingWork
    }

    private val queue = ArrayDeque<PendingWork>()
    private var isRunning = false

    fun commitSource(source: RecordSource) {
        queue.addLast(PendingWork.SourceWork(source))
    }

    fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
        queue.addLast(PendingWork.UpdaterWork(updater))
    }

    fun run() {
        if (isRunning) return
        isRunning = true
        try {
            while (queue.isNotEmpty()) {
                val batch = ArrayList<PendingWork>(queue.size)
                while (queue.isNotEmpty()) {
                    batch.add(queue.removeFirst())
                }
                val overlay = OverlayRecordSource(store.getRecordSourceSnapshot())
                val proxy = RecordSourceProxy(overlay)
                for (work in batch) {
                    when (work) {
                        is PendingWork.SourceWork -> {
                            for ((id, rec) in work.source.entries()) {
                                if (rec == null) {
                                    overlay.delete(id)
                                } else {
                                    val existing = overlay.getForWrite(id)
                                    if (existing == null) {
                                        overlay.set(id, rec.copyDeep())
                                    } else {
                                        existing.fields.putAll(rec.fields)
                                    }
                                }
                            }
                        }
                        is PendingWork.UpdaterWork -> work.updater(proxy)
                    }
                }
                val delta = overlay.toDeltaRecordSource()
                if (delta.size() > 0) {
                    store.publish(delta)
                }
            }
        } finally {
            isRunning = false
        }
    }
}
