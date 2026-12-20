# Getting Started with `jetpack-compose-relay`

## 1. Dependencies

Add the runtime & Compose hooks to your module's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("io.github.palindrom615.relay:relay-compose:0.2.0")
    // relay-runtime is transitively included via `api`
}
```

## 2. Apply the Gradle Plugin

```kotlin
plugins {
    id("io.relaykotlin") version "0.2.0"
}

relay {
    packageName.set("com.example.graphql.generated")
    // schemaFile / artifactDirectory / clientSchemaFiles default to
    // `schema` / `artifactDirectory` / `schemaExtensions` auto-read from
    // relay.config.json/.js (or the package.json `relay` key), searched
    // upward from the project directory. Explicit values here override
    // the config; readRelayConfig.set(false) disables auto-read. JS
    // configs are never executed — only string/array literals are read,
    // dynamic values are skipped with a warning.
    // Default primary path: invoke the official Meta relay-compiler
    // (`npx --yes relay-compiler@21.0.1`) before Kotlin codegen.
    // Requires Node.js + relay.config.json. Set runRelayCompiler.set(false)
    // only when artifacts are pre-generated/committed, or compilerCommand
    // to listOf("./node_modules/.bin/relay-compiler") for a project-local pin.
}
```

## 3. Create a `RelayEnvironment`

### Android (Jetpack Compose)
```kotlin
val storage = FileRecordSourceStorage(File(context.cacheDir, "relay_store.json"))

val environment = relayEnvironment {
    http(
        url = "https://api.example.com/graphql",
        headers = mapOf("Authorization" to "Bearer $token"),
        transport = AndroidHttpTransport(),
    )
    initialSource = storage.load()
    gcReleaseBufferSize = 10
    logger = RelayLogger { event -> println("[Relay] $event") }
}
```

### JVM / Desktop
```kotlin
val storage = FileRecordSourceStorage(File(cacheDir, "relay_store.json"))

val environment = relayEnvironment {
    http(
        url = "https://api.example.com/graphql",
        headers = mapOf("Authorization" to "Bearer $token"),
        transport = JdkHttpTransport(),
    )
    subscriptions(
        GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = JdkWebSocketConnector(),
        ).asSubscribeFunction(),
    )
    initialSource = storage.load()
    gcReleaseBufferSize = 10
    logger = RelayLogger { event -> println("[Relay] $event") }
}
```

## 4. Provide the Environment at Your Root Composable

```kotlin
@Composable
fun App(environment: RelayEnvironment) {
    RelayEnvironmentProvider(environment) {
        FeedScreen()
    }
}
```

## iOS (phase 1)

`:relay-runtime` and `:relay-compose` publish `iosArm64` and
`iosSimulatorArm64` variants: add them to a Kotlin Multiplatform module
with iOS targets (or a Compose Multiplatform iOS app) and the store,
reader, normalizer, mock environment, and hooks work as on JVM/Android.
Generated Kotlin is wired into `commonMain`, so it is shared with iOS
unchanged.

Phase 1 deliberately excludes built-in iOS transport and file
persistence (phase 2): there is no `NSURLSession`-backed
`HttpTransport`/`WebSocketConnector` and no iOS `FileRecordSourceStorage`
yet. Supply your own transport/connector implementations to
`HttpGraphQLNetwork.create(...)` / `GraphQLWsSubscriptionClient(...)`,
and persist with `RelayStorePersistence` snapshot strings
(`store.exportSnapshot()` / `RelayStorePersistence.deserialize(...)` as the store's `initialSource`) written
through your app's own file storage. Building the iOS targets requires
macOS (Xcode toolchain), as with any Kotlin/Native Apple target.
