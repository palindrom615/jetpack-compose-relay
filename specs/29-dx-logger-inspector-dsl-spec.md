# Specification 29: DX — `RelayLogger`, `dumpDebugString()`, Kotlin DSL & Result Extensions

## 1. `RelayLogger` & `RelayLogEvent`

- `sealed interface RelayLogEvent`:
  - `QueryFetch(operationName: String, variables: Map<String, Any?>)`
  - `StorePublish(recordCount: Int)`
  - `OptimisticApply(operationName: String)`
  - `OptimisticRevert(operationName: String)`
  - `GcCompleted(remainingRecords: Int)`
- `fun interface RelayLogger { fun log(event: RelayLogEvent) }`
- Emission rules: `QueryFetch` once per deduplicated query network fetch (not cache hits, store-only reads, mutations, or subscriptions); `StorePublish` when a publish/commit batch actually changed records (not no-change batches); `OptimisticApply` when a mutation optimistic layer is applied; `OptimisticRevert` on rollback (network failure, errors without data, cancellation, data-less completion without updater — successful server replacement is not a revert); `GcCompleted` when a mark-and-sweep actually ran (not when deferred). A throwing logger never breaks execution.
- `RelayStore.dumpDebugString(): String`: pretty-prints all normalized records and fields for debugging.

## 2. Kotlin DSL & Result Extensions

- `relayEnvironment { network(...); gcReleaseBufferSize = 10; logger = ... }: RelayEnvironment`
- `QueryResult<T>.fold(onLoading, onError, onSuccess)`
- `RelayResult<T>.getOrNull()` / `RelayResult<T>.getOrElse { ... }`
