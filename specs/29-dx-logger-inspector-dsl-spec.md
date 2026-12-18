# Specification 29: DX — `RelayLogger`, `dumpDebugString()`, Kotlin DSL & Result Extensions

## 1. `RelayLogger` & `RelayLogEvent`

- `sealed interface RelayLogEvent`:
  - `QueryFetch(operationName: String, variables: Map<String, Any?>)`
  - `StorePublish(updatedRecordCount: Int)`
  - `OptimisticApply(operationName: String)`
  - `OptimisticRevert(operationName: String)`
  - `GcCompleted(remainingRecords: Int)`
- `fun interface RelayLogger { fun log(event: RelayLogEvent) }`
- `RelayStore.dumpDebugString(): String`: pretty-prints all normalized records and fields for debugging.

## 2. Kotlin DSL & Result Extensions

- `relayEnvironment { network(...); gcReleaseBufferSize = 10; logger = ... }: RelayEnvironment`
- `QueryResult<T>.fold(onLoading, onError, onSuccess)`
- `RelayResult<T>.getOrNull()` / `RelayResult<T>.getOrElse { ... }`
