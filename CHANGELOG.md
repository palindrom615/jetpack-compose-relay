# Changelog

## [0.1.0] - 2026-12-18

### Added
- **`:relay-runtime`**:
  - Normalized `RecordSource`, `RelayStore`, Mark-and-Sweep GC (`retain`/`dispose`, `gcReleaseBufferSize`), Structural Sharing (`recycleNodesInto`), Store/Record Invalidation (`invalidateStore()`, `invalidateRecord()`), `OperationTracker`, `MissingFieldHandler` (`NodeMissingFieldHandler`)
  - `RelayReader` with compile-time Data Masking (`FragmentRef<T>`), `@required(action: NONE|LOG|THROW)`, `@catch(to: RESULT|NULL)`, `@inline` (`readInlineData`), `ClientExtension`, and Relay Resolvers (`@relayResolver`)
  - `RelayResponseNormalizer` + `ConnectionHandler` (`@connection`) + Declarative Mutation Handlers (`@deleteRecord`, `@appendEdge`, `@prependEdge`)
  - `@defer` & `@stream` Incremental Delivery (`executeIncremental`)
  - In-flight query request deduplication, `QueryResponseCache` (LRU + TTL)
  - HTTP GraphQL Network + Persisted Queries (`JdkHttpTransport`), `graphql-ws` WebSocket Subscriptions (`JdkWebSocketConnector`)
  - Offline JSON/File Persistence (`RelayStorePersistence`, `FileRecordSourceStorage`)
  - Testing & DX: `createMockEnvironment()`, `MockPayloadGenerator`, `RelayLogger`, `dumpDebugString()`, `relayEnvironment { ... }` DSL, `@RelayInternalApi`
- **`:relay-compose`**:
  - `RelayEnvironmentProvider`, `useRelayEnvironment`, `useLazyLoadQuery` (4 `FetchPolicy` modes + `QueryResult.fold`), `useFragment` (with Data Masking spread diagnostics), `usePluralFragment`, `usePaginationFragment`, `useRefetchableFragment`, `loadQuery` + `usePreloadedQuery`, `useMutation`, `useSubscription`
- **`:relay-compiler-adapter` & `:relay-gradle-plugin`**:
  - Meta `relay-compiler` (Rust) JS/JSON artifact parser, GraphQL SDL schema parser, type-safe Kotlin codegen (scalars, enums, inputs, nested linked fields, polymorphic `sealed interface`, `@refetchable`/`@connection`), `@CacheableTask` Gradle plugin with automatic Kotlin source-set wiring
- **`:sample-app`**:
  - Compose Multiplatform Feed app with UI tests
