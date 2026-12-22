# Getting Started with `jetpack-compose-relay`

## 1. Dependencies

Add the runtime & Compose hooks to your module's `build.gradle.kts`:

```kotlin
dependencies {
    implementation("io.github.palindrom615.relay:relay-compose:0.3.0")
    // relay-runtime is transitively included via `api`

    // Optional: OkHttp-backed transport/connector/factory for JVM
    // and Android. relay-runtime itself has no OkHttp dependency;
    // without this module Android uses the zero-dependency
    // AndroidHttpTransport and JVM uses JdkHttpTransport.
    implementation("io.github.palindrom615.relay:relay-network-okhttp:0.3.0")
}
```

## 2. Apply the Gradle Plugin

The plugin is published to Maven Central (not the Gradle Plugin
Portal), so `settings.gradle.kts` must include `mavenCentral()` in
`pluginManagement` for `id("io.github.palindrom615.relay")` to resolve:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
```

```kotlin
// build.gradle.kts
plugins {
    id("io.github.palindrom615.relay") version "0.3.0"
}
```

Requirements: Gradle 9.x running on JDK 17 or newer (the plugin
targets JVM 17, like the runtime modules), and Node.js for the
default `npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4`
fork invocation (or a locally built fork binary via
`compilerBinary` / `RELAY_COMPILER_BINARY`).

relay {
    packageName.set("com.example.graphql.generated")
    // schemaFile / artifactDirectory / clientSchemaFiles default to
    // `schema` / `artifactDirectory` / `schemaExtensions` auto-read from
    // relay.config.json/.js (or the package.json `relay` key), searched
    // upward from the project directory. Explicit values here override
    // the config; readRelayConfig.set(false) disables auto-read. JS
    // configs are not executed by default (string/array literals
    // only); evaluateJsRelayConfig.set(true) opts into evaluating
    // them with node (like relay-compiler itself does) so dynamic
    // values resolve.
    // Default primary path: invoke the Kotlin Relay compiler fork
    // (`npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4`),
    // which emits .graphql.kt directly. Requires Node.js +
    // relay.config.json (JSON configs are merged with
    // language/kotlinPackage/artifactDirectory overrides; JS configs
    // are validated). Set runRelayCompiler.set(false) only when
    // .graphql.kt artifacts are pre-generated/committed, or
    // compilerCommand to listOf("./node_modules/.bin/relay-compiler")
    // for a project-local fork pin.
    // Custom scalars / @Immutable live in relay.config:
    // "customScalarTypes": {"DateTime": "kotlin.String"},
    // "kotlinComposeImmutable": true (Compose stability opt-in;
    // default false so generated sources need no Compose dependency).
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

With `:relay-network-okhttp` on the classpath, Android and JVM can
instead use the 1-line OkHttp factory (HTTP + `graphql-ws`
subscriptions + incremental delivery), passing your own
`OkHttpClient` if you have one:

```kotlin
import io.github.palindrom615.relay.network.okhttp.OkHttpRelayNetwork

val environment = relayEnvironment {
    network(
        OkHttpRelayNetwork.create(
            url = "https://api.example.com/graphql",
            wsUrl = "wss://api.example.com/graphql",
            headers = mapOf("Authorization" to "Bearer $token"),
            // client = myOkHttpClient,
        ),
    )
    initialSource = storage.load()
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

## iOS

`:relay-runtime` and `:relay-compose` publish `iosArm64` and
`iosSimulatorArm64` variants: add them to a Kotlin Multiplatform module
with iOS targets (or a Compose Multiplatform iOS app) and the store,
reader, normalizer, mock environment, and hooks work as on JVM/Android.
Generated Kotlin is wired into `commonMain`, so it is shared with iOS
unchanged.

Built-in iOS transport and file persistence (phase 2, loop7):
`IosRelayNetwork.create(url, wsUrl)` is the 1-line factory (the iOS
counterpart of `OkHttpRelayNetwork.create`), backed by
`IosHttpTransport` (`NSURLSession` data tasks, including
`multipart/mixed` streaming via a delegate-backed session) and
`IosWebSocketConnector` (`NSURLSessionWebSocketTask`, iOS 13+;
peer close codes surface as `WebSocketClosedException`).
`FileRecordSourceStorage(path)` persists the store snapshot
atomically (temp file + rename via `NSString.writeToFile`);
`FileRecordSourceStorage.defaultPath()` points into the app
Documents directory. Custom `HttpTransport`/`WebSocketConnector`
implementations can still be supplied to
`HttpGraphQLNetwork.create(...)` / `GraphQLWsSubscriptionClient(...)`.
Building the iOS targets requires macOS (Xcode toolchain), as with
any Kotlin/Native Apple target; the macOS CI job compiles both iOS
targets and runs the runtime tests (including the iOS storage
round-trip) on the simulator.
