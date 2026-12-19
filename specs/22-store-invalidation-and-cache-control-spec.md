# Specification 22: Store Invalidation, `gcReleaseBufferSize`, and `QueryResponseCache`

## 1. Store & Record Invalidation

- `store.invalidateStore()`: increments the store's global invalidation epoch. Operations whose seen records were not republished after the epoch return `Availability.STALE` (not `MISSING`) from `store.check(operation)` when data is present; no data is deleted and subscribers are not notified — the next fetch-policy evaluation observes staleness, matching relay-runtime.
- `proxy.invalidateRecord()` / `store.invalidateRecord(dataID)`: marks the record with `INVALIDATED_AT_KEY` (`"__invalidated_at"`). Operations reading that record return `Availability.STALE` from `store.check(operation)` until the record is republished, which clears the mark.

## 2. Delayed GC Release Buffer (`gcReleaseBufferSize`)

- `RelayStore(gcReleaseBufferSize: Int = 0)`:
  - When a retained operation is disposed and its ref-count reaches 0, if `gcReleaseBufferSize > 0`, its `root.dataID` is pushed into a FIFO `releaseBuffer`.
  - Records reachable from `releaseBuffer` survive `gc()` until evicted by newer disposed operations exceeding `gcReleaseBufferSize`.

## 3. `QueryResponseCache`

- `QueryResponseCache(size: Int = 100, ttlMs: Long = 60_000L, clock: () -> Long = { currentTimeMillis() })` — opt-in via `RelayEnvironment(queryResponseCache = ...)` / builder `queryResponseCache(size, ttlMs)`; not enabled by default.
- `get(queryID: String, variables: Map<String, Any?>): GraphQLResponse?` (evicts expired entries)
- `set(queryID: String, variables: Map<String, Any?>, payload: GraphQLResponse)` (evicts LRU when exceeding `size`)
- `clear()`
