# Specification 30: Zero-Copy `OverlayRecordSource` & O(1) Inverted-Index Notifications

## 1. Zero-Copy `OverlayRecordSource`

- Eliminates all O(N) full-store deep copies in `RelayStore.currentSource()`, `RelayStore.commitUpdate()`, `RelayStore.applyOptimisticUpdate()`, and `RelayEnvironment.publishResponse()`.
- `OverlayRecordSource(base: RecordSource)` stores only a sparse `delta: MutableMap<DataID, Record?>`.
- Reads fall through `delta -> base` in O(1).
- Writes use copy-on-write for only the single mutated `DataID` (`getForWrite(dataID)`).
- Commits merge only `deltaEntries()` back into `baseSource`.

## 2. Inverted-Index Subscriber Notification

- `RelayStore` maintains `subscribersByRecord: MutableMap<DataID, MutableSet<Subscription>>`.
- `notifySubscribers(updatedIDs)` looks up only subscriptions registered for `updatedIDs` in O(affected), eliminating O(totalSubscribers × seenRecords) scans.
