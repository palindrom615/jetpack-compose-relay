package io.relaykotlin.runtime.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mirrors Meta Relay `RelayOperationTracker`: tracks in-flight operations
 * affecting specific owner [OperationDescriptor]s.
 */
class OperationTracker {
    private val pendingByOwner = mutableMapOf<OperationDescriptor, MutableStateFlow<Set<OperationDescriptor>>>()
    private val ownersByPending = mutableMapOf<OperationDescriptor, MutableSet<OperationDescriptor>>()

    fun update(
        pendingOperation: OperationDescriptor,
        affectedOwners: Set<OperationDescriptor>,
    ) {
        if (affectedOwners.isEmpty()) return
        val owners = ownersByPending.getOrPut(pendingOperation) { mutableSetOf() }
        for (owner in affectedOwners) {
            owners.add(owner)
            val flow = pendingByOwner.getOrPut(owner) { MutableStateFlow(emptySet()) }
            flow.value = flow.value + pendingOperation
        }
    }

    fun complete(pendingOperation: OperationDescriptor) {
        val owners = ownersByPending.remove(pendingOperation) ?: return
        for (owner in owners) {
            val flow = pendingByOwner[owner] ?: continue
            val next = flow.value - pendingOperation
            flow.value = next
        }
    }

    fun getPendingOperationsAffectingOwner(owner: OperationDescriptor): StateFlow<Set<OperationDescriptor>> {
        return pendingByOwner.getOrPut(owner) { MutableStateFlow(emptySet()) }.asStateFlow()
    }

    fun isPending(owner: OperationDescriptor): Boolean {
        return pendingByOwner[owner]?.value?.isNotEmpty() == true
    }
}
