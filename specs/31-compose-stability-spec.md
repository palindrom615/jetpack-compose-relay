# Specification 31: Jetpack Compose `@Immutable` / `@Stable` Stability

## Contract

- `QueryResult<T>`, `PaginationResult<T>`, `MutationConfig<T>` are annotated `@Immutable` / `@Stable` in `relay-compose`.
- Unchanged child Composables receiving a stable `FragmentRef` skip recomposition when unrelated parent state changes, and recompose only when their own normalized records update in `RelayStore`.
