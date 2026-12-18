package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.query.ConcreteRequest

fun interface Disposable {
    fun dispose()
}

enum class Availability {
    AVAILABLE,
    MISSING,
}

data class OperationDescriptor(
    val request: ConcreteRequest,
    val variables: Map<String, Any?> = emptyMap(),
    val root: SingularReaderSelector = SingularReaderSelector(
        dataID = ROOT_ID,
        node = request.fragment,
        variables = variables,
    ),
)

fun interface OptimisticUpdate {
    fun apply(store: RecordSourceProxy)
}

/**
 * Relay Normalized Store with:
 * - Reactive subscriptions (only notified when seenRecords intersect updatedRecordIDs)
 * - Reference-counted `retain` + mark-and-sweep `gc()`
 * - Layered optimistic updates with clean rollback
 */
class RelayStore(
    initialSource: RecordSource = RecordSource(),
    private val missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler),
) {
    private val baseSource: RecordSource = initialSource
    private val optimisticUpdates = mutableListOf<OptimisticUpdate>()
    private val subscribers = mutableSetOf<Subscription>()
    private val retainedRoots = mutableMapOf<DataID, Int>()

    private class Subscription(
        var snapshot: Snapshot,
        val callback: (Snapshot) -> Unit,
    )

    private fun currentSource(): RecordSource {
        if (optimisticUpdates.isEmpty()) return baseSource
        val layered = RecordSource(baseSource.entries())
        val proxy = RecordSourceProxy(layered)
        for (update in optimisticUpdates) {
            update.apply(proxy)
        }
        return layered
    }

    fun publish(source: RecordSource) {
        val updatedIDs = mutableSetOf<DataID>()
        for ((id, incoming) in source.entries()) {
            if (incoming == null) {
                if (baseSource.has(id) && !baseSource.isDeleted(id)) {
                    baseSource.delete(id)
                    updatedIDs.add(id)
                }
            } else {
                val existing = baseSource.get(id)
                if (existing == null) {
                    baseSource.set(id, incoming.copyDeep())
                    updatedIDs.add(id)
                } else {
                    var changed = false
                    for ((fieldKey, fieldValue) in incoming.fields) {
                        if (existing.fields[fieldKey] != fieldValue) {
                            existing.fields[fieldKey] = fieldValue
                            changed = true
                        }
                    }
                    if (changed) {
                        updatedIDs.add(id)
                    }
                }
            }
        }
        if (updatedIDs.isNotEmpty()) {
            notifySubscribers(updatedIDs)
        }
    }

    fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
        val working = RecordSource(baseSource.entries())
        val before = baseSource.entries()
        updater(RecordSourceProxy(working))
        val updatedIDs = mutableSetOf<DataID>()
        val allIds = before.keys + working.getRecordIDs()
        for (id in allIds) {
            val prev = before[id]
            val next = working.get(id)
            if (prev != next) {
                if (next == null) {
                    baseSource.delete(id)
                } else {
                    baseSource.set(id, next.copyDeep())
                }
                updatedIDs.add(id)
            }
        }
        if (updatedIDs.isNotEmpty()) {
            notifySubscribers(updatedIDs)
        }
    }

    fun lookup(selector: SingularReaderSelector): Snapshot {
        return RelayReader(currentSource(), missingFieldHandlers).read(selector)
    }

    fun check(operation: OperationDescriptor): Availability {
        val snapshot = lookup(operation.root)
        return if (!snapshot.isMissingData && snapshot.data != null) {
            Availability.AVAILABLE
        } else {
            Availability.MISSING
        }
    }

    fun subscribe(snapshot: Snapshot, callback: (Snapshot) -> Unit): Disposable {
        val sub = Subscription(snapshot, callback)
        subscribers.add(sub)
        return Disposable { subscribers.remove(sub) }
    }

    fun retain(operation: OperationDescriptor): Disposable {
        val rootId = operation.root.dataID
        retainedRoots[rootId] = (retainedRoots[rootId] ?: 0) + 1
        var disposed = false
        return Disposable {
            if (!disposed) {
                disposed = true
                val count = (retainedRoots[rootId] ?: 1) - 1
                if (count <= 0) {
                    retainedRoots.remove(rootId)
                } else {
                    retainedRoots[rootId] = count
                }
            }
        }
    }

    /**
     * Mark-and-sweep garbage collection: keeps only records reachable from retained roots.
     */
    fun gc() {
        val reachable = mutableSetOf<DataID>()
        val queue = ArrayDeque<DataID>()
        for (rootId in retainedRoots.keys) {
            if (baseSource.has(rootId) && !baseSource.isDeleted(rootId)) {
                reachable.add(rootId)
                queue.add(rootId)
            }
        }

        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            val record = baseSource.get(id) ?: continue
            for (value in record.fields.values) {
                when (value) {
                    is RecordValue.LinkedRecordRef -> {
                        val refId = value.dataId
                        if (refId != null && reachable.add(refId)) {
                            queue.add(refId)
                        }
                    }
                    is RecordValue.LinkedRecordListRef -> {
                        for (refId in value.dataIds) {
                            if (refId != null && reachable.add(refId)) {
                                queue.add(refId)
                            }
                        }
                    }
                    is RecordValue.ScalarValue -> Unit
                }
            }
        }

        val toRemove = baseSource.getRecordIDs().filter { it !in reachable }
        for (id in toRemove) {
            baseSource.remove(id)
        }
    }

    fun applyOptimisticUpdate(update: OptimisticUpdate): Disposable {
        optimisticUpdates.add(update)
        notifyAllSubscribers()
        var disposed = false
        return Disposable {
            if (!disposed) {
                disposed = true
                optimisticUpdates.remove(update)
                notifyAllSubscribers()
            }
        }
    }

    fun getRecordSourceSnapshot(): RecordSource = currentSource()

    private fun notifySubscribers(updatedIDs: Set<DataID>) {
        val source = currentSource()
        val reader = RelayReader(source, missingFieldHandlers)
        for (sub in subscribers.toList()) {
            if (sub.snapshot.seenRecords.any { it in updatedIDs }) {
                val next = reader.read(sub.snapshot.selector)
                if (next.data != sub.snapshot.data || next.isMissingData != sub.snapshot.isMissingData) {
                    sub.snapshot = next
                    sub.callback(next)
                }
            }
        }
    }

    private fun notifyAllSubscribers() {
        val source = currentSource()
        val reader = RelayReader(source, missingFieldHandlers)
        for (sub in subscribers.toList()) {
            val next = reader.read(sub.snapshot.selector)
            if (next.data != sub.snapshot.data || next.isMissingData != sub.snapshot.isMissingData) {
                sub.snapshot = next
                sub.callback(next)
            }
        }
    }
}
