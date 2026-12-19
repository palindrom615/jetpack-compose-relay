# `@live`, `@client_polling`, and Entrypoint / `JSResource` Deviations

This document records the platform and compiler deviations between React Relay v21.0.1 and `jetpack-compose-relay` for live queries, polling, and code-split entrypoints, along with the Kotlin-side workaround APIs.

## 1. `@live` and `@client_polling` Directives

### Why OSS `relay-compiler@21.0.1` rejects them
Verified against the pinned official `relay-compiler@21.0.1`:
- `@live` and `@client_polling` are rejected as `Unknown directive` during GraphQL validation.
- `@live_query` was removed in Relay v21.
- Because `jetpack-compose-relay` reuses the official OSS `relay-compiler@21.0.1` without forking or patching its GraphQL validator, these directives cannot be placed in `.graphql` / `graphql` tagged documents unless the server schema explicitly declares custom directives (which the compiler still does not lower into polling/live metadata).

### Kotlin-side directive-style API
Instead of document directives, `relay-runtime` provides directive-style modifiers on generated `RelayQuery` objects in `LivePollingEntrypoint.kt`:

```kotlin
// @live equivalent
val liveDisposable = startDirectedQuery(
    environment = env,
    scope = scope,
    directedQuery = FeedQuery.withLive(),
    variables = mapOf("first" to 10),
)

// @client_polling(interval: 5000) equivalent
val pollDisposable = startDirectedQuery(
    environment = env,
    scope = scope,
    directedQuery = FeedQuery.withClientPolling(intervalMs = 5_000L),
    variables = mapOf("first" to 10),
)
```

In Compose UI, `useLiveQuery` and `usePollingQuery` wrap `useLazyLoadQuery` with automatic dispose-on-unmount.

## 2. `JSResource` and Code-Split Entrypoints

### Why JSResource has no 1:1 JVM/Android equivalent
In React Relay (Web), `EntryPoint` pairs `getPreloadProps` with a `JSResource` pointing to a JS bundle chunk so the browser can download the component code in parallel with the GraphQL query. On JVM and Android, application code is AOT/DEX-packaged (or split via Android Play Feature Delivery / Gradle modules), so there is no universal runtime module loader for arbitrary Kotlin classes.

### Workaround design
- `RelayEntryPoint<TProps>` + `preloadEntryPoint(...)` own query preloading and store retention without requiring Compose.
- `LazyEntryPointResource<T>` provides a minimal suspendable, cached resource handle (`load()` / `getIfLoaded()`) that apps can back with Play Feature Delivery, Dagger/Hilt `Lazy<T>`, or Koin lazy modules.
- Compose's `useEntryPointLoader` + `EntryPointContainer` handle lifecycle and disposal.
