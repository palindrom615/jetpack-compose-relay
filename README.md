# jetpack-compose-relay

A **Relay-compatible GraphQL client library** for **Kotlin Multiplatform (JVM / Android) + Jetpack Compose / Compose Multiplatform**, built via **Spec-Driven Development (SDD)**.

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
| `:sample-app` | Executable Compose sample app demonstrating `useLazyLoadQuery`, `useFragment`, and optimistic `useMutation` |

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

## Relay Compatibility Matrix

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

## Performance Architecture

- **Zero-Copy `OverlayRecordSource`**: Optimistic updates, `commitUpdate`, and incoming query normalizations write only sparse deltas without copying untouched records in the store.
- **O(1) Inverted-Index Notifications**: `RelayStore` indexes subscriptions by `seenRecords`, notifying only Composables whose records actually changed.
- **Structural Sharing (`recycleNodesInto`) + Compose `@Immutable`/`@Stable`**: Unchanged subtrees preserve reference identity (`===`), enabling Jetpack Compose to skip recomposing untouched child Composables.
- **Off-Main-Thread Normalization & Thread Safety**: Response normalization runs on `Dispatchers.Default` and `RelayStore` is guarded by a reentrant `StoreLock`.

## Specifications

All 36 SDD specifications live in [`specs/`](./specs).

## Build & Test

```bash
./gradlew check --no-configuration-cache
./gradlew publishToMavenLocal --no-configuration-cache
```
