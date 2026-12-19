# Specification 30: Sparse-Delta `OverlayRecordSource` & Inverted-Index Notifications

> Naming note: earlier revisions called this "zero-copy / O(1)". That overstates it: changed records and delta maps are allocated, commits merge deltas, and index lookup is hash-based with no guaranteed O(1) bound. Measured performance is in `benchmarks/results.md`.

## 1. Sparse-Delta `OverlayRecordSource`

- Eliminates all O(N) full-store deep copies in `RelayStore.currentSource()`, `RelayStore.commitUpdate()`, `RelayStore.applyOptimisticUpdate()`, and `RelayEnvironment.publishResponse()`.
- `OverlayRecordSource(base: RecordSource)` stores only a sparse `delta: MutableMap<DataID, Record?>`.
- Reads fall through `delta -> base` via hash-map lookup.
- Writes use copy-on-write for only the single mutated `DataID` (`getForWrite(dataID)`).
- Commits merge only `deltaEntries()` back into `baseSource`.

## 2. Inverted-Index Subscriber Notification

- `RelayStore` maintains `subscribersByRecord: MutableMap<DataID, MutableSet<Subscription>>`.
- `notifySubscribers(updatedIDs)` looks up only subscriptions registered for `updatedIDs`, so work scales with affected subscriptions instead of scanning all subscribers × seenRecords.
