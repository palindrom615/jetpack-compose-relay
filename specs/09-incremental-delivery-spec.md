# Specification 09: `@defer` & `@stream` Incremental Delivery

## 1. Incremental Payload Model (`Network.kt`)

- `IncrementalPayload`:
  - `label: String?`
  - `path: List<Any>` (field names and integer list indices)
  - `data: Map<String, Any?>?` (for `@defer` fragment chunks)
  - `items: List<Map<String, Any?>?>?` (for `@stream` list chunks)
- `GraphQLResponse`:
  - `data: Map<String, Any?>?`
  - `errors: List<GraphQLError>?`
  - `incremental: List<IncrementalPayload>?`
  - `hasNext: Boolean`

## 2. Streaming Execution (`RelayEnvironment`)

- `Network.executeStream(params, variables): Flow<GraphQLResponse>` emits initial + incremental chunks.
- `RelayEnvironment.executeIncremental(request, variables): Flow<GraphQLResponse>`:
  - On initial chunk with `data != null`: normalizes and publishes to `RelayStore`.
  - On incremental `@defer` chunk (`data != null` at `path`): resolves target record at `path` in `RelayStore`, merges deferred fields into that record, and publishes so subscribed Composables (`useFragment` / `useLazyLoadQuery`) recompose immediately.
  - On incremental `@stream` chunk (`items != null` at `path`): appends normalized item records to the linked record list at `path` and publishes.
