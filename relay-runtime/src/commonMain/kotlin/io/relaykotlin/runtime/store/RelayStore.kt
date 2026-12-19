package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.query.ConcreteRequest

fun interface Disposable {
    fun dispose()
}

/**
 * Result of [RelayStore.check], mirroring relay-runtime's `Availability`:
 * - [AVAILABLE]: all data is present and fresh.
 * - [STALE]: all data is present but at least one seen record was invalidated
 *   (via [RelayStore.invalidateStore], [RelayStore.invalidateRecord], or
 *   `RecordProxy.invalidateRecord`) and not republished since. Stale data may
 *   still be rendered (`STORE_ONLY`, cached-first `STORE_AND_NETWORK`), but
 *   `STORE_OR_NETWORK` must refetch.
 * - [MISSING]: some required data is absent (takes precedence over [STALE]).
 */
enum class Availability {
    AVAILABLE,
    STALE,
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

const val INVALIDATED_AT_KEY: String = "__invalidated_at"

/**
 * Relay Normalized Store with:
 * - Reactive subscriptions (only notified when seenRecords intersect updatedRecordIDs)
 * - Reference-counted `retain` + `gcReleaseBufferSize` + mark-and-sweep `gc()`
 * - Store & record invalidation (`invalidateStore`, `invalidateRecord`)
 * - Layered optimistic updates with clean rollback
 */
class RelayStore(
    initialSource: RecordSource = RecordSource(),
    private val missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler),
    private val gcReleaseBufferSize: Int = 0,
) {
    private val lock = StoreLock()
    private val baseSource: RecordSource = initialSource
    private val optimisticUpdates = mutableListOf<OptimisticUpdate>()
    private val subscribers = mutableSetOf<Subscription>()
    private val subscribersByRecord = mutableMapOf<DataID, MutableSet<Subscription>>()
    private val retainedRoots = mutableMapOf<DataID, Int>()
    private val releaseBuffer = ArrayDeque<DataID>()
    private var globalEpoch: Long = 0L
    private var globalInvalidatedAt: Long = -1L
    private val recordPublishedEpoch = mutableMapOf<DataID, Long>()

    private class Subscription(
        var snapshot: Snapshot,
        val callback: (Snapshot) -> Unit,
    )

    private fun currentSource(): RecordSource {
        if (optimisticUpdates.isEmpty()) return baseSource
        val overlay = OverlayRecordSource(baseSource)
        val proxy = RecordSourceProxy(overlay)
        for (update in optimisticUpdates) {
            update.apply(proxy)
        }
        return overlay
    }

    /**
     * Marks every record published so far as stale: [check] returns
     * [Availability.STALE] (not [Availability.MISSING]) for operations whose
     * data is present until each seen record is republished. Records
     * published after this call are fresh. Does not delete any data and does
     * not notify subscribers, matching relay-runtime: mounted queries do not
     * refetch solely because of invalidation; the next fetch-policy
     * evaluation (mount, fetchKey/variables change, refetch) observes it.
     */
    fun invalidateStore() {
        lock.withLock {
            globalEpoch++
            globalInvalidatedAt = globalEpoch
        }
    }

    /**
     * Marks a single record stale (see [Availability.STALE]). No-op if the
     * record does not exist. Republishing the record (e.g. refetching a query
     * that includes it) clears the stale mark. Equivalent to
     * `commitUpdate { it.get(dataID)?.invalidateRecord() }`.
     */
    fun invalidateRecord(dataID: DataID) {
        commitUpdate { proxy -> proxy.get(dataID)?.invalidateRecord() }
    }

    fun publish(source: RecordSource) {
        val callbacksToFire = lock.withLock {
            val updatedIDs = mergeLocked(source)
            if (updatedIDs.isNotEmpty()) collectNotificationsLocked(updatedIDs) else emptyList()
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
    }

    /**
     * Atomically removes [update] from the optimistic layer and merges
     * [source] into the base source, notifying subscribers once with the
     * post-replacement state. This is how a mutation's server payload
     * replaces its optimistic update without subscribers ever observing an
     * intermediate revert to the pre-mutation value.
     */
    fun publishReplacingOptimistic(update: OptimisticUpdate, source: RecordSource) {
        val callbacksToFire = lock.withLock {
            optimisticUpdates.remove(update)
            val updatedIDs = mergeLocked(source)
            // Notify even if the merge changed nothing: removing the
            // optimistic layer itself may change visible data.
            collectNotificationsLocked(updatedIDs + source.entries().keys)
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
    }

    /**
     * Atomically removes [update] and applies a local [updater] to the base
     * source (mutation completed without data but with an updater).
     */
    fun commitUpdateReplacingOptimistic(
        update: OptimisticUpdate,
        updater: (RecordSourceProxy) -> Unit,
    ) {
        val callbacksToFire = lock.withLock {
            optimisticUpdates.remove(update)
            val overlay = OverlayRecordSource(baseSource)
            updater(RecordSourceProxy(overlay, invalidateStore = { invalidateStore() }))
            val delta = overlay.deltaEntries()
            val updatedIDs = mergeLocked(RecordSource(delta), clearInvalidated = false)
            collectNotificationsLocked(updatedIDs + delta.keys)
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
    }

    /**
     * Merges [source] into the base source; caller must hold [lock].
     * [clearInvalidated] is true for server payloads (republishing clears
     * staleness) and false for local updaters, which may deliberately
     * invalidate records.
     */
    private fun mergeLocked(source: RecordSource, clearInvalidated: Boolean = true): Set<DataID> {
        globalEpoch++
        val updatedIDs = mutableSetOf<DataID>()
        for ((id, incoming) in source.entries()) {
            if (incoming == null) {
                if (baseSource.has(id) && !baseSource.isDeleted(id)) {
                    baseSource.delete(id)
                    updatedIDs.add(id)
                }
            } else {
                val cleanIncoming = incoming.copyDeep().also {
                    if (clearInvalidated) it.fields.remove(INVALIDATED_AT_KEY)
                }
                recordPublishedEpoch[id] = globalEpoch
                val existing = baseSource.get(id)
                if (existing == null) {
                    baseSource.set(id, cleanIncoming)
                    updatedIDs.add(id)
                } else {
                    if (clearInvalidated) existing.fields.remove(INVALIDATED_AT_KEY)
                    var changed = false
                    for ((fieldKey, fieldValue) in cleanIncoming.fields) {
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
        return updatedIDs
    }

    fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
        val callbacksToFire = lock.withLock {
            val overlay = OverlayRecordSource(baseSource)
            updater(RecordSourceProxy(overlay, invalidateStore = { invalidateStore() }))
            val delta = overlay.deltaEntries()
            if (delta.isEmpty()) return@withLock emptyList()
            globalEpoch++
            val updatedIDs = mutableSetOf<DataID>()
            for ((id, next) in delta) {
                val prev = baseSource.get(id)
                if (next == null) {
                    if (!baseSource.isDeleted(id)) {
                        baseSource.delete(id)
                        updatedIDs.add(id)
                    }
                } else if (prev != next) {
                    baseSource.set(id, next)
                    // A locally written record is fresh w.r.t. a prior
                    // invalidateStore(); an explicit __invalidated_at flag
                    // in the delta still marks it stale in check().
                    recordPublishedEpoch[id] = globalEpoch
                    updatedIDs.add(id)
                }
            }
            if (updatedIDs.isNotEmpty()) collectNotificationsLocked(updatedIDs) else emptyList()
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
    }

    fun lookup(selector: SingularReaderSelector): Snapshot = lock.withLock {
        RelayReader(currentSource(), missingFieldHandlers).read(selector)
    }

    fun check(operation: OperationDescriptor): Availability {
        val snapshot = lookup(operation.root)
        if (snapshot.isMissingData || snapshot.data == null) {
            return Availability.MISSING
        }
        val source = currentSource()
        for (id in snapshot.seenRecords) {
            val rec = source.get(id)
            if (rec?.getScalar(INVALIDATED_AT_KEY) == true) {
                return Availability.STALE
            }
            if (globalInvalidatedAt >= 0L) {
                val pubEpoch = recordPublishedEpoch[id] ?: -1L
                if (pubEpoch <= globalInvalidatedAt) {
                    return Availability.STALE
                }
            }
        }
        return Availability.AVAILABLE
    }

    fun subscribe(snapshot: Snapshot, callback: (Snapshot) -> Unit): Disposable {
        val sub = Subscription(snapshot, callback)
        subscribers.add(sub)
        indexSubscription(sub, snapshot.seenRecords)
        return Disposable {
            if (subscribers.remove(sub)) {
                unindexSubscription(sub, sub.snapshot.seenRecords)
            }
        }
    }

    private fun indexSubscription(sub: Subscription, recordIDs: Set<DataID>) {
        for (id in recordIDs) {
            subscribersByRecord.getOrPut(id) { mutableSetOf() }.add(sub)
        }
    }

    private fun unindexSubscription(sub: Subscription, recordIDs: Set<DataID>) {
        for (id in recordIDs) {
            val set = subscribersByRecord[id]
            if (set != null) {
                set.remove(sub)
                if (set.isEmpty()) subscribersByRecord.remove(id)
            }
        }
    }

    private fun updateSubscriptionIndex(sub: Subscription, prevSeen: Set<DataID>, nextSeen: Set<DataID>) {
        if (prevSeen == nextSeen) return
        for (removed in prevSeen) {
            if (removed !in nextSeen) {
                val set = subscribersByRecord[removed]
                if (set != null) {
                    set.remove(sub)
                    if (set.isEmpty()) subscribersByRecord.remove(removed)
                }
            }
        }
        for (added in nextSeen) {
            if (added !in prevSeen) {
                subscribersByRecord.getOrPut(added) { mutableSetOf() }.add(sub)
            }
        }
    }

    fun retain(operation: OperationDescriptor): Disposable {
        val rootId = operation.root.dataID
        releaseBuffer.remove(rootId)
        retainedRoots[rootId] = (retainedRoots[rootId] ?: 0) + 1
        var disposed = false
        return Disposable {
            if (!disposed) {
                disposed = true
                val count = (retainedRoots[rootId] ?: 1) - 1
                if (count <= 0) {
                    retainedRoots.remove(rootId)
                    if (gcReleaseBufferSize > 0) {
                        releaseBuffer.remove(rootId)
                        releaseBuffer.addLast(rootId)
                        while (releaseBuffer.size > gcReleaseBufferSize) {
                            releaseBuffer.removeFirst()
                        }
                    }
                } else {
                    retainedRoots[rootId] = count
                }
            }
        }
    }

    /**
     * Mark-and-sweep garbage collection: keeps only records reachable from retained roots
     * or roots currently protected by the [gcReleaseBufferSize] FIFO buffer.
     */
    fun gc() {
        val reachable = mutableSetOf<DataID>()
        val queue = ArrayDeque<DataID>()
        for (rootId in retainedRoots.keys + releaseBuffer) {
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
        // Validate against a throwaway overlay first: an updater that throws
        // must not enter the optimistic layer, where it would re-throw on
        // every subsequent read. (Updaters must be pure: the layer is
        // re-applied on each read until overlay caching lands, parity 24.)
        update.apply(RecordSourceProxy(OverlayRecordSource(currentSource())))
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

    /**
     * Snapshot of the base source WITHOUT the optimistic layer. Server
     * payloads normalize against this so optimistic values never leak into
     * the base store or into server updaters' reads.
     */
    fun getBaseRecordSourceSnapshot(): RecordSource = baseSource

    /**
     * Pretty-prints the current normalized store state for Logcat / debugging.
     */
    fun dumpDebugString(): String = buildString {
        val snap = currentSource()
        appendLine("=== RelayStore (${snap.size()} records) ===")
        for ((id, record) in snap.entries().entries.sortedBy { it.key }) {
            if (record == null) {
                appendLine("  $id: <DELETED>")
            } else {
                appendLine("  $id (${record.typename}):")
                for ((k, v) in record.fields.entries.sortedBy { it.key }) {
                    appendLine("    $k = $v")
                }
            }
        }
    }

    private fun collectNotificationsLocked(updatedIDs: Set<DataID>): List<Pair<(Snapshot) -> Unit, Snapshot>> {
        if (updatedIDs.isEmpty() || subscribers.isEmpty()) return emptyList()
        val affected = mutableSetOf<Subscription>()
        for (id in updatedIDs) {
            subscribersByRecord[id]?.let { affected.addAll(it) }
        }
        if (affected.isEmpty()) return emptyList()
        val source = currentSource()
        val reader = RelayReader(source, missingFieldHandlers)
        val pending = mutableListOf<Pair<(Snapshot) -> Unit, Snapshot>>()
        for (sub in affected) {
            val rawNext = reader.read(sub.snapshot.selector)
            @Suppress("UNCHECKED_CAST")
            val recycledData = recycleNodesInto(sub.snapshot.data, rawNext.data) as? Map<String, Any?>
            val next = rawNext.copy(data = recycledData)
            updateSubscriptionIndex(sub, sub.snapshot.seenRecords, next.seenRecords)
            if (next.data !== sub.snapshot.data || next.isMissingData != sub.snapshot.isMissingData) {
                sub.snapshot = next
                pending.add(sub.callback to next)
            }
        }
        return pending
    }

    private fun notifySubscribers(updatedIDs: Set<DataID>) {
        val pending = lock.withLock { collectNotificationsLocked(updatedIDs) }
        pending.forEach { (cb, snap) -> cb(snap) }
    }

    private fun notifyAllSubscribers() {
        if (subscribers.isEmpty()) return
        val source = currentSource()
        val reader = RelayReader(source, missingFieldHandlers)
        for (sub in subscribers.toList()) {
            val rawNext = reader.read(sub.snapshot.selector)
            @Suppress("UNCHECKED_CAST")
            val recycledData = recycleNodesInto(sub.snapshot.data, rawNext.data) as? Map<String, Any?>
            val next = rawNext.copy(data = recycledData)
            updateSubscriptionIndex(sub, sub.snapshot.seenRecords, next.seenRecords)
            if (next.data !== sub.snapshot.data || next.isMissingData != sub.snapshot.isMissingData) {
                sub.snapshot = next
                sub.callback(next)
            }
        }
    }
}
