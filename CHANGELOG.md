# Changelog

## [Unreleased]

## [0.2.0] - 2026-12-20

### Fixed
- **Persistence codec load + fail-fasts (loop5 L5-11)**: `FileRecordSourceStorage(file, scalarCodecs)` so codec-tagged snapshots written by `save()` can be read back by `load()`; `@inline` codegen without a synthesized definition, `GraphQLUpload` content types containing CR/LF/control characters, and unsupported GraphQL variable values (previously silent `toString()` corruption; enums now encode by name) all fail fast with guidance.
- **Compose hook bugs (loop5 L5-1)**: `useSubscription` no longer fires `onCompleted` after `onError`, and delivers partial data to `onNext` under `GraphQLErrorPolicy.DELIVER` (same for runtime `requestSubscriptionDisposable`); `useLazyLoadQuery` resubscribes on `fetchPolicy` change, store updates no longer flip `Loading` to `Success` while a fetch is in flight, and root-record deletion surfaces `QueryResult.Error` instead of stale `Success`.

### Added
- **GraphQL-WS stability (loop5 L5-12)**: peer close codes propagate via new `WebSocketClosedException` from all built-in connectors; fatal codes (`fatalCloseCodes`, default 4401/4403) fail active subscriptions immediately with `GraphQLWsConnectionException.closeCode` instead of reconnecting. Client keep-alive `ping` every `keepAlivePingIntervalMs` (default 30s) with `pongTimeoutMs` (default 10s) drop-and-reconnect. Reconnect backoff gains ±`reconnectJitterRatio` jitter (default 0.2), and the attempt counter resets only after a healthy connection (acked ≥ `minConnectionLifetimeMs`, default 10s, or an operation frame delivered), so ack-then-immediate-drop loops exhaust `maxReconnectAttempts`. All options forwarded by `OkHttpRelayNetwork.create` / `AndroidOkHttpRelayNetwork.create`.
- **Transport cancellation/timeout propagation (loop5 L5-5)**: cancelling the calling coroutine now cancels the OkHttp `Call` (`OkHttpTransport`/`AndroidOkHttpTransport`), the JDK `sendAsync` future (`JdkHttpTransport`, previously blocking `send`), or disconnects the Android `HttpURLConnection`, including unblocking streaming body reads. New opt-in timeouts: OkHttp `connectTimeoutMs`/`readTimeoutMs`/`callTimeoutMs` constructor parameters and JDK `requestTimeoutMs` (Android `HttpURLConnection` timeouts already existed). See docs/network.md "Cancellation and timeouts".
- **Network builder wiring + Android OkHttp factory (loop5 L5-4)**: `relayEnvironment { http(...) }` now accepts the full `HttpGraphQLNetwork.create` option set (`headerProvider`, `persistedQueryMode`/APQ, `getForQueries`, `batchWindowMs`/`maxBatchSize`, `incrementalMultipart` — defaulting to true in the builder) and no longer drops the incremental stream function; `subscriptions(...)` before or after `http(...)` preserves fetch/stream/subscribe. Android gets `AndroidOkHttpRelayNetwork.create(...)` + `AndroidOkHttpTransport` in `relay-runtime`'s `androidMain` with the same options as the JVM `OkHttpRelayNetwork` (`:relay-network-okhttp` remains a JVM artifact; OkHttp is now an `api` dependency of the Android variant).
- **Mock DX (loop5 L5-10)**: `PendingOperation.operation` / `PendingSubscription.operation` expose the normalization AST (`resolveMostRecentOperation { MockPayloadGenerator.generate(it.operation) }`), cancelled pending operations no longer leak, and mock state is thread-safe.
- **GraphQL errors surface (loop5 L5-8)**: `QueryResult.Success(data, errors)` (default empty, source-compatible), mutation `onCompletedWithErrors(data, errors)` on `MutationConfig` and `commitMutationDisposable` (legacy `onCompleted(data)` unchanged), and `PreloadedQuery.awaitFetch()` returning delivered errors. These carry partial-data errors under the opt-in `GraphQLErrorPolicy.DELIVER`; the default remains `THROW`. See README "Known deviations" for the DELIVER migration path.
- **Streaming JSON Normalizer**: `StreamingJsonNormalizer` + `FastJsonReader` (`relay-runtime`) bypassing kotlinx.serialization intermediate JSON trees (-36.5% allocation on 1,000-record payloads in the pre-L4-1 recording; see `benchmarks/results.md` measurement-point note).
- **Typed Relay Resolver Object Returns**: `KotlinCodeGenerator` now generates per-artifact `<Artifact>_<Type>_ResolverData` classes (with `fromMap`; namespaced so same-package artifacts returning the same type do not redeclare it) and typed `register<Field>Resolver` helpers for object-returning Relay Resolvers instead of `Any?`. Nested object/list fields (including `[[Type]]` and recursive types) are typed and parsed recursively; interface returns expose `__typename` + common fields, union returns retain the raw map, and fields requiring arguments are excluded.
- **Directive-style Live/Polling & Entrypoint Resource API**: `QueryDirective.Live` / `QueryDirective.ClientPolling`, `RelayQuery.withLive()` / `RelayQuery.withClientPolling(intervalMs)`, `startDirectedQuery`, `LazyEntryPointResource<T>`, and deviation design guide (`docs/live-polling-and-entrypoints.md`).
- **Runtime parity options**: `GraphQLErrorPolicy.DELIVER` opt-in, `gcReleaseBufferSize = 10` default, `queryCacheExpirationTimeMillis`, `ScalarCodecRegistry`, weak linked records (`setWeakLinkedRecord` / `getWeakLinkedRecord`).
- **Android & CI**: `:sample-app` Android target (`io.relaykotlin.sample`), `.github/workflows/android-emulator.yml` emulator verification job, CI JUnit failure annotations, test report artifact uploads, `publishToMavenLocal` dry-run, and `binary-compatibility-validator` (`apiCheck`) across all 5 published modules.
- **Explicit API**: `explicitApi()` strict mode enabled on all 5 published modules; the final stage (loop4 L4-6) covered `:relay-runtime` (539 strict-mode errors fixed: explicit `public` visibility, `: String` on 7 handler-name constants) and `:relay-compiler-adapter` (41 errors), with no public API surface change (`.api` dumps unchanged).

### Changed
- **Directed polling / lazy entrypoint resource** (loop4 L4-4): `startDirectedQuery`'s polling branch (and `startPollingQuery`, which gained a `fetchPolicy` parameter before `onError`) now performs an initial fetch honoring `fetchPolicy`, like the live branch; `usePollingQuery` passes `STORE_ONLY` since `useLazyLoadQuery` owns its initial fetch. `LazyEntryPointResource.load()` coalesces concurrent callers onto one detached shared load (one caller's cancellation does not cancel it for others; failures are retryable, not cached), and `RelayEntryPoint` accepts an optional `rootResource` that `preloadEntryPoint` starts loading in parallel with its queries. `DirectedRelayQuery` is now a `data class` with directive-replacing `withLive()`/`withClientPolling(intervalMs)` composition.
- **Streaming JSON normalization is the production default** (loop4 L4-2): raw response text from HTTP/multipart/batch/graphql-ws is carried undecoded and streamed into records by `RelayEnvironment`; envelope/`data` materialize lazily. `useStreamingJsonNormalization = false` restores tree decoding; Map/JsonElement payloads from custom networks are unchanged. Streaming rejects duplicate top-level `"data"` keys and nesting deeper than 512.
- Re-measured JVM vs Node (`relay-runtime@21.0.1`) benchmarks on dedicated Apple Silicon hardware (`benchmarks/results.md`), discarding prior shared-VM measurements.
- Audited `README.md` parity claims, known deviations, and versioning/release policy against current implementation.
- Documentation accuracy pass (parity items 28–29): removed overstated claims (100% compatibility, zero-copy, O(1) notifications, blanket thread-safety) from README/specs.
- Corrected stale counts: 38 specifications (00–37), seven default modules plus opt-in `:android-benchmark`.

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
