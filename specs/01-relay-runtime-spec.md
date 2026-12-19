# Specification 01: `relay-runtime`

## 1. Data Model & Identifiers

- **`DataID`**: `typealias DataID = String`
  - `ROOT_ID = "client:root"` (root Query record)
  - `CLIENT_ID_PREFIX = "client:"` (synthetic IDs for records without a global `id` field, e.g., `client:root:viewer`)
- **`Record`**:
  - `id: DataID`
  - `typename: String` (`__typename`)
  - `fields: MutableMap<String, RecordValue>`
- **`RecordValue`** (sealed hierarchy):
  - `ScalarValue(value: Any?)` (String, Int, Double, Boolean, null, JsonElement)
  - `LinkedRecordRef(dataId: DataID?)` (single linked record reference)
  - `LinkedRecordListRef(dataIds: List<DataID?>)` (list of linked record references)
- **`StorageKey`**:
  - Deterministic key for field + arguments: `name` if no arguments, or `name(arg1:val1,arg2:val2)` with arguments sorted alphabetically by key.

## 2. Relay AST (Runtime Descriptors)

Mirrors Meta `relay-compiler` runtime artifacts:
- **`ConcreteRequest`**:
  - `params: RequestParameters` (`id: String?`, `name: String`, `operationKind: OperationKind` [`QUERY`, `MUTATION`, `SUBSCRIPTION`], `text: String?`)
  - `operation: NormalizationOperation`
  - `fragment: ReaderFragment`
- **`ReaderFragment`**:
  - `name: String`
  - `type: String`
  - `argumentDefinitions: List<ReaderArgumentDefinition>` (`LocalArgument`, `RootArgument`)
  - `selections: List<ReaderSelection>` (`ScalarField`, `LinkedField`, `FragmentSpread`, `InlineFragment`, `ClientExtension`)
- **`NormalizationOperation`**:
  - `name: String`
  - `argumentDefinitions: List<NormalizationArgumentDefinition>`
  - `selections: List<NormalizationSelection>` (`ScalarField`, `LinkedField`, `LinkedHandle`, `ScalarHandle`, `InlineFragment`, `Condition`)

## 3. Normalized Store (`RelayStore`)

### 3.1 Operations
- `publish(source: RecordSource)`: Merges incoming `RecordSource` into the store, tracks `updatedRecordIDs`, and notifies affected subscribers.
- `lookup(selector: SingularReaderSelector): Snapshot`: Reads a `ReaderFragment` starting from `selector.dataID` using `RelayReader`. Returns:
  - `data: Map<String, Any?>?` (masked data containing only fields selected by this fragment, plus `__fragments` pointer map for child `FragmentSpread`s)
  - `isMissingData: Boolean`
  - `seenRecords: Set<DataID>`
  - `selector: SingularReaderSelector`
- `subscribe(snapshot: Snapshot, callback: (Snapshot) -> Unit): Disposable`: Subscribes to store updates. Callback fires **only** when `updatedRecordIDs` intersects `snapshot.seenRecords` and the new snapshot differs.
- `retain(operation: OperationDescriptor): Disposable`: Increments reference count for `operation.root.dataID` and protects reachable records from GC. Disposing decrements ref count and schedules GC.
- `gc()`: Mark-and-sweep from all retained `OperationDescriptor` roots. Deletes unreachable records.
- `check(operation: OperationDescriptor): Availability`: `AVAILABLE` if all required fields exist and are fresh, `STALE` if present but invalidated since publish, `MISSING` otherwise.

### 3.2 Optimistic Updates
- `applyOptimisticUpdate(updater: OptimisticUpdate): Disposable`: Layers an optimistic `RecordSource` on top of the base store. Subscribers immediately see optimistic state. Disposing reverts the layer and notifies subscribers.

## 4. `RelayResponseNormalizer`

- Traverses `NormalizationOperation` alongside raw JSON `Map<String, Any?>` response payload.
- Resolves `DataID`: uses `id` field if present and non-null, otherwise synthesizes `client:<parentId>:<storageKey>` (and `:<index>` for lists).
- Writes `ScalarField` and `LinkedField` into a `RecordSource`.
- Invokes registered `Handler`s (e.g., `ConnectionHandler`) for `LinkedHandle` (`@connection`).

## 5. `ConnectionHandler` (`@connection`)

- Handles `@connection(key: "Feed_posts", filters: [...])`.
- Computes connection storage key as the handle storage key `__<key>_connection` (plus serialized filters if specified), matching relay-runtime's `getConnectionID` shape (e.g. `client:root:__Feed_feed_connection`).
- On initial load (`after == null && before == null`): replaces edge list and `pageInfo`.
- On forward pagination (`after != null`): appends new edges (deduplicating by node/edge ID) and updates `pageInfo.endCursor` & `pageInfo.hasNextPage`.
- On backward pagination (`before != null`): prepends new edges and updates `pageInfo.startCursor` & `pageInfo.hasPreviousPage`.
- Provides imperative store mutation helpers matching Relay:
  - `getConnection(record, key, filters)`
  - `createEdge(store, connection, node, edgeType)`
  - `insertEdgeAfter(connection, newEdge, cursor)`
  - `insertEdgeBefore(connection, newEdge, cursor)`
  - `deleteNode(connection, nodeID)`

## 6. `RelayEnvironment`

- Combines `Network` + `RelayStore` + `HandlerProvider` (+ optional `OperationTracker`, `RelayLogger`, resolver registry, opt-in `QueryResponseCache`).
- `suspend execute(request: ConcreteRequest, variables: Map<String, Any?> = emptyMap()): GraphQLResponse` — single-response query/mutation-style execution (not a `Flow`); retains the operation in flight, deduplicates concurrent identical queries, throws `GraphQLResponseException` on non-empty `errors` after publishing partial data.
- `executeIncremental(request, variables): Flow<GraphQLResponse>` — `@defer`/`@stream` chunks; partial chunk emitted before error termination.
- `suspend executeMutation(request, variables, optimisticResponse, optimisticUpdater, updater): GraphQLResponse`
- `executeSubscription(request, variables, updater): Flow<GraphQLResponse>` — payloads normalize under fresh `client:local:<n>` roots.
- `executeLiveQuery(request, variables): Flow<GraphQLResponse>` — `@live` runtime equivalent; payloads publish under the query root.
- `commitUpdate(updater: (RecordSourceProxy) -> Unit)`, `exportStoreSnapshot()` / `importStoreSnapshot(json)` hydration.
