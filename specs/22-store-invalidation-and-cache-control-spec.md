# Specification 22: Store Invalidation, `gcReleaseBufferSize`, and `QueryResponseCache`

## 1. Store & Record Invalidation

- `store.invalidateStore()`: increments the store's global invalidation epoch. Any `OperationDescriptor` whose records were not published after the invalidation epoch returns `Availability.MISSING` from `store.check(operation)`.
- `proxy.invalidateRecord()`: marks `record.setScalar(INVALIDATED_AT_KEY, nextEpoch)` on the record. Any `OperationDescriptor` reading that record returns `Availability.MISSING` from `store.check(operation)` until the record is freshly published.

## 2. Delayed GC Release Buffer (`gcReleaseBufferSize`)

- `RelayStore(gcReleaseBufferSize: Int = 0)`:
  - When a retained operation is disposed and its ref-count reaches 0, if `gcReleaseBufferSize > 0`, its `root.dataID` is pushed into a FIFO `releaseBuffer`.
  - Records reachable from `releaseBuffer` survive `gc()` until evicted by newer disposed operations exceeding `gcReleaseBufferSize`.

## 3. `QueryResponseCache`

- `QueryResponseCache(size: Int = 100, ttlMs: Long = 60_000L, clock: () -> Long)`
- `get(queryID: String, variables: Map<String, Any?>): GraphQLResponse?` (evicts expired entries)
- `set(queryID: String, variables: Map<String, Any?>, payload: GraphQLResponse)` (evicts LRU when exceeding `size`)
- `clear()`
