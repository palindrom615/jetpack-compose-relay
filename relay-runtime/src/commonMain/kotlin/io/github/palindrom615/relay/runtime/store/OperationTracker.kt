package io.github.palindrom615.relay.runtime.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mirrors Meta Relay `RelayOperationTracker`: tracks in-flight operations
 * affecting specific owner [OperationDescriptor]s (parity item 19).
 *
 * Wired into execution: [io.github.palindrom615.relay.runtime.environment.RelayEnvironment]
 * registers every in-flight query/mutation/subscription/live/incremental
 * operation with the owners it can affect — the operations retained at start
 * time (mounted queries/preloaded queries) plus the operation itself — and
 * completes it when execution finishes, fails, or is cancelled. UI can
 * observe [getPendingOperationsAffectingOwner] for its query's descriptor to
 * show e.g. a mutation-in-flight indicator. Affected-owner detection is
 * conservative (all retained owners, not only those whose records the
 * payload touches), so `isPending` may be true for an unrelated mutation;
 * it is never false while a potentially-affecting operation is in flight.
 *
 * Repeated [update] calls for an equal pending operation (e.g. deduplicated
 * query awaiters) are reference-counted: the operation stays pending until
 * [complete] has been called the same number of times.
 *
 * Thread-safe: all operations are serialized on an internal lock.
 */
public class OperationTracker {
    private val lock = StoreLock()
    private val pendingByOwner = mutableMapOf<OperationDescriptor, MutableStateFlow<Set<OperationDescriptor>>>()
    private val ownersByPending = mutableMapOf<OperationDescriptor, MutableSet<OperationDescriptor>>()
    private val pendingCounts = mutableMapOf<OperationDescriptor, Int>()

    public fun update(
        pendingOperation: OperationDescriptor,
        affectedOwners: Set<OperationDescriptor>,
    ) {
        if (affectedOwners.isEmpty()) return
        lock.withLock {
            pendingCounts[pendingOperation] = (pendingCounts[pendingOperation] ?: 0) + 1
            val owners = ownersByPending.getOrPut(pendingOperation) { mutableSetOf() }
            for (owner in affectedOwners) {
                owners.add(owner)
                val flow = pendingByOwner.getOrPut(owner) { MutableStateFlow(emptySet()) }
                flow.value = flow.value + pendingOperation
            }
        }
    }

    public fun complete(pendingOperation: OperationDescriptor) {
        lock.withLock {
            val remaining = (pendingCounts[pendingOperation] ?: 0) - 1
            if (remaining > 0) {
                pendingCounts[pendingOperation] = remaining
                return@withLock
            }
            pendingCounts.remove(pendingOperation)
            val owners = ownersByPending.remove(pendingOperation) ?: return@withLock
            for (owner in owners) {
                val flow = pendingByOwner[owner] ?: continue
                flow.value = flow.value - pendingOperation
                // Bound the owner map (loop8): an owner with nothing
                // pending and no collectors would otherwise be retained
                // forever, one entry per operation ever tracked.
                // Observed flows stay, so existing collectors keep
                // receiving updates through the same StateFlow.
                if (flow.value.isEmpty() && flow.subscriptionCount.value == 0) {
                    pendingByOwner.remove(owner)
                }
            }
        }
    }

    public fun getPendingOperationsAffectingOwner(owner: OperationDescriptor): StateFlow<Set<OperationDescriptor>> =
        lock.withLock {
            pendingByOwner.getOrPut(owner) { MutableStateFlow(emptySet()) }.asStateFlow()
        }

    public fun isPending(owner: OperationDescriptor): Boolean =
        lock.withLock { pendingByOwner[owner]?.value?.isNotEmpty() == true }
}
