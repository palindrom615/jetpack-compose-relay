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
    schemaFile.set(layout.projectDirectory.file("schema.graphql"))
    artifactDirectory.set(layout.projectDirectory.dir("__generated__"))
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
