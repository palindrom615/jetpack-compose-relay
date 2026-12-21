# jetpack-compose-relay

A GraphQL client library for **Kotlin Multiplatform (JVM / Android / iOS) + Jetpack Compose / Compose Multiplatform** that aims for behavioral parity with **React Relay v21.0.1** where the Kotlin/Compose platform allows it. It is not a drop-in replacement and not 100% compatible: parity is evidenced by cross-language golden traces replayed against the official `relay-runtime` 21.0.1, artifacts produced by the Relay compiler fork (v21.0.1 + Kotlin language target, `@palindrom615/relay-compiler`), and recorded benchmarks — see [Known deviations](#known-deviations-from-react-relay) and `docs/parity-fix-loop.md` for the audited item-by-item status and remaining gaps.

## Architecture

```mermaid
flowchart LR
    RC["Relay compiler fork (Rust, language: kotlin)"] -->|".graphql.kt (typed Data/Variables + nodeJson)"| Plugin["relay-gradle-plugin (generateRelayKotlin)"]
    SDL["schema.graphql + relay.config.json"] --> RC
    Plugin --> App["Jetpack Compose / KMP App"]
    App --> Compose["relay-compose (Hooks)"]
    Compose --> Runtime["relay-runtime (Store, GC, Reader, Normalizer)"]
    Runtime --> HTTP["HttpGraphQLNetwork / JdkHttpTransport"]
    Runtime --> WS["GraphQLWsSubscriptionClient / JdkWebSocketConnector"]
    Runtime --> Cache["RelayStorePersistence / FileRecordSourceStorage"]
```

## Modules

| Module | Description |
| --- | --- |
| `:relay-runtime` | Normalized Store, Mark-and-Sweep GC, Data Masking (`RelayReader`), `RelayResponseNormalizer`, `ConnectionHandler`, `@required`, `@catch`, `@inline`, `ClientExtension`, `@defer`/`@stream`, `OperationTracker`, `MissingFieldHandler`, HTTP & `graphql-ws` transports, Offline Persistence |
| `:relay-compose` | `RelayEnvironmentProvider`, `useLazyLoadQuery`, `useFragment`, `usePluralFragment`, `usePaginationFragment`, `useRefetchableFragment`, `loadQuery`/`usePreloadedQuery`, `useMutation`, `useSubscription` |
| `:relay-gradle-plugin` | Gradle plugin (`id("io.relaykotlin")`): single `@CacheableTask` (`generateRelayKotlin`) invoking the Kotlin Relay compiler fork (or syncing pre-generated `.graphql.kt`), merged/validated relay.config handling, automatic Kotlin source-set wiring |
| `:relay-network-okhttp` | OkHttp-backed `HttpTransport` for JVM/Android |
| `:sample-app` | Executable Compose sample (JVM + Android targets) demonstrating `useLazyLoadQuery`, `useFragment`, and optimistic `useMutation` |
| `:benchmarks` | JVM benchmark suite compared against Node `relay-runtime` (not published; see `benchmarks/results.md`) |

Six modules are included by default (`settings.gradle.kts`); a seventh, `:android-benchmark`, is opt-in via `RELAY_ANDROID_BENCHMARK=1` and needs an Android SDK/device.

**iOS**: `:relay-runtime` and `:relay-compose` declare `iosArm64` and `iosSimulatorArm64` targets — the store/reader/normalizer, mock environment, and Compose hooks compile and run on iOS (Foundation `NSRecursiveLock`/`NSDate`/`NSThread` actuals). Built-in iOS transport and file persistence (phase 2, loop7): `IosRelayNetwork.create(url, wsUrl)` mirrors `OkHttpRelayNetwork.create`, backed by `IosHttpTransport` (`NSURLSession`, including `multipart/mixed` streaming) and `IosWebSocketConnector` (`NSURLSessionWebSocketTask`, iOS 13+), and `FileRecordSourceStorage(path)` / `.defaultPath()` persists the store snapshot atomically in the app Documents directory. Custom `HttpTransport` / `WebSocketConnector` implementations can still be supplied to `HttpGraphQLNetwork.create` / `GraphQLWsSubscriptionClient`. `relay-runtime` itself carries no OkHttp dependency (loop7): OkHttp transport/connector/factory live only in `:relay-network-okhttp` (JVM + Android variants, `OkHttpRelayNetwork.create`), while the zero-dependency `AndroidHttpTransport` remains in `relay-runtime`. `:relay-gradle-plugin` is a JVM build-time/host module with no iOS target. iOS targets build only on macOS; CI has a dedicated macOS job (compile + simulator tests), and releases publish from macOS so the iOS klib variants are real.

## Quick Start

### 1. Apply the Gradle Plugin

The plugin is published to Maven Central, so `settings.gradle.kts`
needs `mavenCentral()` in `pluginManagement` repositories (see
[Getting Started](docs/getting-started.md)). Requires Gradle 9.x on
JDK 17+.

```kotlin
plugins {
    id("io.relaykotlin") version "0.2.0"
}

relay {
    packageName.set("com.example.graphql.generated")
    // schemaFile / artifactDirectory / clientSchemaFiles default to
    // `schema` / `artifactDirectory` / `schemaExtensions` auto-read from
    // your relay.config.json/.js (or package.json `relay` key) — declare
    // paths once. Set them here to override the config, or
    // readRelayConfig.set(false) to disable auto-read.
    // Primary path (default): invoke the Kotlin Relay compiler fork,
    // version-pinned as `npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.1`,
    // which emits .graphql.kt directly. Requires Node.js and a
    // relay.config.json (see below). compilerBinary / the
    // RELAY_COMPILER_BINARY env var point at a locally built fork
    // binary instead; compilerCommand overrides the invocation.
    // Set runRelayCompiler.set(false) only for pre-generated
    // .graphql.kt artifacts committed in artifactDirectory.
    // Custom scalars / @Immutable are relay.config options now:
    // "customScalarTypes": {"DateTime": "kotlin.String"},
    // "kotlinComposeImmutable": true.
}
```

GraphQL documents, validation, transforms (`@connection`, `@refetchable`,
`@arguments`, `@required`, `@catch`, declarative mutation directives, …),
and Kotlin code generation are handled by the **Relay compiler fork**
(Relay v21.0.1 + a `kotlin` language target), not reimplemented in
Kotlin: write documents as `graphql` literals (JS/TS or Kotlin
`graphql("""...""")`), add a `relay.config.json` (`src`, `schema`,
`artifactDirectory`; the plugin auto-reads it and merges
`language: "kotlin"` / `kotlinPackage` / `artifactDirectory`
overrides, see above), and `generateRelayKotlin` runs the compiler,
which emits `.graphql.kt` artifacts — top-level `<Name>_Data` /
`<Name>_Variables` types plus artifact objects whose embedded
`nodeJson` the runtime parses lazily (`RelayArtifactJson`). The
official `relay-compiler` cannot emit Kotlin; the fork is distributed
as the single npm package `@palindrom615/relay-compiler` (per-platform
binaries + `cli.js` shim), or build it from the fork and point
`compilerBinary` / `RELAY_COMPILER_BINARY` at it. See
[docs/relay-compiler.md](docs/relay-compiler.md) for the pipeline,
config handling, and binary distribution. A pinned, runnable example
lives in [`tools/relay-compiler-fixtures`](./tools/relay-compiler-fixtures).

### 2. Configure `RelayEnvironment`

```kotlin
val storage = FileRecordSourceStorage(File(cacheDir, "relay_store.json"))
val network = Network.create(
    fetchFn = HttpGraphQLNetwork.create(
        url = "https://api.example.com/graphql",
        transport = JdkHttpTransport(),
    )::execute,
    subscribeFn = GraphQLWsSubscriptionClient(
        url = "wss://api.example.com/graphql",
        connector = JdkWebSocketConnector(),
    ).asSubscribeFunction(),
)
val environment = RelayEnvironment(
    network = network,
    store = RelayStore(storage.load()),
)
```

### 3. Use Relay Hooks in Jetpack Compose

```kotlin
@Composable
fun FeedScreen(environment: RelayEnvironment) {
    RelayEnvironmentProvider(environment) {
        when (val result = useLazyLoadQuery(FeedQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK)) {
            is QueryResult.Loading -> Text("Loading...")
            is QueryResult.Error -> Text("Error: ${result.throwable.message}")
            is QueryResult.Success -> PostCard(postRef = result.data.post)
        }
    }
}

@Composable
fun PostCard(postRef: PostCard_post_Key) {
    // Data Masking: PostCard unmasks only the fields declared in PostCard_post
    val post = useFragment(PostCard_post, postRef)
    val (commitLike, isInFlight) = useMutation(LikePostMutation)

    Column {
        Text(post.title)
        Button(
            enabled = !isInFlight,
            onClick = {
                commitLike(
                    MutationConfig(
                        variables = LikePostMutation_Variables(id = post.id),
                        optimisticResponse = mapOf("likePost" to mapOf("id" to post.id, "likes" to post.likes + 1)),
                    ),
                )
            },
        ) {
            Text("Like (${post.likes})")
        }
    }
}
```

## Feature coverage (vs React Relay v21.0.1)

Coverage below is feature presence, not a claim of identical semantics in every case; deliberate differences are listed under [Known deviations](#known-deviations-from-react-relay).

- **Store & Caching**: Normalized `RecordSource`, Structural Sharing (`recycleNodesInto`), Mark-and-Sweep GC (`retain`/`dispose`, `gcReleaseBufferSize`), Store/Record Invalidation (`invalidateStore()`, `invalidateRecord()`), In-Flight Query Deduplication, `QueryResponseCache` (LRU + TTL), `MissingFieldHandler` (`NodeMissingFieldHandler`), `OperationTracker`, Offline JSON/File Persistence
- **Data Masking & Directives**: `FragmentRef<T>`, Polymorphic `sealed interface` codegen (`InlineFragment`), Relay Resolvers (`@relayResolver`, including client edges to server/weak/strong client types with `@waterfall` fetching), `@argumentDefinitions`, `@connection` (`ConnectionHandler`), `@refetchable`, `@required(action: NONE|LOG|THROW)` (LOG via `RelayLogEvent.MissingRequiredField`), `@catch(to: RESULT|NULL)`, `@throwOnFieldError` + `@semanticNonNull` semantic nullability, `@inline` (`readInlineData`), `@relay(plural: true)`, `@deleteRecord`, `@appendEdge`, `@prependEdge`, `ClientExtension`, `@defer`, `@stream`
- **Compose Hooks**: `useLazyLoadQuery` (all 4 `FetchPolicy` modes), `useFragment`, `usePluralFragment`, `usePaginationFragment`, `useRefetchableFragment`, `loadQuery` + `usePreloadedQuery`, `useMutation` (optimisticResponse, optimisticUpdater, updater, explicit `MutationUnmountPolicy`), `useSubscription`; typed generated `Variables` (`RelayVariables<Operation>`) accepted by hooks and imperative APIs alongside the `Map` forms
- **Network**: HTTP GraphQL + Persisted Queries (`JdkHttpTransport`), `graphql-ws` WebSocket Subscriptions (`JdkWebSocketConnector`)
- **Persisted queries**: relay-compiler `persistConfig` consumed as-is — local manifest (`{ file, algorithm, include_query_text }`, id -> text JSON object; plugin auto-reads/rebases/creates it, artifacts carry `params.id` + `text = null`) and remote (`{ url, params, headers, includeQueryText }`); `PersistedQueryMode` (`DOC_ID_ONLY` default, `ID_AND_QUERY`, APQ with client-computed SHA-256) plus optional client-side `PersistedQueryManifest` resolution. See [`docs/network.md`](./docs/network.md#persisted-queries).

## Testing, `@Preview` & Debugging DX

```kotlin
// 1-line @Preview / UI test with RelayMockEnvironment + MockPayloadGenerator
val mockEnv = createMockEnvironment()
mockEnv.mock.queueOperationResolver { _, _ ->
    MockPayloadGenerator.generate(
        SampleFeedQuery.request.operation,
        mockResolvers = mapOf("Post" to { field -> if (field == "title") "Preview Post" else null }),
    )
}

// Kotlin DSL builder + RelayLogger + Store Inspector
val env = relayEnvironment {
    http("https://api.example.com/graphql", transport = JdkHttpTransport())
    gcReleaseBufferSize = 10
    logger = { event -> println("[Relay] $event") }
}
println(env.store.dumpDebugString())
```

## Documentation

- [Kotlin relay-compiler fork](docs/relay-compiler.md) — fork pipeline, merged/validated config, binary distribution, fixtures
- [Cross-language golden traces](tools/golden-traces/README.md) — official relay-runtime 21.0.1 traces replayed against the Kotlin runtime
- [Getting Started](docs/getting-started.md) — Maven Central (`io.github.palindrom615.relay:relay-compose:0.2.0`), Gradle Plugin & `RelayEnvironment` setup
- [Compose Hooks Guide](docs/compose-hooks-guide.md) — `useLazyLoadQuery`, `useFragment`, `usePaginationFragment`, `useMutation`, `useSubscription`
- [Testing, `@Preview` & Debugging](docs/testing-and-previews.md) — `RelayMockEnvironment`, `MockPayloadGenerator`, `dumpDebugString()`

## Performance characteristics

Measured numbers (dedicated Mac OS X aarch64 hardware, OpenJDK 27 vs Node v24.22.1 `relay-runtime@21.0.1`, identical payloads) are recorded in [`benchmarks/results.md`](./benchmarks/results.md) and [`docs/benchmarks.md`](./docs/benchmarks.md); no performance claim is made beyond that data. Design points:

- **Streaming JSON normalization (production default)**: raw response text from the built-in HTTP/multipart/batch/graphql-ws paths is carried undecoded (`GraphQLResponse.rawJson`) and streamed by `StreamingJsonNormalizer` directly into `RecordSource`, bypassing kotlinx.serialization's intermediate `JsonObject`/`JsonArray` tree (1,000-record decode+normalize allocation 3.19 MiB vs 5.02 MiB for the tree path in the pre-L4-1 recording in `benchmarks/results.md`; see its measurement-point note — post-L4-1 dedicated re-measurement pending). Envelope fields (`errors`/`incremental`/`hasNext`/`extensions`) and the `data` Map materialize lazily; `RelayEnvironment(useStreamingJsonNormalization = false)` falls back to tree decoding, and already-decoded Map/JsonElement payloads from custom networks keep their existing paths.
- **Sparse-delta `OverlayRecordSource`**: optimistic updates, `commitUpdate`, and incoming normalizations write only changed records into a delta overlay instead of copying the whole store. This avoids full-store copies; it is not literally zero-copy (changed records and delta maps are allocated, and commits merge deltas back).
- **Inverted-index notifications**: `RelayStore` indexes subscriptions by `seenRecords`, so notification work scales with the subscriptions affected by changed records rather than all subscribers. Lookup is hash-indexed, not a guaranteed O(1) bound.
- **Structural sharing (`recycleNodesInto`) + Compose stability**: unchanged subtrees preserve reference identity (`===`), and the Compose result types (`QueryResult`, `PaginationResult`, `MutationResult`, `QueryLoader`, `RefetchableResult`) are `@Immutable`/`@Stable`, enabling Compose to skip recomposing untouched child Composables. Generated operation/fragment `Data` classes are annotated `@Immutable` only on opt-in (`"kotlinComposeImmutable": true` in relay.config; default off so generated sources carry no Compose dependency), so without it a child taking generated data directly is skippable only via structural-sharing identity, not by type stability.
- **Background normalization**: response normalization runs on `Dispatchers.Default`. `RelayStore` mutations/lookups are guarded by a reentrant `StoreLock`; this makes store operations safe to call concurrently, but user callbacks (updaters, handlers, logger) still run under the documented threading rules and must not block.

## Known deviations from React Relay

Deliberate or platform-driven differences from React Relay v21.0.1 (see `docs/parity-fix-loop.md` for the full audit trail):

- **GraphQL `errors` default policy**: defaults to `GraphQLErrorPolicy.DELIVER` (since 0.2.0, matching React Relay): errors accompanying partial data are delivered instead of thrown — `QueryResult.Success(data, errors)` in Compose, mutation `onCompletedWithErrors(data, errors)` (`MutationConfig` / `commitMutationDisposable`; the legacy `onCompleted(data)` keeps firing), subscription `onNext` with the partial data, and `PreloadedQuery.awaitFetch()` returning the delivered errors. Errors with no data still throw (`GraphQLResponseException`), so `onError`/`QueryResult.Error` see transport failures and data-less errors. `GraphQLErrorPolicy.THROW` remains as the opt-in pre-0.2.0 behavior (`graphQLErrorPolicy = GraphQLErrorPolicy.THROW` on `RelayEnvironment` or the `relayEnvironment { }` builder).
- **`@live` / `@client_polling` and `JSResource`**: document directives are supported when declared in the schema fed to relay-compiler (append [`docs/relay-live-directives.graphql`](./docs/relay-live-directives.graphql) to your local schema copy; the server itself does not need to declare them — the transports strip them from the sent text). `@client_polling(interval:)` lowers to `params.metadata.live.polling_interval`; `@live` alone emits no compiler metadata and is recovered from the operation text, so it must be declared in the main schema, not a client schema extension, and does not auto-start for persisted queries without text. `useLazyLoadQuery`/`loadQuery` auto-start polling/live from the metadata (opt out with `enableDirectiveLivePolling = false`); `fetchQuery` does not. The directive-style Kotlin APIs (`RelayQuery.withLive()`, `RelayQuery.withClientPolling(intervalMs)`, `startDirectedQuery`, `useLiveQuery`/`usePollingQuery`) remain for documents without the directives, and `LazyEntryPointResource<T>` stands in for JS bundler code-splitting. See [`docs/live-polling-and-entrypoints.md`](./docs/live-polling-and-entrypoints.md).
- **Streaming JSON strictness**: the default streaming path rejects malformed JSON with `IllegalArgumentException` (with input position), duplicate top-level `"data"` keys, and nesting deeper than 512, where tree decoding is last-wins / `SerializationException`. `useStreamingJsonNormalization = false` restores tree behavior for raw-text responses.
- **Custom scalars**: `ScalarCodecRegistry` supports typed runtime decode and persistence round-tripping; the fork maps custom scalars to `Any` unless configured via relay.config `customScalarTypes` (e.g. `"DateTime": "kotlin.String"`), which types generated fields/variables/inputs; mapped values decode through a registered `ScalarCodec` (undecodable raw values fail `parseData` with guidance) and variables encode via `toString()`. See docs/relay-compiler.md.
- **Generated `ResolverData` / register helpers**: the fork does not yet emit the typed `ResolverData` model classes or `register<Field>Resolver` helpers the removed Kotlin codegen produced; Relay Resolver fields register through the runtime registry directly, and `RelayPossibleTypes.register()` is generated in `RelaySchemaTypes.kt`. See docs/relay-compiler.md.
- **Semantic nullability / `@required`**: `@semanticNonNull` SDL levels are honored only under a query/fragment `@throwOnFieldError`, like relay-compiler typegen; a semantic null with no field error throws in generated `parseData` instead of passing through as a null in a non-null-typed property (Kotlin cannot hold it). `@required(action: LOG)` logs `RelayLogEvent.MissingRequiredField` through the environment logger and nulls the parent; with no logger it nulls silently (no relay-runtime dev-mode configuration error). A field definition annotated `@throwOnFieldError` in SDL — ignored by upstream relay-compiler, which defines the directive only on queries/fragments — is enriched into Kotlin `nodeJson` by the fork so the field throws on a stored error. See docs/relay-compiler.md.
- **Android benchmarks**: `:sample-app` includes an Android target (`io.relaykotlin.sample`) verified for install/launch on an API 35 emulator, and `:android-benchmark` is wired in `.github/workflows/android-emulator.yml`; physical-device micro/macrobenchmark numbers are not yet recorded.
- **Client edges**: object-returning Relay Resolvers (`ClientEdgeToServerObject` / `ClientEdgeToClientObject`, weak `@weak` and strong client types) traverse sub-selections and fragment spreads; missing server-edge targets surface as `Snapshot.missingClientEdges` and are fetched by `fetchQuery`/`loadQuery`/`useLazyLoadQuery`/fragment hooks or `RelayEnvironment.fetchMissingClientEdges` (`execute` does not fetch them, matching relay-runtime). In `useLazyLoadQuery`, a query missing only a client edge fetches just the edge query (no whole-query refetch under `STORE_OR_NETWORK`; `STORE_ONLY` fetches the edge but never the query itself, rendering `Loading` until it lands). Fragment hooks render partial data while an edge query is in flight instead of suspending, and a failed edge fetch retries a bounded number of times before throwing, clearing on the next trigger (ref/environment/missing-edge change or remount) instead of throwing permanently, a fragment-only subscription on a weak record updates when its parent selection re-reads (no live-resolver memo record), and generated model-instance artifacts carry the model type as a custom scalar decoded via `ScalarCodec` (typed `ResolverData` classes are not yet emitted by the fork — see above). See [`docs/client-extensions-and-resolvers.md`](./docs/client-extensions-and-resolvers.md).
- **`explicitApi()`**: all 4 published modules (`relay-runtime`, `relay-compose`, `relay-gradle-plugin`, `relay-network-okhttp`) enforce `explicitApi()` strict mode, and are additionally guarded by `kotlinx.validation` (`apiCheck`) and `docs/api-surface.txt` diff checks in CI.

## Versioning & Release Policy

- Follows [Semantic Versioning](https://semver.org/). While in `0.x` (currently `0.2.0`), minor versions may include breaking API changes; public binary APIs across all 4 published modules (`relay-runtime`, `relay-compose`, `relay-gradle-plugin`, `relay-network-okhttp`) are tracked via `apiCheck` (`.api` files) in CI.
- Releases are published to Maven Central via `com.vanniktech.maven.publish` (`SonatypeHost.CENTRAL_PORTAL`) and `.github/workflows/release.yml`, with `publishToMavenLocal` dry-run verified on every CI build, including the Gradle plugin marker artifact (`io.relaykotlin:io.relaykotlin.gradle.plugin`, checked by `tools/verify-plugin-marker.sh`).
- Binary-compatibility-validator dumps cover the JVM and Android variants only; the iOS (klib) API surface is not yet dump-checked (`explicitApi()` still applies to the iOS sources). Enabling klib validation requires generating the dumps on macOS.

## Specifications

All 38 SDD specifications (00–37) live in [`specs/`](./specs). Specs describe intended behavior; where code and spec disagree, `docs/parity-fix-loop.md` records the audited status.

## Build & Test

```bash
./gradlew check --no-configuration-cache
./gradlew publishToMavenLocal --no-configuration-cache
```
