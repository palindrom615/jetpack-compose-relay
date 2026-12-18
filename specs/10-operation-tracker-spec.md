# Specification 10: `OperationTracker` & Store Concurrency Edge Cases

## 1. `OperationTracker` (`relay-runtime`)

Mirrors Meta Relay's `RelayOperationTracker`:
- Tracks which in-flight mutations/queries (`pendingOperation: OperationDescriptor`) affect which active owner queries (`affectedOwners: Set<OperationDescriptor>`).
- `update(pendingOperation: OperationDescriptor, affectedOwners: Set<OperationDescriptor>)`: registers pending operation for each affected owner.
- `complete(pendingOperation: OperationDescriptor)`: marks operation complete and removes it from all affected owners.
- `getPendingOperationsAffectingOwner(owner: OperationDescriptor): StateFlow<Set<OperationDescriptor>>`: reactive stream of currently pending operations affecting `owner`.
- `isPending(owner: OperationDescriptor): Boolean`: synchronous check.

## 2. Store Edge Cases Verified

- Concurrent optimistic mutations on the same record where Mutation A fails (rolls back) while Mutation B succeeds (commits).
- Multiple subscribers on the same record where one disposes while others continue receiving updates.
- Deleting a linked record notifies root subscribers.
