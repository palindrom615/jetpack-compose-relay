@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.runtime.store

import io.github.palindrom615.relay.runtime.RelayInternalApi
import io.github.palindrom615.relay.runtime.environment.RelayLogEvent
import io.github.palindrom615.relay.runtime.environment.RelayLogger
import io.github.palindrom615.relay.runtime.network.currentTimeMillis
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.matchesInlineFragmentType

public fun interface Disposable {
    public fun dispose()
}

/**
 * Schedules a GC run (parity item 18), mirroring relay-runtime's
 * `gcScheduler` option. The store calls [schedule] with a task that runs
 * one mark-and-sweep; implementations decide when (e.g. immediately, on a
 * coroutine scope after a delay, or on an idle callback). Without a
 * scheduler (the default) GC is manual via [RelayStore.gc] only, which
 * keeps tests deterministic; relay-runtime defaults to an immediate-async
 * scheduler, this store defaults to manual GC (release buffer defaults
 * to 10 on both sides since loop2 L2-5).
 */
public fun interface GcScheduler {
    public fun schedule(task: () -> Unit)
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
public enum class Availability {
    AVAILABLE,
    STALE,
    MISSING,
}

public data class OperationDescriptor(
    val request: ConcreteRequest,
    val variables: Map<String, Any?> = emptyMap(),
    val root: SingularReaderSelector = SingularReaderSelector(
        dataID = ROOT_ID,
        node = request.fragment,
        variables = variables,
    ),
)

public fun interface OptimisticUpdate {
    public fun apply(store: RecordSourceProxy)
}

public const val INVALIDATED_AT_KEY: String = "__invalidated_at"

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
public class RelayStore(
    initialSource: RecordSource = RecordSource(),
    private val missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler),
    /**
     * Release-buffer size; relay-runtime JS defaults to 10 recently
     * released queries retained against GC (loop2 L2-5; was 0).
     */
    public val gcReleaseBufferSize: Int = 10,
    /**
     * relay-runtime `queryCacheExpirationTime` equivalent: retained
     * operations stop protecting records from GC this many milliseconds
     * after retain. Null (default) = never expire, as in JS when unset.
     */
    public val queryCacheExpirationTimeMillis: Long? = null,
    /** Clock for [queryCacheExpirationTimeMillis]; injectable for tests. */
    private val clock: () -> Long = { currentTimeMillis() },
    /** Relay Resolver implementations read by [RelayReader]; see [RelayResolverRegistry]. */
    public val relayResolvers: RelayResolverRegistry = RelayResolverRegistry(),
    /** Typed custom-scalar codecs; see [ScalarCodecRegistry]. */
    public val scalarCodecs: ScalarCodecRegistry = ScalarCodecRegistry(),
    /** When set, retain disposal schedules GC; see [GcScheduler]. */
    private val gcScheduler: GcScheduler? = null,
) {
    private val lock = StoreLock()

    /**
     * Serializes publish-queue draining and subscriber notification
     * delivery across threads so callbacks always run in strict FIFO
     * causal order and never overtake an earlier writer.
     *
     * Lock hierarchy: [deliveryLock] -> [lock] (and [RelayPublishQueue.lock]).
     * Never acquire [deliveryLock] while holding [lock].
     */
    internal val deliveryLock = StoreLock()

    private var baseSource: RecordSource = RecordSource(initialSource.entries())

    init {
        ensureRootRecordLocked()
    }

    private fun ensureRootRecordLocked() {
        // relay-runtime's initializeRecordSource creates the query root
        // at construction; GC may sweep it later when unretained (see
        // [gc]), and publish/getRoot() recreate it on demand.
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

    private fun adoptBaseSource(source: RecordSource) {
        lock.withLock {
            baseSource = source
            ensureRootRecordLocked()
        }
    }
    /** One optimistic layer plus the record IDs its delta touches. */
    private class OptimisticLayer(
        val update: OptimisticUpdate,
        var deltaKeys: Set<DataID> = emptySet(),
    )

    private val optimisticUpdates = mutableListOf<OptimisticLayer>()

    /**
     * Cached optimistic overlay (parity item 24): the layered
     * [OverlayRecordSource] chain produced by applying every optimistic
     * update once, reused by all reads until precisely invalidated — by a
     * base-source write (merge/commit/GC/import), or by an optimistic
     * layer being applied/disposed/replaced. Null means "rebuild on next
     * read"; a rebuild re-applies each updater exactly once, not per
     * lookup. [OptimisticLayer.deltaKeys] (recorded at apply/rebuild)
     * drives targeted notification: applying a layer notifies only
     * subscribers of its delta records; disposing one notifies its delta
     * plus later layers' deltas, since those re-apply over a changed
     * visible base.
     */
    private var optimisticCache: RecordSource? = null

    private val subscribers = mutableSetOf<Subscription>()
    private val subscribersByRecord = mutableMapOf<DataID, MutableSet<Subscription>>()
    private class RetainedOperation(val operation: OperationDescriptor, val retainedAtMillis: Long)
    private val retainedOperations = mutableListOf<RetainedOperation>()
    private val releaseBuffer = ArrayDeque<OperationDescriptor>()
    private var gcHoldCounter = 0
    private var gcPending = false
    private var gcScheduled = false
    private var globalEpoch: Long = 0L

    /**
     * Monotonic counter bumped whenever visible store data may have
     * changed (publish/commit/optimistic apply+dispose/replace/import/
     * GC sweep). Lets Compose hooks subscribe to the snapshot they
     * already read during composition when nothing changed in between,
     * instead of looking the fragment up a second time in their effect
     * (parity item 26).
     */
    private var changeVersionCounter: Long = 0L

    @RelayInternalApi
    public val changeVersion: Long get() = lock.withLock { changeVersionCounter }

    /** [lookup] plus the [changeVersion] the snapshot was read at, atomically. */
    @RelayInternalApi
    public fun lookupWithVersion(selector: SingularReaderSelector): Pair<Snapshot, Long> {
        val (result, enqueued) = lock.withLock {
            val (snapshot, pending) = readLocked(selector)
            (snapshot to changeVersionCounter) to pending
        }
        drainNotifications(enqueued)
        return result
    }
    private var globalInvalidatedAt: Long = -1L
    private val recordPublishedEpoch = mutableMapOf<DataID, Long>()

    /**
     * The store's publish queue (parity item 19): [publish] and
     * [commitUpdate] enqueue here and drain immediately. Stage several
     * works on it directly and call [RelayPublishQueue.run] to batch them
     * into one merge + one notification round.
     */
    public val publishQueue: RelayPublishQueue = RelayPublishQueue(this)

    /**
     * Observability hooks wired by `RelayEnvironment` to its logger
     * (StorePublish/GcCompleted events, parity item 21). Invoked outside
     * the store lock; exceptions are swallowed so logging cannot break
     * the store. If several environments share one store, the last
     * constructed environment's logger wins.
     */
    internal var onStorePublish: ((recordCount: Int) -> Unit)? = null
    internal var onGcCompleted: ((remainingRecords: Int) -> Unit)? = null

    /**
     * Logger handed to every [RelayReader] this store creates, for
     * `@required(action: LOG)` events (loop6 L6-5). Wired by
     * `RelayEnvironment` alongside the hooks above; last environment
     * sharing the store wins.
     */
    internal var relayLogger: RelayLogger? = null

    private fun emitStorePublish(recordCount: Int) {
        if (recordCount > 0) runCatching { onStorePublish?.invoke(recordCount) }
    }

    /**
     * Surfaces an isolated store-callback failure (loop8). Subscriber
     * re-reads/callbacks and the GC scheduler run user code; one
     * throwing callback must not lose the merge that triggered it,
     * block other subscribers, stall the publish queue, or (for
     * `applyOptimisticUpdate`) prevent the [Disposable] from being
     * returned and leak the optimistic layer. Failures are reported
     * through the environment logger when one is wired and swallowed
     * otherwise; the state change itself always stands.
     */
    private fun logStoreError(error: Throwable, context: String) {
        runCatching { relayLogger?.log(RelayLogEvent.StoreError(error, context)) }
    }

    private class PendingNotification(
        val subscription: Subscription,
        val snapshot: Snapshot,
        val version: Long,
    )

    private val notificationQueue = ArrayDeque<PendingNotification>()
    private var drainingNotificationsThread: Any? = null

    /**
     * Drains queued subscriber notifications outside [lock] in strict
     * FIFO causal order, isolating each callback failure.
     *
     * - Same-thread re-entry (a callback triggers another store write):
     *   returns immediately so the outer drain loop delivers the newly
     *   enqueued notifications strictly after the current batch's
     *   remaining entries — never nested or out of order.
     * - Concurrent threads: serialized on [deliveryLock] (shared with
     *   [RelayPublishQueue]) so a later writer cannot overtake an earlier
     *   writer's in-flight notifications while still ensuring every caller
     *   observes its own notifications delivered before returning.
     * - Disposed subscriptions are skipped before invocation.
     */
    private fun drainNotifications(enqueued: Boolean) {
        if (!enqueued) return
        val token = currentThreadToken()
        val alreadyDrainingOnThisThread = lock.withLock {
            drainingNotificationsThread == token
        }
        if (alreadyDrainingOnThisThread) return

        deliveryLock.withLock {
            lock.withLock {
                drainingNotificationsThread = token
            }
            try {
                while (true) {
                    val next = lock.withLock {
                        var candidate: PendingNotification? = null
                        while (notificationQueue.isNotEmpty()) {
                            val item = notificationQueue.removeFirst()
                            if (!item.subscription.disposed) {
                                candidate = item
                                break
                            }
                        }
                        candidate
                    } ?: break
                    try {
                        next.subscription.callback(next.snapshot, next.version)
                    } catch (t: Throwable) {
                        logStoreError(t, "subscriber-callback")
                    }
                }
            } finally {
                lock.withLock {
                    drainingNotificationsThread = null
                }
            }
        }
    }

    private class Subscription(
        var snapshot: Snapshot,
        val callback: (Snapshot, Long) -> Unit,
    ) {
        var disposed: Boolean = false
    }

    private fun currentSource(): RecordSource {
        if (optimisticUpdates.isEmpty()) return baseSource
        optimisticCache?.let { return it }
        var source: RecordSource = baseSource
        for (layer in optimisticUpdates) {
            val overlay = OverlayRecordSource(source)
            layer.update.apply(RecordSourceProxy(overlay))
            dropOptimisticInvalidationMarks(source, overlay)
            layer.deltaKeys = overlay.deltaEntries().keys
            source = overlay
        }
        optimisticCache = source
        return source
    }

    /**
     * Invalidating during an optimistic update is a no-op (relay-runtime
     * RelayPublishQueue._applyUpdates never reads the invalidation IDs
     * marked by optimistic updaters; the proxy's invalidateStore is
     * likewise unwired for optimistic layers). Drop marks the layer
     * added, preserving a mark the underlying record already carried.
     * Golden-trace batch2.
     */
    private fun dropOptimisticInvalidationMarks(
        underlying: RecordSource,
        overlay: OverlayRecordSource,
    ) {
        for ((id, record) in overlay.deltaEntries()) {
            if (record != null &&
                record.fields.containsKey(INVALIDATED_AT_KEY) &&
                underlying.get(id)?.getScalar(INVALIDATED_AT_KEY) != true
            ) {
                record.fields.remove(INVALIDATED_AT_KEY)
            }
        }
    }

    /** Drops the cached optimistic overlay; next read rebuilds it once. */
    private fun invalidateOptimisticCacheLocked() {
        optimisticCache = null
    }

    /**
     * Record IDs whose visible value may change when [update]'s layer is
     * removed: its own delta plus every later layer's delta. Caller must
     * call this before removing the layer.
     */
    private fun optimisticRemovalAffectedIDs(update: OptimisticUpdate): Set<DataID> {
        val index = optimisticUpdates.indexOfFirst { it.update === update }
        if (index < 0) return emptySet()
        val affected = mutableSetOf<DataID>()
        for (i in index until optimisticUpdates.size) {
            affected.addAll(optimisticUpdates[i].deltaKeys)
        }
        return affected
    }

    /**
     * Refreshes optimistic delta keys before a layer removal. A layer
     * whose updater now throws on rebuild (e.g. it depended on base
     * data that changed) must not block its own removal — that would
     * leak the layer and poison every later read (loop8). The failure
     * is logged and removal proceeds with the last known delta keys.
     */
    private fun refreshOptimisticDeltaKeysLocked() {
        try {
            currentSource()
        } catch (t: Throwable) {
            logStoreError(t, "optimistic-rebuild")
            invalidateOptimisticCacheLocked()
        }
    }

    private fun removeOptimisticLayer(update: OptimisticUpdate): Boolean {
        val index = optimisticUpdates.indexOfFirst { it.update === update }
        if (index < 0) return false
        optimisticUpdates.removeAt(index)
        invalidateOptimisticCacheLocked()
        return true
    }

    /**
     * Marks every record published so far as stale: [check] returns
     * [Availability.STALE] (ahead of [Availability.MISSING], matching
     * relay-runtime) until each seen record is republished. Records
     * published after this call are fresh. Does not delete any data and does
     * not notify subscribers, matching relay-runtime: mounted queries do not
     * refetch solely because of invalidation; the next fetch-policy
     * evaluation (mount, fetchKey/variables change, refetch) observes it.
     */
    public fun invalidateStore() {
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
    public fun invalidateRecord(dataID: DataID) {
        commitUpdate { proxy -> proxy.get(dataID)?.invalidateRecord() }
    }

    public fun publish(source: RecordSource) {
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
        val enqueued = lock.withLock {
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
            if (updatedIDs.isNotEmpty()) changeVersionCounter++
            if (updatedIDs.isNotEmpty()) enqueueNotificationsLocked(updatedIDs) else false
        }
        drainNotifications(enqueued)
        emitStorePublish(publishedCount)
        failure?.let { throw it }
    }

    /** Snapshot of currently retained operations (mounted/preloaded/in-flight). */
    public fun retainedOperationsSnapshot(): List<OperationDescriptor> =
        lock.withLock { retainedOperations.map { it.operation } }

    /**
     * Atomically removes [update] from the optimistic layer and merges
     * [source] into the base source, notifying subscribers once with the
     * post-replacement state. This is how a mutation's server payload
     * replaces its optimistic update without subscribers ever observing an
     * intermediate revert to the pre-mutation value.
     */
    public fun publishReplacingOptimistic(update: OptimisticUpdate, source: RecordSource) {
        publishQueue.run()
        var publishedCount = 0
        val enqueued = lock.withLock {
            // Ensure delta keys are recorded before computing the
            // targeted notification set (parity item 24).
            refreshOptimisticDeltaKeysLocked()
            val optimisticAffected = optimisticRemovalAffectedIDs(update)
            removeOptimisticLayer(update)
            val updatedIDs = mergeLocked(source)
            publishedCount = updatedIDs.size
            changeVersionCounter++
            // Notify even if the merge changed nothing: removing the
            // optimistic layer itself may change visible data, including
            // records only the optimistic layer touched.
            enqueueNotificationsLocked(updatedIDs + source.entries().keys + optimisticAffected)
        }
        drainNotifications(enqueued)
        emitStorePublish(publishedCount)
        runPendingGcIfDrained()
    }

    /**
     * Atomically removes [update] and applies a local [updater] to the base
     * source (mutation completed without data but with an updater).
     */
    public fun commitUpdateReplacingOptimistic(
        update: OptimisticUpdate,
        updater: (RecordSourceProxy) -> Unit,
    ) {
        publishQueue.run()
        var publishedCount = 0
        val enqueued = lock.withLock {
            refreshOptimisticDeltaKeysLocked()
            val optimisticAffected = optimisticRemovalAffectedIDs(update)
            removeOptimisticLayer(update)
            val overlay = OverlayRecordSource(baseSource)
            updater(RecordSourceProxy(overlay, invalidateStore = { invalidateStore() }))
            val delta = overlay.deltaEntries()
            val updatedIDs = mergeLocked(RecordSource.adopting(delta), clearInvalidated = false, adoptNewRecords = true)
            publishedCount = updatedIDs.size
            changeVersionCounter++
            enqueueNotificationsLocked(updatedIDs + delta.keys + optimisticAffected)
        }
        drainNotifications(enqueued)
        emitStorePublish(publishedCount)
    }

    /**
     * Merges [source] into the base source; caller must hold [lock].
     * [clearInvalidated] is true for server payloads (republishing clears
     * staleness) and false for local updaters, which may deliberately
     * invalidate records.
     */
    private fun mergeLocked(
        source: RecordSource,
        clearInvalidated: Boolean = true,
        adoptNewRecords: Boolean = false,
    ): Set<DataID> {
        globalEpoch++
        val updatedIDs = mutableSetOf<DataID>()
        var baseMutated = false
        for ((id, incoming) in source.entries()) {
            if (incoming == null) {
                if (baseSource.has(id) && !baseSource.isDeleted(id)) {
                    baseSource.delete(id)
                    updatedIDs.add(id)
                    baseMutated = true
                }
            } else {
                recordPublishedEpoch[id] = globalEpoch
                val existing = baseSource.get(id)
                if (existing == null) {
                    // New record: copy so later caller mutation of the
                    // incoming source cannot leak into the store — unless
                    // the source is adopted (exclusively owned delta,
                    // loop2 L2-7), where adoption is safe and free.
                    val cleanIncoming = (if (adoptNewRecords) incoming else incoming.copyDeep()).also {
                        if (clearInvalidated) it.fields.remove(INVALIDATED_AT_KEY)
                    }
                    baseSource.set(id, cleanIncoming)
                    updatedIDs.add(id)
                    baseMutated = true
                } else {
                    if (clearInvalidated &&
                        existing.fields.remove(INVALIDATED_AT_KEY) != null
                    ) {
                        baseMutated = true
                    }
                    var changed = false
                    // Typename change (loop8): a republished record whose
                    // concrete type differs (interface member change, or
                    // an "Unknown" placeholder learning its real type)
                    // must not keep the stale typename — reader
                    // __typename and inline-fragment matching key off
                    // Record.typename, so ignoring it silently served
                    // the old type. Replace the record, preserving
                    // merged fields; an incoming "Unknown"/empty type
                    // never downgrades a known one, and the query root
                    // keeps its intrinsic type.
                    var target = existing
                    if (id != ROOT_ID &&
                        incoming.typename.isNotEmpty() && incoming.typename != "Unknown" &&
                        incoming.typename != existing.typename
                    ) {
                        target = Record(id, incoming.typename, existing.fields)
                        target.setScalar("__typename", incoming.typename)
                        baseSource.set(id, target)
                        changed = true
                    }
                    // Publish copy avoidance (parity item 25): compare
                    // against the incoming record directly and copy only
                    // field values that actually change; an unchanged
                    // record costs no copyDeep at all.
                    val incomingErrors = incoming.getScalar("__errors") as? Map<*, *>
                    for ((fieldKey, fieldValue) in incoming.fields) {
                        if (clearInvalidated && fieldKey == INVALIDATED_AT_KEY) continue
                        if (fieldKey == "__errors") continue
                        if (target.fields[fieldKey] != fieldValue) {
                            target.fields[fieldKey] = fieldValue.copyForPublish()
                            changed = true
                        }
                        // A republished field without a new error clears
                        // any stored field error for that key (both
                        // non-null and clean-null republishes), mirroring
                        // RelayModernRecord.merge + RelayResponseNormalizer.
                        if (incomingErrors == null || !incomingErrors.containsKey(fieldKey)) {
                            val targetErrors = target.getScalar("__errors") as? Map<*, *>
                            if (targetErrors != null && targetErrors.containsKey(fieldKey)) {
                                target.clearFieldError(fieldKey)
                                changed = true
                            }
                        }
                    }
                    val incomingErrorsVal = incoming.fields["__errors"]
                    if (incomingErrorsVal != null && target.fields["__errors"] != incomingErrorsVal) {
                        target.fields["__errors"] = incomingErrorsVal.copyForPublish()
                        changed = true
                    }
                    if (changed) {
                        updatedIDs.add(id)
                        baseMutated = true
                    }
                }
            }
        }
        // A base write can change what optimistic updaters read/produce:
        // drop the cached overlay (rebuilt once on next read, item 24).
        if (baseMutated) invalidateOptimisticCacheLocked()
        return updatedIDs
    }

    /**
     * Applies a sparse delta to the BASE source (parity item 23): [block]
     * mutates an [OverlayRecordSource] layered over the live base source
     * under the store lock, so only records the block actually touches are
     * copied (copy-on-write in [OverlayRecordSource.getForWrite]) and only
     * those delta records are merged/notified — O(delta), independent of
     * store size. Returning false discards the overlay without publishing.
     * Used for `@defer`/`@stream` incremental chunks, which previously
     * deep-copied the whole store per chunk.
     */
    internal fun applyBaseDelta(block: (OverlayRecordSource) -> Boolean): Boolean {
        publishQueue.run()
        var publishedCount = 0
        var applied = false
        val enqueued = lock.withLock {
            val overlay = OverlayRecordSource(baseSource)
            if (!block(overlay)) {
                false
            } else {
                applied = true
                val updatedIDs = mergeLocked(RecordSource.adopting(overlay.deltaEntries()), adoptNewRecords = true)
                publishedCount = updatedIDs.size
                if (updatedIDs.isNotEmpty()) changeVersionCounter++
                enqueueNotificationsLocked(updatedIDs)
            }
        }
        drainNotifications(enqueued)
        emitStorePublish(publishedCount)
        return applied
    }

    public fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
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
                    invalidateOptimisticCacheLocked()
                }
            } else if (prev != next) {
                baseSource.set(id, next)
                invalidateOptimisticCacheLocked()
                // A locally written record is fresh w.r.t. a prior
                // invalidateStore(); an explicit __invalidated_at flag
                // in the delta still marks it stale in check().
                recordPublishedEpoch[id] = globalEpoch
                updatedIDs.add(id)
            }
        }
        return updatedIDs
    }

    public fun lookup(selector: SingularReaderSelector): Snapshot {
        val (snapshot, enqueued) = lock.withLock { readLocked(selector) }
        drainNotifications(enqueued)
        return snapshot
    }

    /**
     * Reader over the current source with the client-edge
     * materialization sink installed (loop6 L6-1): weak/strong client
     * records produced by a read are persisted (into the optimistic
     * overlay when one is active, else the base source) so fragment
     * refs to them resolve in later reads, and changed client records
     * are collected into [materializedChanged] for notification.
     * Caller must hold [lock].
     */
    private fun readerLocked(
        source: RecordSource,
        materializedChanged: MutableSet<DataID>,
    ): RelayReader {
        val reader = RelayReader(source, missingFieldHandlers, relayResolvers, relayLogger)
        reader.materializationSink = { materializations ->
            applyMaterializationsLocked(source, materializations, materializedChanged)
        }
        return reader
    }

    private fun applyMaterializationsLocked(
        source: RecordSource,
        materializations: List<ClientEdgeMaterialization>,
        changed: MutableSet<DataID>,
    ) {
        for (materialization in materializations) {
            for (record in materialization.records) {
                val existing = source.getForWrite(record.id)
                if (existing == null) {
                    source.set(record.id, record.copyDeep())
                    changed.add(record.id)
                    if (source === baseSource) {
                        recordPublishedEpoch[record.id] = globalEpoch
                    }
                } else if (existing.typename != record.typename ||
                    existing.fields != record.fields
                ) {
                    val copy = record.copyDeep()
                    existing.fields.clear()
                    existing.fields.putAll(copy.fields)
                    changed.add(record.id)
                    if (source === baseSource) {
                        recordPublishedEpoch[record.id] = globalEpoch
                    }
                }
            }
            val parent = source.getForWrite(materialization.parentID)
            if (parent != null &&
                parent.fields[materialization.parentStorageKey] != materialization.parentRef
            ) {
                parent.fields[materialization.parentStorageKey] = materialization.parentRef
                changed.add(materialization.parentID)
            }
        }
        if (changed.isNotEmpty()) {
            changeVersionCounter++
        }
    }

    /**
     * [lookup] under [lock], plus notifications for subscribers whose
     * seen records changed because the read materialized/updated a
     * client-edge record (e.g. a fragment subscribed on a weak record
     * whose model changed). Caller drains notifications outside [lock].
     */
    private fun readLocked(
        selector: SingularReaderSelector,
    ): Pair<Snapshot, Boolean> {
        val changed = mutableSetOf<DataID>()
        val snapshot = readerLocked(currentSource(), changed).read(selector)
        val enqueued = if (changed.isEmpty()) {
            false
        } else {
            enqueueNotificationsLocked(changed)
        }
        return snapshot to enqueued
    }

    public fun check(operation: OperationDescriptor): Availability =
        checkAndLookup(operation).first

    /**
     * [check] plus the root [Snapshot], read in one lock acquisition and
     * one reader traversal (parity item 26: `useLazyLoadQuery` previously
     * paid check's internal lookup plus its own lookup per mount).
     */
    @RelayInternalApi
    public fun checkAndLookup(
        operation: OperationDescriptor,
    ): Pair<Availability, Snapshot> {
        val (result, enqueued) = lock.withLock {
            val source = currentSource()
            val materializedChanged = mutableSetOf<DataID>()
            val snapshot = readerLocked(source, materializedChanged)
                .read(operation.root)
            val availability = checkAvailabilityLocked(operation, source, snapshot)
            val pending = if (materializedChanged.isEmpty()) {
                false
            } else {
                enqueueNotificationsLocked(materializedChanged)
            }
            (availability to snapshot) to pending
        }
        drainNotifications(enqueued)
        return result
    }

    private fun checkAvailabilityLocked(
        operation: OperationDescriptor,
        source: RecordSource,
        snapshot: Snapshot,
    ): Availability {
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
        // Stale takes precedence over missing (relay-runtime
        // RelayModernStore.check returns stale for a global invalidation
        // newer than the operation write before running DataChecker, and
        // getAvailabilityStatus checks record invalidation before the
        // missing status): an invalidated operation refetches either way,
        // and reporting missing would misstate why. Golden-trace batch2.
        for (id in seenRecords) {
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
        if (missing) {
            return Availability.MISSING
        }
        return Availability.AVAILABLE
    }

    public fun subscribe(snapshot: Snapshot, callback: (Snapshot) -> Unit): Disposable {
        val sub = Subscription(snapshot) { next, _ -> callback(next) }
        lock.withLock {
            subscribers.add(sub)
            indexSubscription(sub, snapshot.seenRecords)
        }
        return subscriptionDisposable(sub)
    }

    /**
     * Version-conditional atomic registration (loop8): registers
     * [callback] for [snapshot] only if the store has not changed
     * since [version] (the [changeVersion] the snapshot was read at,
     * e.g. from [lookupWithVersion]), returning the subscription
     * handle; returns `null` without registering when the store has
     * changed in between, so the caller can re-read and retry. This
     * closes the check-then-subscribe race in Compose hooks: a
     * publish between the composition-time read and effect-time
     * subscription registration is either observed by the re-read
     * (version mismatch) or delivered to [callback] (registered
     * first), never lost in between.
     */
    @RelayInternalApi
    public fun subscribeIfUnchanged(
        snapshot: Snapshot,
        version: Long,
        callback: (Snapshot) -> Unit,
    ): Disposable? = subscribeIfUnchangedWithVersion(snapshot, version) { next, _ ->
        callback(next)
    }

    /**
     * Like [subscribeIfUnchanged], and passes the store [changeVersion]
     * captured under the lock when each notification snapshot was
     * produced so callers never pair an earlier snapshot with a newer
     * version read outside the lock.
     */
    @RelayInternalApi
    public fun subscribeIfUnchangedWithVersion(
        snapshot: Snapshot,
        version: Long,
        callback: (Snapshot, Long) -> Unit,
    ): Disposable? {
        val sub = Subscription(snapshot, callback)
        val registered = lock.withLock {
            if (changeVersionCounter != version) {
                false
            } else {
                subscribers.add(sub)
                indexSubscription(sub, snapshot.seenRecords)
                true
            }
        }
        return if (registered) subscriptionDisposable(sub) else null
    }

    private fun subscriptionDisposable(sub: Subscription): Disposable = Disposable {
        lock.withLock {
            sub.disposed = true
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

    public fun retain(operation: OperationDescriptor): Disposable {
        lock.withLock {
            releaseBuffer.removeAll { it.sameRetainIdentityAs(operation) }
            retainedOperations.add(RetainedOperation(operation, clock()))
        }
        var disposed = false
        return Disposable {
            var needSchedule = false
            lock.withLock {
                if (!disposed) {
                    disposed = true
                    // Remove only this retain's entry (same operation may
                    // be retained multiple times; reference counting).
                    val idx = retainedOperations.indexOfFirst { it.operation === operation }
                    if (idx >= 0) retainedOperations.removeAt(idx)
                    if (retainedOperations.none { it.operation.sameRetainIdentityAs(operation) }) {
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
    public fun holdGC(): Disposable {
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
    public fun scheduleGC() {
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
        try {
            scheduler.schedule {
                // Re-check holds at run time (loop8): holdGC() taken
                // after scheduling must defer this run, not just future
                // scheduleGC() calls. Manual gc() still runs immediately.
                val deferred = lock.withLock {
                    gcScheduled = false
                    if (gcHoldCounter > 0 || optimisticUpdates.isNotEmpty()) {
                        gcPending = true
                        true
                    } else {
                        false
                    }
                }
                if (!deferred) gc()
            }
        } catch (t: Throwable) {
            // A throwing scheduler must not stick gcScheduled forever:
            // clear it and stay pending so the next scheduleGC() /
            // hold release retries.
            lock.withLock {
                gcScheduled = false
                gcPending = true
            }
            logStoreError(t, "gc-schedule")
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
     *
     * The query root ([ROOT_ID]) is NOT seeded as reachable: like
     * relay-runtime's `_collect`, it survives only when a retained/
     * buffered operation or an active subscriber marks it, and is
     * otherwise swept with any local/client-extension state stored on
     * it (golden trace gc-retain). Seeding it (loop8) preserved a root
     * record whose fields dangled to swept records. A swept root is
     * safe: lookup/check report missing data, the next publish
     * recreates it via normalization+merge, and
     * `RecordSourceProxy.getRoot()` recreates it in updaters, matching
     * JS `RelayRecordSourceProxy.getRoot`.
     */
    public fun gc() {
        val remaining = lock.withLock {
            if (optimisticUpdates.isNotEmpty()) {
                gcPending = true
                return@withLock null
            }
            gcPending = false
            val reachable = mutableSetOf<DataID>()
            val expiration = queryCacheExpirationTimeMillis
            val now = clock()
            val liveRetained = retainedOperations
                .filter { expiration == null || now - it.retainedAtMillis < expiration }
                .map { it.operation }
            for (operation in liveRetained + releaseBuffer) {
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
            // Bound recordPublishedEpoch by the live record set: epochs
            // for swept records can never be consulted again (a later
            // republish re-stamps them), so retaining them leaked one
            // entry per record ever published (loop8).
            if (recordPublishedEpoch.isNotEmpty()) {
                val liveIDs = baseSource.getRecordIDs()
                recordPublishedEpoch.keys.retainAll(liveIDs)
            }
            if (toRemove.isNotEmpty()) {
                invalidateOptimisticCacheLocked()
                changeVersionCounter++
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
                    // fragment selections can be missing. This also
                    // covers client edges to server types, whose backing
                    // field is a plain RelayResolver here: the target
                    // record's availability is a reader concern
                    // (missingClientEdges), not operation availability.
                    val frag = selection.fragment
                    if (frag != null && checkNormalizationSelections(
                            source, dataID, frag.selections, variables, seenRecords,
                        )
                    ) {
                        missing = true
                    }
                }
                is NormalizationSelection.ClientEdgeToClientObject -> {
                    // Only the backing field's root fragment can be
                    // missing; linked sub-selections are client-only.
                    val frag = selection.backingField.fragment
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
                is NormalizationSelection.RelayResolver -> {
                    selection.fragment?.let {
                        markNormalizationSelections(dataID, it.selections, variables, reachable)
                    }
                    // Client edge to a server type: retain the target
                    // record the reader materialized a weak ref to
                    // ($r:<storageKey>), so a retained operation does
                    // not lose its edge target to GC (loop6 L6-1).
                    val key = selection.storageKey ?: StorageKey.format(
                        selection.name,
                        resolveNormalizationArgs(selection.args, variables),
                    )
                    record.getLinkedRecordId("\$r:$key")?.let { targetID ->
                        if (baseSource.get(targetID) != null) reachable.add(targetID)
                    }
                }
                is NormalizationSelection.ClientEdgeToClientObject -> {
                    selection.backingField.fragment?.let {
                        markNormalizationSelections(dataID, it.selections, variables, reachable)
                    }
                    // Retain materialized client records reachable
                    // through the weak $r: ref, marking their linked
                    // sub-selections (nested client edges included).
                    val linked = selection.linkedField
                    val key = linked.storageKey ?: StorageKey.format(
                        linked.name,
                        resolveNormalizationArgs(
                            linked.args.ifEmpty { selection.backingField.args },
                            variables,
                        ),
                    )
                    if (linked.plural) {
                        for (childID in record.getLinkedRecordIds("\$r:$key").orEmpty()) {
                            if (childID != null) {
                                markNormalizationSelections(
                                    childID, linked.selections, variables, reachable,
                                )
                            }
                        }
                    } else {
                        record.getLinkedRecordId("\$r:$key")?.let { childID ->
                            markNormalizationSelections(
                                childID, linked.selections, variables, reachable,
                            )
                        }
                    }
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
        // Traverse even when rootId is already in reachable (e.g. via
        // a subscriber's seen records or an earlier operation's
        // marking): membership alone does not mean its linked graph
        // was marked. A local visited set bounds the walk.
        val visited = mutableSetOf<DataID>()
        if (baseSource.has(rootId) && !baseSource.isDeleted(rootId)) {
            reachable.add(rootId)
            queue.add(rootId)
        }
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (!visited.add(id)) continue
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
                    // Weak refs do not mark their target (loop2 L2-5).
                    is RecordValue.WeakLinkedRecordRef -> Unit
                    is RecordValue.WeakLinkedRecordListRef -> Unit
                }
            }
        }
    }

    /**
     * Applies an optimistic layer (parity item 24): the updater runs
     * exactly once, against a candidate overlay layered over the cached
     * current source. If it throws, the candidate is discarded and the
     * layer never enters the stack (so it cannot re-throw on later
     * reads); if it succeeds, the candidate becomes the cached overlay
     * and only subscribers of records whose visible value actually
     * changed are re-read/notified. Disposing removes the layer,
     * rebuilds the remaining layers once, and notifies only subscribers
     * of the removed layer's delta plus later layers' deltas.
     * Updaters must still be pure: a base write invalidates the cache
     * and the next read re-applies each layer once.
     */
    public fun applyOptimisticUpdate(update: OptimisticUpdate): Disposable {
        val enqueued = lock.withLock {
            val previousSource = currentSource()
            val candidate = OverlayRecordSource(previousSource)
            update.apply(RecordSourceProxy(candidate))
            dropOptimisticInvalidationMarks(previousSource, candidate)
            val delta = candidate.deltaEntries()
            val layer = OptimisticLayer(update, delta.keys)
            optimisticUpdates.add(layer)
            optimisticCache = candidate
            // Precise notification set: delta records whose visible value
            // differs from before (a proxy.get() read-copy that wrote
            // nothing back does not notify).
            val changedIDs = delta.entries
                .filter { (id, next) -> previousSource.get(id) != next }
                .map { it.key }
                .toSet()
            changeVersionCounter++
            enqueueNotificationsLocked(changedIDs)
        }
        drainNotifications(enqueued)
        var disposed = false
        return Disposable {
            val disposeEnqueued = lock.withLock {
                if (disposed) {
                    false
                } else {
                    disposed = true
                    // Record delta keys (rebuild once if a base write
                    // invalidated the cache since apply), then notify
                    // only the affected subscribers.
                    refreshOptimisticDeltaKeysLocked()
                    val affectedIDs = optimisticRemovalAffectedIDs(update)
                    removeOptimisticLayer(update)
                    changeVersionCounter++
                    enqueueNotificationsLocked(affectedIDs)
                }
            }
            drainNotifications(disposeEnqueued)
            runPendingGcIfDrained()
        }
    }

    /**
     * Deep copy of the current source (base + optimistic layer). Mutating
     * the returned records never affects the store, and later store writes
     * never mutate the snapshot (parity item 20; previously this returned
     * the live source when no optimistic update was active).
     */
    public fun getRecordSourceSnapshot(): RecordSource = lock.withLock {
        RecordSource(currentSource().entries())
    }

    /**
     * Deep copy of the base source WITHOUT the optimistic layer. Server
     * payloads normalize against this so optimistic values never leak into
     * the base store or into server updaters' reads.
     */
    public fun getBaseRecordSourceSnapshot(): RecordSource = lock.withLock {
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
     * Runs [block] against an [OverlayRecordSource] over the live BASE
     * source under the store lock (parity item 25): payload normalization
     * reads existing records through the overlay and copy-on-writes only
     * touched ones, instead of deep-copying the whole base source into a
     * snapshot first. [block] must be pure/non-blocking (it runs under
     * the lock, like `commitUpdate` updaters) and return the delta to
     * publish; the optimistic layer is not visible through the overlay.
     */
    internal fun <T> withBaseOverlay(block: (OverlayRecordSource) -> T): T =
        lock.withLock { block(OverlayRecordSource(baseSource)) }

    /**
     * Exports a versioned JSON snapshot of the BASE source for hydration /
     * offline persistence (parity item 22). The optimistic layer is not
     * exported. Restore with [importSnapshot] or [restoreSnapshot]; see
     * [RelayStorePersistence] for format/fidelity details.
     */
    public fun exportSnapshot(): String =
        RelayStorePersistence.serialize(getBaseRecordSourceSnapshot(), scalarCodecs)

    /**
     * Hydrates this store from a snapshot produced by [exportSnapshot]
     * (or a legacy unversioned snapshot): base contents are replaced,
     * optimistic updates are discarded, imported records are fresh (not
     * stale), retained operations/subscribers stay registered and
     * subscribers are notified with the hydrated state. Throws on
     * malformed or unsupported-version input without changing the store.
     */
    public fun importSnapshot(snapshotJson: String) {
        val imported = RelayStorePersistence.deserialize(snapshotJson, scalarCodecs)
        val (enqueued, importedCount) = lock.withLock {
            baseSource.replaceAll(imported)
            ensureRootRecordLocked()
            optimisticUpdates.clear()
            invalidateOptimisticCacheLocked()
            changeVersionCounter++
            globalEpoch++
            globalInvalidatedAt = -1L
            recordPublishedEpoch.clear()
            for (id in baseSource.getRecordIDs()) {
                recordPublishedEpoch[id] = globalEpoch
            }
            enqueueAllNotificationsLocked() to baseSource.size()
        }
        drainNotifications(enqueued)
        emitStorePublish(importedCount)
    }

    /**
     * Pretty-prints the current normalized store state for Logcat / debugging.
     */
    public fun dumpDebugString(): String = buildString {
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

    /** Defensive copy of a changed field value being merged into base. */
    private fun RecordValue.copyForPublish(): RecordValue = when (this) {
        is RecordValue.ScalarValue -> RecordValue.ScalarValue(deepCopyScalarValue(value))
        is RecordValue.LinkedRecordRef -> this
        is RecordValue.LinkedRecordListRef -> RecordValue.LinkedRecordListRef(dataIds.toList())
        is RecordValue.WeakLinkedRecordRef -> this
        is RecordValue.WeakLinkedRecordListRef -> RecordValue.WeakLinkedRecordListRef(dataIds.toList())
    }

    private fun RecordValue.isNullValue(): Boolean = when (this) {
        is RecordValue.ScalarValue -> value == null
        is RecordValue.LinkedRecordRef -> dataId == null
        is RecordValue.LinkedRecordListRef -> false
        is RecordValue.WeakLinkedRecordRef -> dataId == null
        is RecordValue.WeakLinkedRecordListRef -> false
    }

    /**
     * Re-reads one subscriber; caller holds [lock]. A throwing read
     * (resolver, missing-field handler) is isolated (loop8): the
     * subscriber keeps its previous snapshot/index and is retried on
     * the next publish, other subscribers still notify, and the merge
     * that triggered notification stands. Returns the callback to
     * fire, or null when nothing observable changed / the read failed.
     * The stored snapshot is always advanced to the fresh read — even
     * when `data` is recycled-identical — so `seenRecords` /
     * `missingClientEdges` never drift from the subscription index
     * (a stale seen set leaked index entries on dispose and lost
     * missing-client-edge transitions).
     */
    private fun rereadSubscriptionLocked(
        sub: Subscription,
        reader: RelayReader,
    ): Snapshot? {
        val next = try {
            val rawNext = reader.read(sub.snapshot.selector)
            @Suppress("UNCHECKED_CAST")
            val recycledData = recycleNodesInto(sub.snapshot.data, rawNext.data) as? Map<String, Any?>
            rawNext.copy(data = recycledData)
        } catch (t: Throwable) {
            logStoreError(t, "subscriber-read")
            return null
        }
        updateSubscriptionIndex(sub, sub.snapshot.seenRecords, next.seenRecords)
        val observableChange = next.data !== sub.snapshot.data ||
            next.isMissingData != sub.snapshot.isMissingData ||
            next.missingClientEdges != sub.snapshot.missingClientEdges ||
            next.isMissingOnlyClientEdges != sub.snapshot.isMissingOnlyClientEdges
        sub.snapshot = next
        return if (observableChange) next else null
    }

    private fun enqueueNotificationsLocked(updatedIDs: Set<DataID>): Boolean {
        if (updatedIDs.isEmpty() || subscribers.isEmpty()) return false
        val pending = linkedMapOf<Subscription, Snapshot>()
        var queue: Set<DataID> = updatedIDs
        // Re-reading a subscriber can materialize/update a client-edge
        // record (loop6 L6-1), which can affect other subscribers
        // (e.g. a fragment on the weak record): loop until a round
        // materializes nothing new, capped so an impure resolver that
        // returns a different model on every read cannot spin forever.
        var rounds = 0
        while (queue.isNotEmpty() && rounds < 10) {
            rounds++
            val affected = mutableSetOf<Subscription>()
            for (id in queue) {
                subscribersByRecord[id]?.let { affected.addAll(it) }
            }
            if (affected.isEmpty()) break
            val materializedChanged = mutableSetOf<DataID>()
            val reader = readerLocked(currentSource(), materializedChanged)
            for (sub in affected) {
                rereadSubscriptionLocked(sub, reader)?.let { snap ->
                    pending[sub] = snap
                }
            }
            queue = materializedChanged
        }
        if (pending.isEmpty()) return false
        val version = changeVersionCounter
        for ((sub, snap) in pending) {
            notificationQueue.addLast(PendingNotification(sub, snap, version))
        }
        return true
    }

    /** Re-reads every subscriber and enqueues notifications; caller holds [lock]. */
    private fun enqueueAllNotificationsLocked(): Boolean {
        if (subscribers.isEmpty()) return false
        val reader = readerLocked(currentSource(), mutableSetOf())
        val pending = linkedMapOf<Subscription, Snapshot>()
        for (sub in subscribers.toList()) {
            rereadSubscriptionLocked(sub, reader)?.let { snap ->
                pending[sub] = snap
            }
        }
        if (pending.isEmpty()) return false
        val version = changeVersionCounter
        for ((sub, snap) in pending) {
            notificationQueue.addLast(PendingNotification(sub, snap, version))
        }
        return true
    }

    public companion object {
        /**
         * Ownership-transfer factory for internal callers (such as
         * [restoreSnapshot] and store instrumentation tests) that pass
         * an exclusively owned [RecordSource] without deep-copying it.
         */
        internal fun adopting(
            initialSource: RecordSource,
            missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler),
            gcReleaseBufferSize: Int = 10,
            queryCacheExpirationTimeMillis: Long? = null,
            clock: () -> Long = { currentTimeMillis() },
            relayResolvers: RelayResolverRegistry = RelayResolverRegistry(),
            scalarCodecs: ScalarCodecRegistry = ScalarCodecRegistry(),
            gcScheduler: GcScheduler? = null,
        ): RelayStore = RelayStore(
            initialSource = RecordSource(),
            missingFieldHandlers = missingFieldHandlers,
            gcReleaseBufferSize = gcReleaseBufferSize,
            queryCacheExpirationTimeMillis = queryCacheExpirationTimeMillis,
            clock = clock,
            relayResolvers = relayResolvers,
            scalarCodecs = scalarCodecs,
            gcScheduler = gcScheduler,
        ).apply {
            adoptBaseSource(initialSource)
        }

        /**
         * Creates a store hydrated from a snapshot produced by
         * [exportSnapshot] (or a legacy unversioned snapshot) — the
         * cold-start / SSR hydration entry point (parity item 22).
         */
        public fun restoreSnapshot(
            snapshotJson: String,
            gcReleaseBufferSize: Int = 10,
            scalarCodecs: ScalarCodecRegistry = ScalarCodecRegistry(),
        ): RelayStore = adopting(
            initialSource = RelayStorePersistence.deserialize(snapshotJson, scalarCodecs),
            gcReleaseBufferSize = gcReleaseBufferSize,
            scalarCodecs = scalarCodecs,
        )
    }
}
