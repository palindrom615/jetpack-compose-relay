# Changelog

## [Unreleased]

### Changed
- Documentation accuracy pass (parity items 28–29): removed overstated claims (100% compatibility, zero-copy, O(1) notifications, blanket thread-safety) from README/specs; performance statements now reference the recorded benchmarks in `benchmarks/results.md`, compatibility statements reference the official relay-compiler 21.0.1 artifacts and cross-language golden traces, and known deviations from React Relay (GraphQL `errors` throw policy, GC defaults, `@live` runtime API, resolver `Any?` object returns, custom scalars as `Any`, sample/Android limits) are documented in the README.
- Corrected stale counts: 38 specifications (00–37), seven default modules plus opt-in `:android-benchmark` (README previously omitted `:relay-network-okhttp` and `:benchmarks` and said 36 specs).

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
  - JVM Compose Feed sample with JVM tests (no Android target or on-device UI tests)
