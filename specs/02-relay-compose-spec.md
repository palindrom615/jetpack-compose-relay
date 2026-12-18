# Specification 02: `relay-compose`

## 1. Environment Provision

- `LocalRelayEnvironment`: `ProvidableCompositionLocal<RelayEnvironment>`
- `@Composable fun RelayEnvironmentProvider(environment: RelayEnvironment, content: @Composable () -> Unit)`
- `@Composable fun useRelayEnvironment(): RelayEnvironment`

## 2. `useLazyLoadQuery`

```kotlin
@Composable
fun <TData> useLazyLoadQuery(
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    fetchKey: Any? = null,
): QueryResult<TData>
```

- **`QueryResult<TData>`** (sealed interface):
  - `Loading(data: TData? = null)` (contains stale/cached data when `STORE_AND_NETWORK`)
  - `Success(data: TData)`
  - `Error(throwable: Throwable, data: TData? = null)`
- **Behavior**:
  - Retains the `OperationDescriptor` for the lifetime of the Composable (`DisposableEffect`).
  - Subscribes to `RelayStore` for reactive updates when normalized records change.
  - Respects all 4 Relay `FetchPolicy` modes:
    - `STORE_OR_NETWORK`: Return cached data if `store.check()` is `AVAILABLE`; otherwise fetch from network.
    - `STORE_AND_NETWORK`: Return cached data immediately if available, AND fetch from network in background.
    - `NETWORK_ONLY`: Always fetch from network; do not return cached data until network responds.
    - `STORE_ONLY`: Read from store only; never hit network.

## 3. `useFragment`

```kotlin
@Composable
fun <TKey : FragmentRef<TData>, TData> useFragment(
    fragment: RelayFragment<TKey, TData>,
    fragmentRef: TKey,
): TData
```

- **Data Masking Guarantee**: `TKey` (`FragmentRef<TData>`) is an opaque token carrying only `dataID`, `__fragments` metadata, and owning `variables`. Parent Composables cannot access `TData` fields without calling `useFragment`.
- **Reactivity**: Subscribes to `RelayStore` via `DisposableEffect(environment, fragment, fragmentRef)`. Re-composes **only** when records read by this fragment change.

## 4. `usePaginationFragment`

```kotlin
@Composable
fun <TKey : FragmentRef<TData>, TData> usePaginationFragment(
    fragment: RelayPaginationFragment<TKey, TData>,
    fragmentRef: TKey,
): PaginationResult<TData>
```

- **`PaginationResult<TData>`**:
  - `data: TData`
  - `hasNext: Boolean`
  - `hasPrevious: Boolean`
  - `isLoadingNext: Boolean`
  - `isLoadingPrevious: Boolean`
  - `loadNext(count: Int)`
  - `loadPrevious(count: Int)`
  - `refetch(variables: Map<String, Any?> = emptyMap(), fetchPolicy: FetchPolicy = FetchPolicy.NETWORK_ONLY)`
- **Behavior**:
  - Uses `@refetchable` query and `@connection` metadata from `RelayPaginationFragment`.
  - Reads `pageInfo` (`hasNextPage`, `endCursor`, `hasPreviousPage`, `startCursor`) from the connection record in `RelayStore`.
  - `loadNext(count)` executes the refetchable query with `count` + `cursor = endCursor`, which `ConnectionHandler` merges into the store, automatically updating `data`.

## 5. `useMutation`

```kotlin
@Composable
fun <TData> useMutation(
    mutation: RelayMutation<TData>,
): Pair<MutationCommit<TData>, Boolean> // (commit, isInFlight)
```

- Supports `variables`, `optimisticResponse`, `optimisticUpdater`, `updater`, `onCompleted`, `onError`.
- Tracks `isInFlight: Boolean` as Compose `State`.

## 6. `useSubscription`

```kotlin
@Composable
fun <TData> useSubscription(
    subscription: RelaySubscription<TData>,
    variables: Map<String, Any?> = emptyMap(),
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    onNext: ((TData) -> Unit)? = null,
    onError: ((Throwable) -> Unit)? = null,
)
```

- Subscribes via `DisposableEffect` and cancels automatically when the Composable leaves composition.
