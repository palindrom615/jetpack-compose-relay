# `@live`, `@client_polling`, and Entrypoint / `JSResource`

Document directives `@live` and `@client_polling(interval:)` are supported
(loop5 L5-3), alongside the directive-style Kotlin APIs and the entrypoint
preloading model. This document records the exact compiler lowering
(verified experimentally against the pinned official `relay-compiler`
21.0.1), the setup, the runtime semantics, and the remaining limits.

## 1. Setup: declare the directives in the schema fed to relay-compiler

Append the declarations from
[`relay-live-directives.graphql`](./relay-live-directives.graphql) to the
schema file passed to relay-compiler (`relay.config.json` `"schema"`,
Gradle `relay.schemaFile`):

```graphql
directive @live on QUERY
directive @client_polling(interval: Int!) on QUERY
```

That is your local copy of the server SDL — **the GraphQL server itself
does not need to declare or implement these directives**. They are
client-side instructions; the built-in HTTP/graphql-ws transports strip
them from the operation text before sending (see §3), so the server only
ever sees a plain query.

Then annotate queries in documents as usual:

```graphql
query FeedQuery @live { ... }
query FeedQuery @client_polling(interval: 5000) { ... }
```

Do **not** declare `@live` in a client schema extension
(`relay.config.json` `"schemaExtensions"` / Gradle
`relay.clientSchemaFiles`): relay-compiler strips client directives from
the printed operation text, and `@live` emits no metadata (below), so the
artifact becomes indistinguishable from a plain query and live updates
silently never start. `@client_polling` works from either place, but
keeping both declarations together in the main schema is the supported
setup.

## 2. How relay-compiler 21.0.1 lowers them (verified)

Without the declarations above, the pinned compiler rejects both
directives as `Unknown directive` (`@live_query` was removed in v21 and
also carries no lowering). With them declared, experimentally:

| Document | `params.metadata` | `params.text` |
| --- | --- | --- |
| `query Q @client_polling(interval: 5000)` | `{"live": {"polling_interval": 5000}}` | retains `@client_polling(interval: 5000)` when declared in the main schema; stripped when declared via `schemaExtensions` |
| `query Q @live` | `{}` (the default for every operation — **no live signal**) | retains `@live` when declared in the main schema; stripped (and unrecoverable) via `schemaExtensions` |
| `query Q @live @client_polling(interval: 2000)` | `{"live": {"polling_interval": 2000}}` | retains both (main schema) |

Further compiler facts: `interval` must be a literal integer (a variable
or float is a compiler error; a missing interval crashes the pinned
compiler, hence `Int!` in the declaration); `0`/negative intervals are
emitted as-is and rejected by the adapter with the operation name;
duplicate `@client_polling` keeps the first interval; on a mutation the
compiler emits no live metadata (the adapter fails fast instead of
silently ignoring it).

The adapter (`RelayArtifactParser`) therefore builds
`RequestParameters.metadata.live` (`LiveQueryMetadata`) from
`params.metadata.live.polling_interval` when present, and recovers plain
`@live` (and, as a fallback for hand-written artifacts, a literal
`@client_polling` interval) from the operation text header. Codegen
emits the metadata into the generated query object. When both directives
are present the metadata carries only the interval, so **polling wins**
at runtime (it needs no live-query server support).

Persisted queries: `@client_polling` still works with `text = null`
(the interval is in metadata). Plain `@live` needs the operation text to
be recovered from, so a persisted `@live` query with no text does not
auto-start — use `useLiveQuery`/`startDirectedQuery` for that case.

## 3. Runtime semantics: auto-start, no double fetch, stripped text

- **`useLazyLoadQuery`** auto-starts polling (interval from the
  directive) or the live stream (`@live`) while composed, stopping on
  unmount / variables / `fetchKey` change. The hook owns the initial
  fetch per `fetchPolicy`; the directive handle does no initial fetch of
  its own, so there is no double fetch. Interval polls / live pushes
  publish into the store and recompose through the normal subscription.
  Poll failures keep the last data, report to the new `onDirectiveError`
  parameter, and polling continues; a live-stream failure reports to
  `onDirectiveError`, terminates the stream, and keeps the last data.
  `enableDirectiveLivePolling = false` opts out.
- **`loadQuery`** (runtime and Compose delegate; entrypoint preloading
  goes through it) auto-starts the same way in the given scope, owned by
  the returned `PreloadedQuery` handle: `dispose()` stops
  polling/streaming. Same opt-out and `onDirectiveError` parameters.
  `usePreloadedQuery` needs nothing extra — updates arrive via the
  store subscription.
- **`fetchQuery`/`fetchQueryFlow` deliberately do not auto-start**:
  they are single-value calls with no lifecycle handle to stop
  polling/streaming. Use `loadQuery` or `startDirectedQuery` for
  imperative live/polling.
- **`usePollingQuery`/`useLiveQuery`** remain for queries whose
  documents do not carry the directives (or to override the
  interval/callback). They opt the inner `useLazyLoadQuery` out of
  directive auto-start, so combining them with a directive query does
  not double-poll/double-stream. Likewise an explicit
  `startDirectedQuery` on a directive query should be paired with the
  opt-out at the auto-start site.
- **Sent text**: `GraphQLJsonCodec` (HTTP POST/GET/batch/APQ and the
  graphql-ws subscribe payload) sends `params.textForNetwork()`, which
  strips operation-level `@live`/`@client_polling(...)` when the request
  carries live metadata. `params.text` itself keeps the compiler's
  printed text (and `cacheID` stays consistent with it). Custom
  fetch/subscribe functions that build their own payloads should send
  `params.textForNetwork()` too; `stripLivePollingDirectives(text)` is
  public for the same purpose. Requests *without* live metadata are
  sent unchanged, so a hand-built request that deliberately sends
  `@live` to a live-query-capable server keeps doing so.
  - APQ: with `PersistedQueryMode.APQ` the client computes
    `sha256Hash` itself (loop6 L6-7) over the stripped text actually
    sent, so the registration retry is consistent even for strict APQ
    servers that verify `sha256(query) == hash`; no compiler-supplied
    hash is needed.

Live updates themselves are the existing mechanism: an initial fetch,
then server-pushed full query results over the subscription transport
published under the query root (`RelayEnvironment.executeLiveQuery`).
The server must support that push shape on its subscription endpoint;
polling needs no server support at all.

## 4. Directive-style Kotlin API (no document directives)

For queries whose documents cannot carry the directives, the same
semantics are available from Kotlin:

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

Both `startDirectedQuery` branches perform an initial fetch honoring the
`fetchPolicy` argument (default `STORE_OR_NETWORK`): the live branch then
applies subscription-transport pushes, the polling branch then refetches
every interval. A failed initial/poll fetch reports to `onError` and
polling continues; disposing stops either branch. `startPollingQuery`
exposes the same initial-fetch `fetchPolicy` directly — pass
`STORE_ONLY` when the caller owns the initial load.
`startMetadataDirectedQuery` is the metadata-driven dispatch used by the
auto-start paths, exposed for custom lifecycles (returns null when the
query carries no directive metadata).

In Compose UI, `useLiveQuery` and `usePollingQuery` wrap
`useLazyLoadQuery` with automatic dispose-on-unmount; `useLazyLoadQuery`
owns the initial fetch there, so both hooks start their live/polling
handle with `STORE_ONLY` to avoid a double fetch.

## 5. `JSResource` and code-split entrypoints

### Why JSResource has no 1:1 JVM/Android equivalent
In React Relay (Web), `EntryPoint` pairs `getPreloadProps` with a
`JSResource` pointing to a JS bundle chunk so the browser can download
the component code in parallel with the GraphQL query. On JVM and
Android, application code is AOT/DEX-packaged (or split via Android Play
Feature Delivery / Gradle modules), so there is no universal runtime
module loader for arbitrary Kotlin classes.

### Workaround design
- `RelayEntryPoint<TProps>` + `preloadEntryPoint(...)` own query
  preloading and store retention without requiring Compose. Queries
  preloaded this way auto-start `@live`/`@client_polling` via
  `loadQuery`, owned by the preloaded handle.
- `LazyEntryPointResource<T>` provides a suspendable, cached resource
  handle (`load()` / `getIfLoaded()`) that apps can back with Play
  Feature Delivery, Dagger/Hilt `Lazy<T>`, or Koin lazy modules.
  Concurrent `load()` calls coalesce onto a single in-flight load
  (loader invoked once, all callers await the same result); the shared
  load runs detached from any single caller, so cancelling one caller
  does not cancel it for the others — and even if every caller cancels,
  it completes and caches. A failed load is not cached: current awaiters
  receive the failure and the next `load()` retries.
- `RelayEntryPoint` accepts an optional `rootResource:
  LazyEntryPointResource<*>` (the `JSResource` root counterpart):
  `preloadEntryPoint` starts loading it in parallel with the queries,
  and the caller awaits the same coalesced load via
  `preloaded.rootResource?.load()` or renders from `getIfLoaded()`. A
  kickoff failure is not thrown by `preloadEntryPoint`; it surfaces on
  the next `load()` await, which retries. Disposing the preloaded
  entrypoint does not cancel the root load — its cached result stays
  valid for the next preload.
- Compose's `useEntryPointLoader` + `EntryPointContainer` handle
  lifecycle and disposal (the loader goes through `preloadEntryPoint`,
  so a declared `rootResource` starts loading there too; the container
  still receives the root composable from the app).

### Typed entrypoints (loop6 L6-9b)

The untyped `RelayEntryPoint<TProps>` above mirrors JS entrypoints:
queries in a `Map<String, PreloadedQuery<*>>` (retrieved via the
unchecked `query<TData>(name)` cast) and extra props in a
`Map<String, Any?>`. `TypedRelayEntryPoint<TProps, TQueries,
TExtraProps>` + `preloadTypedEntryPoint(...)` keep the same lifecycle
(root-resource kickoff, dispose-owns-queries, idempotent dispose) but
let the app choose the query-bundle and extra-props types — typically
a data class with one `PreloadedQuery<TData>` field per query, started
with the typed `loadQuery` overload:

```kotlin
data class ProfileQueries(val user: PreloadedQuery<ProfileQuery.Data>)
data class ProfileExtra(val title: String)

val profileEntryPoint =
    typedRelayEntryPoint<ProfileProps, ProfileQueries, ProfileExtra> { props ->
        val user = loadQuery(ProfileQuery, ProfileQuery.Variables(id = props.userId))
        TypedEntryPointPreloadProps(
            queries = ProfileQueries(user = user),
            extraProps = ProfileExtra(title = "Profile"),
        )
    }

// Compose: useTypedEntryPointLoader + TypedEntryPointContainer give
// content(queries: ProfileQueries, extraProps: ProfileExtra, props)
// with no string keys or casts. A single-query bundle may use the
// PreloadedQuery itself as TQueries; it is disposed automatically.
```

The `typedRelayEntryPoint` factory runs the preload lambda with an
`EntryPointPreloadScope` receiver: queries started via the scope's
`loadQuery` (Map or typed variables) — and polling/live handles via
`startPollingQuery` / `startLiveQuery`, or any `Disposable` passed to
`track(...)` — are owned by the preload and disposed with it, so a
bundle data class does not re-list them in `disposables`. If the
lambda throws after starting queries, the tracked handles are disposed
before the failure propagates. The raw `TypedRelayEntryPoint`
constructor (bare `environment, scope, props`) remains available;
there, list every preloaded query in `disposables` explicitly (a
bundle data class is not itself `Disposable`). Explicitly listed
disposables are merged with scope-tracked ones and identity-deduped at
dispose, and disposal also disposes `queries` when it is `Disposable`.
The untyped entrypoint remains for dynamic, route-driven query sets.
