package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationArgument
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.matchesInlineFragmentType

fun interface Disposable {
    fun dispose()
}

/**
 * Schedules a GC run (parity item 18), mirroring relay-runtime's
 * `gcScheduler` option. The store calls [schedule] with a task that runs
 * one mark-and-sweep; implementations decide when (e.g. immediately, on a
 * coroutine scope after a delay, or on an idle callback). Without a
 * scheduler (the default) GC is manual via [RelayStore.gc] only, which
 * keeps tests deterministic; relay-runtime defaults to an immediate-async
 * scheduler and a release buffer of 10, this store defaults to manual GC
 * and a release buffer of 0.
 */
fun interface GcScheduler {
    fun schedule(task: () -> Unit)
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
 *
 * Thread safety (parity item 20): every public operation is serialized on
 * an internal re-entrant lock; subscriber callbacks fire outside the lock
 * (after the state change is visible) and may re-enter the store.
 * [getRecordSourceSnapshot]/[getBaseRecordSourceSnapshot] return deep
 * copies, never live references. User updaters run under the lock (they may
 * re-enter reads on the same thread) and must be pure and non-blocking.
 */
class RelayStore(
    initialSource: RecordSource = RecordSource(),
    private val missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler),
    val gcReleaseBufferSize: Int = 0,
    /** Relay Resolver implementations read by [RelayReader]; see [RelayResolverRegistry]. */
    val relayResolvers: RelayResolverRegistry = RelayResolverRegistry(),
    /** When set, retain disposal schedules GC; see [GcScheduler]. */
    private val gcScheduler: GcScheduler? = null,
) {
    private val lock = StoreLock()
    private val baseSource: RecordSource = initialSource

    init {
        // relay-runtime's store always contains the query root record.
        if (!baseSource.has(ROOT_ID)) {
            baseSource.set(
                ROOT_ID,
                Record(
                    ROOT_ID,
                    ROOT_TYPE,
                    mutableMapOf("__typename" to RecordValue.ScalarValue(ROOT_TYPE)),
                ),
            )
        }
    }
    private val optimisticUpdates = mutableListOf<OptimisticUpdate>()
    private val subscribers = mutableSetOf<Subscription>()
    private val subscribersByRecord = mutableMapOf<DataID, MutableSet<Subscription>>()
    private val retainedOperations = mutableListOf<OperationDescriptor>()
    private val releaseBuffer = ArrayDeque<OperationDescriptor>()
    private var gcHoldCounter = 0
    private var gcPending = false
    private var gcScheduled = false
    private var globalEpoch: Long = 0L
    private var globalInvalidatedAt: Long = -1L
    private val recordPublishedEpoch = mutableMapOf<DataID, Long>()

    /**
     * The store's publish queue (parity item 19): [publish] and
     * [commitUpdate] enqueue here and drain immediately. Stage several
     * works on it directly and call [RelayPublishQueue.run] to batch them
     * into one merge + one notification round.
     */
    val publishQueue: RelayPublishQueue = RelayPublishQueue(this)

    /**
     * Observability hooks wired by `RelayEnvironment` to its logger
     * (StorePublish/GcCompleted events, parity item 21). Invoked outside
     * the store lock; exceptions are swallowed so logging cannot break
     * the store. If several environments share one store, the last
     * constructed environment's logger wins.
     */
    internal var onStorePublish: ((recordCount: Int) -> Unit)? = null
    internal var onGcCompleted: ((remainingRecords: Int) -> Unit)? = null

    private fun emitStorePublish(recordCount: Int) {
        if (recordCount > 0) runCatching { onStorePublish?.invoke(recordCount) }
    }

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
        publishQueue.commitSource(source)
        publishQueue.run()
    }

    /**
     * Applies one drained [RelayPublishQueue] batch: works merge in FIFO
     * order under the store lock, subscribers are notified once with the
     * batch's final state. A throwing work drops itself, re-queues the
     * batch's remaining works, still notifies for what was applied, and
     * rethrows.
     */
    internal fun applyPublishBatch(batch: List<RelayPublishQueue.PendingWork>) {
        var failure: Throwable? = null
        var publishedCount = 0
        val callbacksToFire = lock.withLock {
            val updatedIDs = mutableSetOf<DataID>()
            for ((index, work) in batch.withIndex()) {
                try {
                    when (work) {
                        is RelayPublishQueue.PendingWork.SourceWork ->
                            updatedIDs.addAll(mergeLocked(work.source))
                        is RelayPublishQueue.PendingWork.UpdaterWork ->
                            updatedIDs.addAll(mergeUpdaterLocked(work.updater))
                    }
                } catch (t: Throwable) {
                    failure = t
                    publishQueue.requeueFront(batch.drop(index + 1))
                    break
                }
            }
            publishedCount = updatedIDs.size
            if (updatedIDs.isNotEmpty()) collectNotificationsLocked(updatedIDs) else emptyList()
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
        emitStorePublish(publishedCount)
        failure?.let { throw it }
    }

    /** Snapshot of currently retained operations (mounted/preloaded/in-flight). */
    fun retainedOperationsSnapshot(): List<OperationDescriptor> =
        lock.withLock { retainedOperations.toList() }

    /**
     * Atomically removes [update] from the optimistic layer and merges
     * [source] into the base source, notifying subscribers once with the
     * post-replacement state. This is how a mutation's server payload
     * replaces its optimistic update without subscribers ever observing an
     * intermediate revert to the pre-mutation value.
     */
    fun publishReplacingOptimistic(update: OptimisticUpdate, source: RecordSource) {
        publishQueue.run()
        var publishedCount = 0
        val callbacksToFire = lock.withLock {
            optimisticUpdates.remove(update)
            val updatedIDs = mergeLocked(source)
            publishedCount = updatedIDs.size
            // Notify even if the merge changed nothing: removing the
            // optimistic layer itself may change visible data.
            collectNotificationsLocked(updatedIDs + source.entries().keys)
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
        emitStorePublish(publishedCount)
        runPendingGcIfDrained()
    }

    /**
     * Atomically removes [update] and applies a local [updater] to the base
     * source (mutation completed without data but with an updater).
     */
    fun commitUpdateReplacingOptimistic(
        update: OptimisticUpdate,
        updater: (RecordSourceProxy) -> Unit,
    ) {
        publishQueue.run()
        var publishedCount = 0
        val callbacksToFire = lock.withLock {
            optimisticUpdates.remove(update)
            val overlay = OverlayRecordSource(baseSource)
            updater(RecordSourceProxy(overlay, invalidateStore = { invalidateStore() }))
            val delta = overlay.deltaEntries()
            val updatedIDs = mergeLocked(RecordSource(delta), clearInvalidated = false)
            publishedCount = updatedIDs.size
            collectNotificationsLocked(updatedIDs + delta.keys)
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
        emitStorePublish(publishedCount)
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
                        // A republished non-null field clears its stored
                        // field errors, mirroring RelayModernRecord.merge.
                        if (fieldKey != "__errors" && !fieldValue.isNullValue()) {
                            val errors = existing.getScalar("__errors") as? Map<*, *>
                            if (errors != null && errors.containsKey(fieldKey)) {
                                val nextErrors = errors.entries
                                    .filter { it.key.toString() != fieldKey }
                                    .associate { it.key.toString() to it.value }
                                if (nextErrors.isEmpty()) {
                                    existing.fields.remove("__errors")
                                } else {
                                    existing.setScalar("__errors", nextErrors)
                                }
                                changed = true
                            }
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
        publishQueue.commitUpdate(updater)
        publishQueue.run()
    }

    /** Applies a local updater against the base source; caller holds [lock]. */
    private fun mergeUpdaterLocked(updater: (RecordSourceProxy) -> Unit): Set<DataID> {
        val overlay = OverlayRecordSource(baseSource)
        updater(RecordSourceProxy(overlay, invalidateStore = { invalidateStore() }))
        val delta = overlay.deltaEntries()
        if (delta.isEmpty()) return emptySet()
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
        return updatedIDs
    }

    fun lookup(selector: SingularReaderSelector): Snapshot = lock.withLock {
        RelayReader(currentSource(), missingFieldHandlers, relayResolvers).read(selector)
    }

    fun check(operation: OperationDescriptor): Availability = lock.withLock {
        val snapshot = lookup(operation.root)
        val source = currentSource()
        val seenRecords = snapshot.seenRecords.toMutableSet()
        var missing = snapshot.isMissingData || snapshot.data == null
        if (operation.request.operation.selections.isNotEmpty()) {
            // relay-runtime DataChecker traverses the operation (normalization)
            // selections, not only the reader fragment: a fragment spread such
            // as a @connection pagination fragment can read present data while
            // the operation field for these exact variables was never fetched
            // (e.g. feed(first: 5) after feed(first: 2)).
            missing = checkNormalizationSelections(
                source = source,
                dataID = operation.root.dataID,
                selections = operation.request.operation.selections,
                variables = resolveOperationVariables(operation),
                seenRecords = seenRecords,
            ) || missing
        }
        if (missing) {
            return@withLock Availability.MISSING
        }
        for (id in seenRecords) {
            val rec = source.get(id)
            if (rec?.getScalar(INVALIDATED_AT_KEY) == true) {
                return@withLock Availability.STALE
            }
            if (globalInvalidatedAt >= 0L) {
                val pubEpoch = recordPublishedEpoch[id] ?: -1L
                if (pubEpoch <= globalInvalidatedAt) {
                    return@withLock Availability.STALE
                }
            }
        }
        Availability.AVAILABLE
    }

    fun subscribe(snapshot: Snapshot, callback: (Snapshot) -> Unit): Disposable {
        val sub = Subscription(snapshot, callback)
        lock.withLock {
            subscribers.add(sub)
            indexSubscription(sub, snapshot.seenRecords)
        }
        return Disposable {
            lock.withLock {
                if (subscribers.remove(sub)) {
                    unindexSubscription(sub, sub.snapshot.seenRecords)
                }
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
        lock.withLock {
            releaseBuffer.removeAll { it.sameRetainIdentityAs(operation) }
            retainedOperations.add(operation)
        }
        var disposed = false
        return Disposable {
            var needSchedule = false
            lock.withLock {
                if (!disposed) {
                    disposed = true
                    retainedOperations.remove(operation)
                    if (retainedOperations.none { it.sameRetainIdentityAs(operation) }) {
                        if (gcReleaseBufferSize > 0) {
                            releaseBuffer.removeAll { it.sameRetainIdentityAs(operation) }
                            releaseBuffer.addLast(operation)
                            if (releaseBuffer.size > gcReleaseBufferSize) {
                                // Oldest released operation leaves the buffer:
                                // its records are now collectable.
                                while (releaseBuffer.size > gcReleaseBufferSize) {
                                    releaseBuffer.removeFirst()
                                }
                                needSchedule = true
                            }
                        } else {
                            needSchedule = true
                        }
                    }
                }
            }
            if (needSchedule) scheduleGC()
        }
    }

    private fun OperationDescriptor.sameRetainIdentityAs(other: OperationDescriptor): Boolean =
        root.dataID == other.root.dataID &&
            request.params.name == other.request.params.name &&
            variables == other.variables

    /**
     * Holds GC: scheduled runs are deferred until every hold is disposed
     * (relay-runtime `holdGC`). Manual [gc] still runs immediately.
     */
    fun holdGC(): Disposable {
        lock.withLock { gcHoldCounter++ }
        var disposed = false
        return Disposable {
            var needSchedule = false
            lock.withLock {
                if (!disposed) {
                    disposed = true
                    if (gcHoldCounter > 0) gcHoldCounter--
                    if (gcHoldCounter == 0 && gcPending) {
                        gcPending = false
                        needSchedule = true
                    }
                }
            }
            if (needSchedule) scheduleGC()
        }
    }

    /**
     * Schedules a GC run through the configured [GcScheduler]. No-op
     * without a scheduler (manual [gc] only), while held (deferred to
     * hold release), or while a run is already scheduled.
     */
    fun scheduleGC() {
        val scheduler = gcScheduler ?: return
        val shouldSchedule = lock.withLock {
            when {
                gcHoldCounter > 0 || optimisticUpdates.isNotEmpty() -> {
                    gcPending = true
                    false
                }
                gcScheduled -> false
                else -> {
                    gcScheduled = true
                    true
                }
            }
        }
        if (!shouldSchedule) return
        scheduler.schedule {
            lock.withLock { gcScheduled = false }
            gc()
        }
    }

    /**
     * Mark-and-sweep garbage collection. Retained operations (and the
     * release buffer) mark only the records their normalization selections
     * reach (relay-runtime operation retention), plus handler-created
     * records reachable from a handle field such as a client @connection
     * record. Operations with no normalization selections (hand-built
     * descriptors in tests/tools) fall back to marking the whole linked
     * graph from their root record.
     *
     * Protection beyond relay-runtime (parity item 18): active subscribers'
     * seen records are marked, so a mounted
     * fragment/query snapshot never loses its records to GC even without an
     * explicit retain; in-flight operations are retained by
     * `RelayEnvironment` for their duration. While optimistic updates are
     * active GC is deferred (relay-runtime skips GC with an optimistic
     * source) and runs when the last optimistic update ends, if a
     * scheduler is configured or [gc] is called again.
     */
    fun gc() {
        val remaining = lock.withLock {
            if (optimisticUpdates.isNotEmpty()) {
                gcPending = true
                return@withLock null
            }
            gcPending = false
            val reachable = mutableSetOf<DataID>()
            for (operation in retainedOperations + releaseBuffer) {
                if (operation.request.operation.selections.isEmpty()) {
                    markLinkedGraph(operation.root.dataID, reachable)
                } else {
                    markNormalizationSelections(
                        dataID = operation.root.dataID,
                        selections = operation.request.operation.selections,
                        variables = resolveOperationVariables(operation),
                        reachable = reachable,
                    )
                }
            }
            for (sub in subscribers) {
                // Seen records only: the reader already traversed linked
                // records into seenRecords, and marking the linked graph
                // from client:root would protect the whole store.
                reachable.addAll(sub.snapshot.seenRecords)
            }
            val toRemove = baseSource.getRecordIDs().filter { it !in reachable }
            for (id in toRemove) {
                baseSource.remove(id)
            }
            baseSource.size()
        }
        if (remaining != null) runCatching { onGcCompleted?.invoke(remaining) }
    }

    /** Runs a deferred GC after optimistic updates drain, if one is pending. */
    private fun runPendingGcIfDrained() {
        val shouldRun = lock.withLock {
            if (optimisticUpdates.isEmpty() && gcPending) {
                gcPending = false
                true
            } else {
                false
            }
        }
        if (shouldRun) {
            if (gcScheduler != null) scheduleGC() else gc()
        }
    }

    private fun resolveOperationVariables(operation: OperationDescriptor): Map<String, Any?> {
        val resolved = (operation.root.variables + operation.variables).toMutableMap()
        for (def in operation.request.operation.argumentDefinitions) {
            if (!resolved.containsKey(def.name) && def.defaultValue != null) {
                resolved[def.name] = def.defaultValue
            }
        }
        return resolved
    }

    private fun resolveNormalizationArgs(
        args: List<NormalizationArgument>,
        variables: Map<String, Any?>,
    ): Map<String, Any?> {
        if (args.isEmpty()) return emptyMap()
        return args.associate { arg ->
            arg.name to when (arg) {
                is NormalizationArgument.Literal -> arg.value
                is NormalizationArgument.Variable -> variables[arg.variableName]
            }
        }
    }

    private fun typeRecordValue(source: RecordSource, record: Record, abstractKey: String): Any? =
        source.get("client:__type:${record.typename}")?.getScalar(abstractKey)
            ?: record.getScalar(abstractKey)

    /** Returns true when any operation-selected field/record is missing. */
    private fun checkNormalizationSelections(
        source: RecordSource,
        dataID: DataID,
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
        seenRecords: MutableSet<DataID>,
    ): Boolean {
        seenRecords.add(dataID)
        val record = source.get(dataID) ?: return !source.isDeleted(dataID)
        var missing = false
        for (selection in selections) {
            when (selection) {
                is NormalizationSelection.ScalarField -> {
                    if (selection.name == "__typename") continue
                    val args = resolveNormalizationArgs(selection.args, variables)
                    val key = selection.storageKey ?: StorageKey.format(selection.name, args)
                    if (!record.fields.containsKey(key)) {
                        val handled = missingFieldHandlers.firstNotNullOfOrNull {
                            it.handleScalar(selection.name, args, record, source)
                        }
                        if (handled == null) missing = true
                    }
                }
                is NormalizationSelection.LinkedField -> {
                    val args = resolveNormalizationArgs(selection.args, variables)
                    val key = selection.storageKey ?: StorageKey.format(selection.name, args)
                    if (!record.fields.containsKey(key)) {
                        val handledId = if (!selection.plural) {
                            missingFieldHandlers.firstNotNullOfOrNull {
                                it.handleLinked(selection.name, args, record, source)
                            }
                        } else {
                            null
                        }
                        if (handledId == null) {
                            missing = true
                        } else if (checkNormalizationSelections(
                                source, handledId, selection.selections, variables, seenRecords,
                            )
                        ) {
                            missing = true
                        }
                    } else if (selection.plural) {
                        for (childId in record.getLinkedRecordIds(key).orEmpty()) {
                            if (childId != null && checkNormalizationSelections(
                                    source, childId, selection.selections, variables, seenRecords,
                                )
                            ) {
                                missing = true
                            }
                        }
                    } else {
                        val childId = record.getLinkedRecordId(key)
                        if (childId != null && checkNormalizationSelections(
                                source, childId, selection.selections, variables, seenRecords,
                            )
                        ) {
                            missing = true
                        }
                    }
                }
                is NormalizationSelection.LinkedHandle -> {
                    if (selection.key.isNotEmpty()) {
                        val args = resolveNormalizationArgs(selection.args, variables)
                        val filterArgs = selection.filters?.associateWith { args[it] }
                        val handleKey = StorageKey.formatHandle(selection.key, selection.handle, filterArgs)
                        if (!record.fields.containsKey(handleKey)) {
                            missing = true
                        } else {
                            val sourceSelections = selections
                                .filterIsInstance<NormalizationSelection.LinkedField>()
                                .firstOrNull { it.name == selection.name && it.alias == selection.alias }
                                ?.selections
                                .orEmpty()
                            val childId = record.getLinkedRecordId(handleKey)
                            if (childId != null && checkNormalizationSelections(
                                    source, childId, sourceSelections, variables, seenRecords,
                                )
                            ) {
                                missing = true
                            }
                        }
                    }
                }
                is NormalizationSelection.InlineFragment -> {
                    val abstractKey = selection.abstractKey
                    val abstractValue = abstractKey?.let { typeRecordValue(source, record, it) }
                    if (abstractKey != null) {
                        seenRecords.add("client:__type:${record.typename}")
                    }
                    if (matchesInlineFragmentType(
                            type = selection.type,
                            typename = record.typename,
                            abstractKey = abstractKey,
                            abstractKeyValue = abstractValue,
                            possibleTypes = selection.possibleTypes,
                        )
                    ) {
                        if (checkNormalizationSelections(
                                source, dataID, selection.selections, variables, seenRecords,
                            )
                        ) {
                            missing = true
                        }
                    } else if (abstractKey != null && abstractValue == null && record.typename != selection.type) {
                        // DataChecker: unknown abstract-type membership is missing.
                        missing = true
                    }
                }
                is NormalizationSelection.TypeDiscriminator -> {
                    val typeID = "client:__type:${record.typename}"
                    seenRecords.add(typeID)
                    if (source.get(typeID)?.fields?.containsKey(selection.abstractKey) != true &&
                        !record.fields.containsKey(selection.abstractKey)
                    ) {
                        missing = true
                    }
                }
                is NormalizationSelection.Condition -> {
                    val conditionValue = variables[selection.condition] as? Boolean ?: false
                    if (conditionValue == selection.passingValue &&
                        checkNormalizationSelections(
                            source, dataID, selection.selections, variables, seenRecords,
                        )
                    ) {
                        missing = true
                    }
                }
                is NormalizationSelection.ClientExtension -> Unit
                is NormalizationSelection.RelayResolver -> {
                    // Resolver value is computed at read; only its root
                    // fragment selections can be missing.
                    val frag = selection.fragment
                    if (frag != null && checkNormalizationSelections(
                            source, dataID, frag.selections, variables, seenRecords,
                        )
                    ) {
                        missing = true
                    }
                }
                is NormalizationSelection.ScalarHandle -> Unit
                is NormalizationSelection.Defer -> {
                    if (checkNormalizationSelections(
                            source, dataID, selection.selections, variables, seenRecords,
                        )
                    ) {
                        missing = true
                    }
                }
                is NormalizationSelection.Stream -> {
                    if (checkNormalizationSelections(
                            source, dataID, selection.selections, variables, seenRecords,
                        )
                    ) {
                        missing = true
                    }
                }
            }
        }
        return missing
    }

    private fun markNormalizationSelections(
        dataID: DataID,
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
        reachable: MutableSet<DataID>,
    ) {
        val record = baseSource.get(dataID) ?: return
        reachable.add(dataID)
        for (selection in selections) {
            when (selection) {
                is NormalizationSelection.ScalarField -> Unit
                is NormalizationSelection.LinkedField -> {
                    val args = resolveNormalizationArgs(selection.args, variables)
                    val key = selection.storageKey ?: StorageKey.format(selection.name, args)
                    if (!record.fields.containsKey(key) && !selection.plural) {
                        missingFieldHandlers.firstNotNullOfOrNull {
                            it.handleLinked(selection.name, args, record, baseSource)
                        }?.let { handledId ->
                            markNormalizationSelections(handledId, selection.selections, variables, reachable)
                        }
                    } else if (selection.plural) {
                        for (childId in record.getLinkedRecordIds(key).orEmpty()) {
                            if (childId != null) {
                                markNormalizationSelections(childId, selection.selections, variables, reachable)
                            }
                        }
                    } else {
                        record.getLinkedRecordId(key)?.let { childId ->
                            markNormalizationSelections(childId, selection.selections, variables, reachable)
                        }
                    }
                }
                is NormalizationSelection.LinkedHandle -> {
                    if (selection.key.isNotEmpty()) {
                        val args = resolveNormalizationArgs(selection.args, variables)
                        val filterArgs = selection.filters?.associateWith { args[it] }
                        val handleKey = StorageKey.formatHandle(selection.key, selection.handle, filterArgs)
                        // Handler-created records (client connection, cloned
                        // edges/pageInfo) are not normalization-selected;
                        // mark their linked graph from the handle target.
                        record.getLinkedRecordId(handleKey)?.let { markLinkedGraph(it, reachable) }
                    }
                }
                is NormalizationSelection.InlineFragment -> {
                    val abstractKey = selection.abstractKey
                    if (abstractKey != null) {
                        val typeID = "client:__type:${record.typename}"
                        if (baseSource.get(typeID) != null) reachable.add(typeID)
                    }
                    val abstractValue = abstractKey?.let { typeRecordValue(baseSource, record, it) }
                    if (matchesInlineFragmentType(
                            type = selection.type,
                            typename = record.typename,
                            abstractKey = abstractKey,
                            abstractKeyValue = abstractValue,
                            possibleTypes = selection.possibleTypes,
                        )
                    ) {
                        markNormalizationSelections(dataID, selection.selections, variables, reachable)
                    }
                }
                is NormalizationSelection.TypeDiscriminator -> {
                    val typeID = "client:__type:${record.typename}"
                    if (baseSource.get(typeID) != null) reachable.add(typeID)
                }
                is NormalizationSelection.Condition -> {
                    val conditionValue = variables[selection.condition] as? Boolean ?: false
                    if (conditionValue == selection.passingValue) {
                        markNormalizationSelections(dataID, selection.selections, variables, reachable)
                    }
                }
                is NormalizationSelection.ClientExtension ->
                    markNormalizationSelections(dataID, selection.selections, variables, reachable)
                is NormalizationSelection.RelayResolver ->
                    selection.fragment?.let {
                        markNormalizationSelections(dataID, it.selections, variables, reachable)
                    }
                is NormalizationSelection.ScalarHandle -> Unit
                is NormalizationSelection.Defer ->
                    markNormalizationSelections(dataID, selection.selections, variables, reachable)
                is NormalizationSelection.Stream ->
                    markNormalizationSelections(dataID, selection.selections, variables, reachable)
            }
        }
    }

    private fun markLinkedGraph(rootId: DataID, reachable: MutableSet<DataID>) {
        val queue = ArrayDeque<DataID>()
        if (baseSource.has(rootId) && !baseSource.isDeleted(rootId) && reachable.add(rootId)) {
            queue.add(rootId)
        }
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            val record = baseSource.get(id) ?: continue
            for (value in record.fields.values) {
                when (value) {
                    is RecordValue.LinkedRecordRef -> {
                        val refId = value.dataId
                        if (refId != null && baseSource.get(refId) != null && reachable.add(refId)) {
                            queue.add(refId)
                        }
                    }
                    is RecordValue.LinkedRecordListRef -> {
                        for (refId in value.dataIds) {
                            if (refId != null && baseSource.get(refId) != null && reachable.add(refId)) {
                                queue.add(refId)
                            }
                        }
                    }
                    is RecordValue.ScalarValue -> Unit
                }
            }
        }
    }

    fun applyOptimisticUpdate(update: OptimisticUpdate): Disposable {
        val callbacksToFire = lock.withLock {
            // Validate against a throwaway overlay first: an updater that throws
            // must not enter the optimistic layer, where it would re-throw on
            // every subsequent read. (Updaters must be pure: the layer is
            // re-applied on each read until overlay caching lands, parity 24.)
            update.apply(RecordSourceProxy(OverlayRecordSource(currentSource())))
            optimisticUpdates.add(update)
            collectAllNotificationsLocked()
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
        var disposed = false
        return Disposable {
            val toFire = lock.withLock {
                if (disposed) {
                    emptyList()
                } else {
                    disposed = true
                    optimisticUpdates.remove(update)
                    collectAllNotificationsLocked()
                }
            }
            toFire.forEach { (cb, snap) -> cb(snap) }
            runPendingGcIfDrained()
        }
    }

    /**
     * Deep copy of the current source (base + optimistic layer). Mutating
     * the returned records never affects the store, and later store writes
     * never mutate the snapshot (parity item 20; previously this returned
     * the live source when no optimistic update was active).
     */
    fun getRecordSourceSnapshot(): RecordSource = lock.withLock {
        RecordSource(currentSource().entries())
    }

    /**
     * Deep copy of the base source WITHOUT the optimistic layer. Server
     * payloads normalize against this so optimistic values never leak into
     * the base store or into server updaters' reads.
     */
    fun getBaseRecordSourceSnapshot(): RecordSource = lock.withLock {
        RecordSource(baseSource.entries())
    }

    /**
     * Runs [block] against the live current source under the store lock,
     * for internal read-only traversals that must not pay for a snapshot
     * copy. [block] must not retain or mutate the source.
     */
    internal fun <T> readCurrentSource(block: (RecordSource) -> T): T =
        lock.withLock { block(currentSource()) }

    /**
     * Exports a versioned JSON snapshot of the BASE source for hydration /
     * offline persistence (parity item 22). The optimistic layer is not
     * exported. Restore with [importSnapshot] or [restoreSnapshot]; see
     * [RelayStorePersistence] for format/fidelity details.
     */
    fun exportSnapshot(): String =
        RelayStorePersistence.serialize(getBaseRecordSourceSnapshot())

    /**
     * Hydrates this store from a snapshot produced by [exportSnapshot]
     * (or a legacy unversioned snapshot): base contents are replaced,
     * optimistic updates are discarded, imported records are fresh (not
     * stale), retained operations/subscribers stay registered and
     * subscribers are notified with the hydrated state. Throws on
     * malformed or unsupported-version input without changing the store.
     */
    fun importSnapshot(snapshotJson: String) {
        val imported = RelayStorePersistence.deserialize(snapshotJson)
        val (callbacksToFire, importedCount) = lock.withLock {
            baseSource.replaceAll(imported)
            if (!baseSource.has(ROOT_ID)) {
                baseSource.set(
                    ROOT_ID,
                    Record(
                        ROOT_ID,
                        ROOT_TYPE,
                        mutableMapOf("__typename" to RecordValue.ScalarValue(ROOT_TYPE)),
                    ),
                )
            }
            optimisticUpdates.clear()
            globalEpoch++
            globalInvalidatedAt = -1L
            recordPublishedEpoch.clear()
            for (id in baseSource.getRecordIDs()) {
                recordPublishedEpoch[id] = globalEpoch
            }
            collectAllNotificationsLocked() to baseSource.size()
        }
        callbacksToFire.forEach { (cb, snap) -> cb(snap) }
        emitStorePublish(importedCount)
    }

    /**
     * Pretty-prints the current normalized store state for Logcat / debugging.
     */
    fun dumpDebugString(): String = buildString {
        val snap = getRecordSourceSnapshot()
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

    private fun RecordValue.isNullValue(): Boolean = when (this) {
        is RecordValue.ScalarValue -> value == null
        is RecordValue.LinkedRecordRef -> dataId == null
        is RecordValue.LinkedRecordListRef -> false
    }

    private fun collectNotificationsLocked(updatedIDs: Set<DataID>): List<Pair<(Snapshot) -> Unit, Snapshot>> {
        if (updatedIDs.isEmpty() || subscribers.isEmpty()) return emptyList()
        val affected = mutableSetOf<Subscription>()
        for (id in updatedIDs) {
            subscribersByRecord[id]?.let { affected.addAll(it) }
        }
        if (affected.isEmpty()) return emptyList()
        val source = currentSource()
        val reader = RelayReader(source, missingFieldHandlers, relayResolvers)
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

    /** Re-reads every subscriber; caller holds [lock], callbacks fire outside it. */
    private fun collectAllNotificationsLocked(): List<Pair<(Snapshot) -> Unit, Snapshot>> {
        if (subscribers.isEmpty()) return emptyList()
        val source = currentSource()
        val reader = RelayReader(source, missingFieldHandlers, relayResolvers)
        val pending = mutableListOf<Pair<(Snapshot) -> Unit, Snapshot>>()
        for (sub in subscribers.toList()) {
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

    companion object {
        /**
         * Creates a store hydrated from a snapshot produced by
         * [exportSnapshot] (or a legacy unversioned snapshot) — the
         * cold-start / SSR hydration entry point (parity item 22).
         */
        fun restoreSnapshot(
            snapshotJson: String,
            gcReleaseBufferSize: Int = 0,
        ): RelayStore = RelayStore(
            initialSource = RelayStorePersistence.deserialize(snapshotJson),
            gcReleaseBufferSize = gcReleaseBufferSize,
        )
    }
}
