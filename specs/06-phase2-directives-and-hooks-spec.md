# Specification 06: Phase 2 — Relay Directives & Hooks Expansion

## 1. Declarative Mutation Directives (`relay-runtime`)

- **`@deleteRecord`**:
  - Represented as `NormalizationSelection.ScalarHandle(name = "id", handle = "deleteRecord")` or `LinkedHandle(handle = "deleteRecord")`.
  - `DeleteRecordHandler` deletes the record with `dataID` from `RecordSourceProxy`.
- **`@appendEdge` / `@prependEdge`**:
  - `AppendEdgeHandler` / `PrependEdgeHandler` automatically appends or prepends the newly created edge record to all target connection IDs specified in `connections` variable.

## 2. `@required(action: NONE | LOG | THROW)` (`relay-runtime`)

- `RequiredAction { NONE, LOG, THROW }`
- `ReaderSelection.RequiredField(field: ReaderSelection, action: RequiredAction, path: String)`
- Behavior in `RelayReader`:
  - If the underlying field resolves to `null`:
    - `THROW`: throws `RequiredFieldMissingException(path)`
    - `LOG`: invokes optional logger callback and bubbles `null` up to the enclosing object/fragment
    - `NONE`: bubbles `null` up to the enclosing object/fragment

## 3. Compose Hooks Expansion (`relay-compose`)

- **`useRefetchableFragment`**:
  ```kotlin
  @Composable
  fun <TKey : FragmentRef<TData>, TData> useRefetchableFragment(
      fragment: RelayRefetchableFragment<TKey, TData>,
      fragmentRef: TKey,
  ): Pair<TData, (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit>
  ```
- **`loadQuery` + `usePreloadedQuery`** (Render-as-You-Fetch):
  - `loadQuery(environment, query, variables, fetchPolicy): PreloadedQuery<TData>` starts fetching immediately outside composition.
  - `usePreloadedQuery(query, preloadedQuery): QueryResult<TData>` subscribes to the in-flight/completed preloaded query and store updates.
