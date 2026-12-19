# jetpack-compose-relay

A GraphQL client library for **Kotlin Multiplatform (JVM / Android) + Jetpack Compose / Compose Multiplatform** that aims for behavioral parity with **React Relay v21.0.1** where the Kotlin/Compose platform allows it. It is not a drop-in replacement and not 100% compatible: parity is evidenced by cross-language golden traces replayed against the official `relay-runtime` 21.0.1, artifacts produced by the official Meta `relay-compiler` 21.0.1, and recorded benchmarks — see [Known deviations](#known-deviations-from-react-relay) and `docs/parity-fix-loop.md` for the audited item-by-item status and remaining gaps.

## Architecture

```mermaid
flowchart LR
    RC["Meta relay-compiler (Rust)"] -->|".graphql.js / .graphql.json"| Adapter["relay-compiler-adapter"]
    SDL["schema.graphql"] --> Adapter
    Adapter -->|"Type-safe Kotlin + FragmentRef"| Plugin["relay-gradle-plugin"]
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
| `:relay-compiler-adapter` | Invokes the official Meta `relay-compiler` (pinned 21.0.1), parses its JS/TS/JSON artifacts + GraphQL SDL schemas, and generates type-safe Kotlin models with compile-time Data Masking (`FragmentRef`) |
| `:relay-gradle-plugin` | Gradle plugin (`id("io.relaykotlin")`) with `@CacheableTask` (`generateRelayKotlin`) and automatic Kotlin source-set wiring |
| `:relay-network-okhttp` | OkHttp-backed `HttpTransport` for JVM/Android |
| `:sample-app` | Executable JVM Compose sample demonstrating `useLazyLoadQuery`, `useFragment`, and optimistic `useMutation` (no Android target yet) |
| `:benchmarks` | JVM benchmark suite compared against Node `relay-runtime` (not published; see `benchmarks/results.md`) |

Seven modules are included by default (`settings.gradle.kts`); an eighth, `:android-benchmark`, is opt-in via `RELAY_ANDROID_BENCHMARK=1` and needs an Android SDK/device.

## Quick Start

### 1. Apply the Gradle Plugin

```kotlin
plugins {
    id("io.relaykotlin")
}

relay {
    packageName.set("com.example.graphql.generated")
    schemaFile.set(layout.projectDirectory.file("schema.graphql"))
    artifactDirectory.set(layout.projectDirectory.dir("__generated__"))
    // Primary path (default): invoke the official Meta relay-compiler,
    // version-pinned as `npx --yes relay-compiler@21.0.1`, before Kotlin
    // codegen. Requires Node.js and a relay.config.json (see below).
    // Set runRelayCompiler.set(false) only for pre-generated artifacts,
    // and compilerCommand to a project-local binary when you pin
    // relay-compiler in your own package.json.
}
```

GraphQL documents, validation, and transforms (`@connection`, `@refetchable`,
`@arguments`, `@required`, `@catch`, declarative mutation directives, …) are
handled by the **official relay-compiler**, not reimplemented in Kotlin: write
documents as `graphql` literals, add a `relay.config.json`
(`src`, `schema`, `artifactDirectory` matching `relay.artifactDirectory`
above), and `generateRelayKotlin` runs the compiler and translates its
artifacts to Kotlin. What remains Kotlin-side is artifact parsing, Kotlin
code generation, and schema SDL reading for typed fields / possible types
(which artifacts do not carry). A pinned, runnable example lives in
[`tools/relay-compiler-fixtures`](./tools/relay-compiler-fixtures).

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
                        variables = mapOf("id" to post.id),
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
- **Data Masking & Directives**: `FragmentRef<T>`, Polymorphic `sealed interface` codegen (`InlineFragment`), Relay Resolvers (`@relayResolver`), `@argumentDefinitions`, `@connection` (`ConnectionHandler`), `@refetchable`, `@required(action: NONE|LOG|THROW)`, `@catch(to: RESULT|NULL)`, `@inline` (`readInlineData`), `@relay(plural: true)`, `@deleteRecord`, `@appendEdge`, `@prependEdge`, `ClientExtension`, `@defer`, `@stream`
- **Compose Hooks**: `useLazyLoadQuery` (all 4 `FetchPolicy` modes), `useFragment`, `usePluralFragment`, `usePaginationFragment`, `useRefetchableFragment`, `loadQuery` + `usePreloadedQuery`, `useMutation` (optimisticResponse, optimisticUpdater, updater), `useSubscription`
- **Network**: HTTP GraphQL + Persisted Queries (`JdkHttpTransport`), `graphql-ws` WebSocket Subscriptions (`JdkWebSocketConnector`)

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

- [Official relay-compiler reuse](docs/relay-compiler.md) — pinned compiler pipeline, fixtures, what remains Kotlin-side
- [Cross-language golden traces](tools/golden-traces/README.md) — official relay-runtime 21.0.1 traces replayed against the Kotlin runtime
- [Getting Started](docs/getting-started.md) — Maven Central (`io.github.palindrom615.relay:relay-compose:0.1.0`), Gradle Plugin & `RelayEnvironment` setup
- [Compose Hooks Guide](docs/compose-hooks-guide.md) — `useLazyLoadQuery`, `useFragment`, `usePaginationFragment`, `useMutation`, `useSubscription`
- [Testing, `@Preview` & Debugging](docs/testing-and-previews.md) — `RelayMockEnvironment`, `MockPayloadGenerator`, `dumpDebugString()`

## Performance characteristics

Measured numbers (shared VM, Temurin 21 vs Node 24, identical payloads) are recorded in [`benchmarks/results.md`](./benchmarks/results.md) and [`docs/benchmarks.md`](./docs/benchmarks.md); no performance claim is made beyond that data. Design points:

- **Sparse-delta `OverlayRecordSource`**: optimistic updates, `commitUpdate`, and incoming normalizations write only changed records into a delta overlay instead of copying the whole store. This avoids full-store copies; it is not literally zero-copy (changed records and delta maps are allocated, and commits merge deltas back).
- **Inverted-index notifications**: `RelayStore` indexes subscriptions by `seenRecords`, so notification work scales with the subscriptions affected by changed records rather than all subscribers. Lookup is hash-indexed, not a guaranteed O(1) bound.
- **Structural sharing (`recycleNodesInto`) + Compose `@Immutable`/`@Stable`**: unchanged subtrees preserve reference identity (`===`), enabling Compose to skip recomposing untouched child Composables.
- **Background normalization**: response normalization runs on `Dispatchers.Default`. `RelayStore` mutations/lookups are guarded by a reentrant `StoreLock`; this makes store operations safe to call concurrently, but user callbacks (updaters, handlers, logger) still run under the documented threading rules and must not block.

## Known deviations from React Relay

Deliberate or platform-driven differences from React Relay v21.0.1 (see `docs/parity-fix-loop.md` for the full audit trail):

- **GraphQL `errors` throw**: a non-empty `errors` array throws/terminates with `GraphQLResponseException(errors, data)` after partial data is published (updaters/handlers run, optimistic updates roll back). React Relay instead delivers partial data with errors attached. Subscription/incremental flows emit the partial chunk first, then terminate.
- **GC defaults**: `RelayStore(gcReleaseBufferSize = 0)` by default and no `queryCacheExpirationTime` equivalent; pass a buffer size explicitly if you want Relay-JS-like release buffering.
- **`@live` is a runtime API, not a directive**: the OSS relay-compiler 21.0.1 rejects `@live`/`@client_polling`, so live/polling behavior is exposed as `startLiveQuery` / `executeLiveQuery` / Compose `useLiveQuery`/`usePollingQuery` instead of document directives.
- **Resolver object returns are `Any?`**: `@relay_resolver` / client-extension resolvers returning objects surface as `Any?` in generated Kotlin rather than a generated typed model.
- **Custom scalars are `Any`**: schema custom scalars map to `Any` in generated code unless a scalar mapping is configured; there is no per-scalar typed codec by default.
- **Sample/Android limits**: `:sample-app` is a JVM Compose executable (no Android target, no on-device UI tests yet), and `:android-benchmark` is a compile-checked skeleton that has not been run on a device. Android library targets are compile-checked, not device-verified.

## Specifications

All 38 SDD specifications (00–37) live in [`specs/`](./specs). Specs describe intended behavior; where code and spec disagree, `docs/parity-fix-loop.md` records the audited status.

## Build & Test

```bash
./gradlew check --no-configuration-cache
./gradlew publishToMavenLocal --no-configuration-cache
```
