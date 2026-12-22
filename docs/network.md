# Network layer decisions

GraphQL-over-HTTP is implemented in `HttpGraphQLNetwork` (common code)
over a pluggable `HttpTransport` (`JdkHttpTransport`, Android
`AndroidHttpTransport`, OkHttp `OkHttpTransport` /
`OkHttpRelayNetwork.create` from `:relay-network-okhttp`).
Decisions from parity item 14; builder/factory wiring from loop5
L5-4; OkHttp module split from loop7:

## Entry points

- `relayEnvironment { http(url, headers, transport, ...) }` accepts
  the full `HttpGraphQLNetwork.create` option set (`headerProvider`,
  `persistedQueryMode`, `getForQueries`, `batchWindowMs` /
  `maxBatchSize`, `incrementalMultipart`, `authRefresh`,
  `retryPolicy`). The builder also exposes `graphQLErrorPolicy`
  (default `DELIVER`). `incrementalMultipart`
  defaults to **true** in the builder (opt-in in
  `HttpGraphQLNetwork.create`): the stream request also accepts plain
  JSON, so non-multipart servers answer normally, and
  `executeIncremental` no longer silently degrades to a single fetch.
  `subscriptions(...)` may be called before or after `http(...)`;
  neither drops the other's function (fetch/stream/subscribe are all
  preserved).
- JVM and Android: `OkHttpRelayNetwork.create(...)`
  (`:relay-network-okhttp`, which publishes JVM and Android variants
  from one shared implementation; OkHttp is an `api` dependency of
  that module because its public API exposes `OkHttpClient`).
  Loop7 removed the former `AndroidOkHttpRelayNetwork` /
  `AndroidOkHttpTransport` / `AndroidOkHttpWebSocketConnector`
  copies from `relay-runtime`'s `androidMain`: `relay-runtime` now
  has no OkHttp dependency and no okhttp3 types in its public API.
  Migration: add
  `implementation("io.github.palindrom615.relay:relay-network-okhttp:0.3.0")`
  and rename `AndroidOkHttp*` to `OkHttp*`
  (`io.github.palindrom615.relay.network.okhttp` package); options are unchanged.
  The zero-dependency `AndroidHttpTransport` (`HttpURLConnection`)
  remains in `relay-runtime` for Android consumers who do not want
  OkHttp at all.

## Dynamic auth headers

Pass `headerProvider: suspend () -> Map<String, String>` to
`HttpGraphQLNetwork.create`, `OkHttpRelayNetwork.create`, or the
builder's `http(...)`. It is evaluated
on **every** request (fetch, incremental stream, batch, each retry) and
per WebSocket connect, merged over static `headers`. On HTTP 401 with a
provider and/or an `authRefresh: suspend () -> Unit` hook present, the
request retries **once** with refreshed headers. Concurrent 401s share
**one** refresh (single-flight, loop6 L6-8): `authRefresh` runs once
(e.g. renew the token `headerProvider` reads), the provider is
re-evaluated once by the refresh leader, and every waiter retries with
those same headers; a 401 from a request built before a completed
refresh reuses the refreshed headers without refreshing again. A
throwing refresh propagates to all waiters and a later 401 may retry
it. `authRefresh` alone (no provider) also enables the 401 retry.

## Opt-in 429/5xx retry (loop6 L6-8)

`retryPolicy = HttpRetryPolicy(...)` on the same entry points retries
responses with a retryable status (default 429, 500, 502, 503, 504) up
to `maxAttempts` **total** attempts, waiting
`initialBackoffMs × backoffMultiplier^(attempt-1)` capped at
`maxBackoffMs`, ±`jitterRatio` jitter. A `Retry-After` header
(delta-seconds or HTTP-date) is honored as a floor and is not capped
by `maxBackoffMs`. It applies to single fetch, batched queries, and
the incremental stream's initial response (an already-emitting stream
is never replayed; a discarded streaming response is closed). The 401
auth retry is separate and does not consume attempts. Transport
exceptions are not retried. Retrying is not query-only — a retried
mutation may execute twice server-side — so narrow
`retryableStatusCodes` (e.g. to 429) where that matters. Default is
`null`: no status retry, previous behavior.

## Cancellation and timeouts (loop5 L5-5)

Cancelling the calling coroutine propagates to the transport instead
of waiting for the response: `OkHttpTransport` (JVM and Android
variants) cancels the `Call`; `JdkHttpTransport` runs `sendAsync`
and cancels the future; `AndroidHttpTransport` disconnects the
`HttpURLConnection` and closes the response stream (disconnect alone
is not guaranteed to unblock a parked body read). Cancelling
incremental-stream collection likewise cancels/closes the response
body, unblocking a pending read; the cancel-induced `IOException` is
translated back to `CancellationException`.

Coverage (loop7 item 6): the `invokeOnCancellation` wiring is
unit-tested socket-free on the host JVM for both Android paths --
`AndroidHttpTransportCancellationTest` (relay-runtime
androidUnitTest, fake `HttpURLConnection` blocking in connect/body
read) and `OkHttpTransportCancellationTest` (`:relay-network-okhttp`
jvmAndroidTest, run by both the JVM and Android host unit-test
tasks against the shared implementation). Device-only remainder:
actual socket teardown timing through Android's `HttpURLConnection`
implementation and OkHttp's Android dispatcher/platform, including
mid-TLS-handshake cancellation, needs a device/emulator run; the
connect/read/call timeouts below are the backstop.

Timeouts (all opt-in; null keeps client defaults):

- OkHttp: `OkHttpTransport(client, connectTimeoutMs, readTimeoutMs,
  callTimeoutMs)` (JVM and Android variants).
  Connect/read override the supplied client on a derived client
  (shared pool/dispatcher); `callTimeoutMs` caps the whole exchange
  per call, including streaming body download — leave it unset for
  long-lived `@defer` streams. OkHttp defaults are 10s
  connect/read/write with no call timeout.
- JDK: `JdkHttpTransport(client, requestTimeoutMs)` passes
  `HttpRequest.timeout` (the JDK client has no request timeout by
  default); connect timeout is a `HttpClient.Builder` setting.
- Android `HttpURLConnection`: `AndroidHttpTransport(connectTimeoutMs
  = 15_000, readTimeoutMs = 30_000)`; read timeout applies per read.

## Status, headers, extensions

`GraphQLResponse` carries `httpStatus`, `httpHeaders`, and top-level
GraphQL `extensions` when the transport reports them (built-in transports
do; a custom transport implementing only `post()` leaves status null).
A non-2xx response whose body is a GraphQL `errors` payload is delivered
as a `GraphQLResponse` with the status set, so the standard error policy
applies. Other non-2xx bodies throw `GraphQLHttpException(status,
headers, body)`.

## Persisted queries

`PersistedQueryMode`, default **`DOC_ID_ONLY`**: when relay-compiler
emitted `params.id`, send `{"doc_id": id, ...}` without query text (the
server already has the document; sending text defeats persistence).
Alternatives: `ID_AND_QUERY` (legacy `id` + `query` both) and `APQ`
(Apollo Automatic Persisted Queries: `extensions.persistedQuery`
`{version: 1, sha256Hash}` first, one retry with query text on
`PersistedQueryNotFound`). The hash is **computed client-side**
(loop6 L6-7, pure-Kotlin `Sha256` in common code) over the operation
text actually sent — after `@live`/`@client_polling` stripping — so
neither relay-compiler persistConfig nor a user-supplied hash is
required, and a compiler `doc_id` in `params.id` is not mistaken for
the hash. Only a text-less persisted operation falls back to
`params.id` as the hash (and cannot register on a miss). The
registration retry covers single fetch (POST and GET), batched
queries (only the missed entries are re-sent, with text, and spliced
back in order), the incremental stream (a first-chunk miss is
discarded before emission and re-requested with text), and graphql-ws
subscribe (an APQ `error` frame re-sends the subscribe once on the
same socket/id with text; after a reconnect the hash-only form is
tried again).

### Compiler manifest (`persistConfig`)

relay-compiler's `persistConfig` is consumed as-is. Two forms:

- **Local**: `"persistConfig": { "file": "./persisted-queries.json",
  "algorithm": "MD5" | "SHA1" | "SHA256", "include_query_text": false }`
  (note the snake_case key). The compiler reads the manifest file — a
  single JSON object mapping **persisted id -> operation text**, keys
  sorted, pretty-printed — adds new operations under their hash, and
  rewrites it. Generated artifacts carry `params.id` = manifest key
  and `params.text = null` (`include_query_text: true` keeps the text
  next to the id). Deploy the manifest to the server so it can resolve
  `doc_id`.
- **Remote**: `"persistConfig": { "url": "https://…/persist",
  "params": { … }, "headers": { … }, "concurrency": 4,
  "includeQueryText": false }` (camelCase here). The compiler POSTs
  each document to `url` (`text` form parameter plus `params`, with
  `headers`) and uses the returned id; no manifest file is written.

The Gradle plugin auto-reads `persistConfig` from `relay.config.*`
(JSON fully; JS literals or node evaluation with
`relay.evaluateJsRelayConfig`), rebases a relative local `file`
against the config directory in the merged config handed to the
compiler, and creates the manifest as `{}` when missing — the
compiler rejects a local persistConfig whose file does not exist yet,
and would silently discard a corrupt one, so the plugin fails fast on
a manifest that is not an id -> text JSON object instead. The
manifest is tracked as a compiler-task input (deleting/editing it
re-runs the compiler; after a run that added operations the next
build re-runs once, then is up-to-date). Override the path with
`relay.persistedQueryManifestFile` (JSON configs are rewritten to it;
JS configs must already declare the same `persistConfig.file`).

Client-side, the manifest is optional — `DOC_ID_ONLY` needs only the
artifact's `params.id` — but shipping it enables
`PersistedQueryManifest.parse(manifestJson)` passed as
`persistedQueryManifest` to `HttpGraphQLNetwork.create`, the builder
`http(...)`, `OkHttpRelayNetwork.create` / `IosRelayNetwork.create`,
or `GraphQLWsSubscriptionClient`. Resolution is exact-match by id or
by operation text (the manifest has no operation names): text-only
artifacts send the persisted `doc_id` instead of the full text, and
id-only artifacts recover their text for `ID_AND_QUERY` and for the
APQ registration retry. Unknown id/text falls back to the artifact's
own params unchanged.

## GET

Opt-in `getForQueries = true`: QUERY operations without uploads use GET
with percent-encoded `operationName` / `doc_id`|`query` / JSON
`variables` (and APQ `extensions`). Mutations and subscriptions always
POST. Requires transport GET support (built-ins support it).

## Batching

Opt-in `batchWindowMs > 0` (plus `maxBatchSize`, default 10): QUERY
operations arriving within the window coalesce into one POST of a JSON
array; responses are demultiplexed in order and per-operation GraphQL
errors stay per-operation. Mutations, uploads, and GET requests are
never batched. The server must support batched operations. Cancelling a
caller does not remove its operation from an already-queued batch.

## Uploads

Put a `GraphQLUpload(fileName, contentType, bytes)` anywhere in the
variables structure; the request switches to the GraphQL multipart
spec (`operations` with upload slots nulled, `map` of variable paths,
file parts). Requires transport multipart support (built-ins support
it).

## Incremental delivery

`incrementalMultipart = true` (default in `OkHttpRelayNetwork` and
the builder's `http(...)`) sends
`Accept: multipart/mixed; deferSpec=20220824, application/json` on the
stream fetch and parses `@defer`/`@stream` chunks. With a streaming
transport (built-ins), parts are emitted as their terminating boundary
arrives (parity item 23); other transports fall back to whole-body
parsing. Each chunk is carried as raw JSON text (see below).

Both incremental envelope generations are consumed (loop5 L5-6):

- **`deferSpec=20220824`** (Apollo-style): chunks of
  `{data, hasNext}` followed by
  `{incremental: [{label, path, data|items}], hasNext}`.
- **Newer pending/completed envelope**: the first chunk announces
  `pending: [{id, path, label}]`; later chunks carry
  `incremental: [{id, subPath?, data|items}]` and
  `completed: [{id, errors?}]` (entries that carry `path` directly
  alongside `completed` are also accepted). These surface as
  `GraphQLResponse.pending` / `completed` and
  `IncrementalPayload.id` / `subPath`; scalar `@stream` items are
  kept verbatim in `IncrementalPayload.itemValues` (the map-typed
  `items` projects them to null).

Consumption is not limited to `executeIncremental`: the standard
`RelayEnvironment.execute` path (and therefore Compose
`useLazyLoadQuery`, `fetchQuery`, `loadQuery`) detects
`@defer`/`@stream` operations (AST `Defer`/`Stream` selections or the
directive in the operation text) and, when the network has a stream
function, collects it chunk by chunk — each chunk publishes to the
store progressively (Compose renders `Loading(partialData)` under
`STORE_OR_NETWORK`/`STORE_AND_NETWORK`, then `Success`), and the
awaited result is the merged final response (deep-merged `data`,
concatenated `errors`/`incremental`/`pending`/`completed`,
`hasNext = false`). Ordinary queries keep the single-fetch path
(batching, GET, APQ untouched); a single response that still carries
incremental entries has them applied too, as do mutation, subscription,
and live-query payloads. The query response cache stores the merged
response, so cache hits republish complete data without re-appending
streamed items. `executeIncremental` remains for callers that want
the chunk stream itself.

Merging is AST-based: the payload `path` (response keys + list
indices) is walked against the operation's normalization selections,
so aliased and argument-carrying fields resolve to their storage
keys, list indices select the actual item record, deferred `data`
merges recursively (nested linked/plural fields, scalar codecs,
handles) writing only payload-present fields, and streamed `items`
append to the declared linked-record or scalar list. Payload fields
outside the operation AST (split-operation deferred fragments) merge
generically and deeply under their response key; an unresolvable path
(explicitly null parent/item) drops the payload rather than merging
it into the root.

Limits: the incremental stream path does not batch or use GET
(`@defer`/`@stream` operations bypass those), and streamed items
append to the declared list field itself — a `@connection` handle
record derived from the initial chunk is not re-merged per streamed
edge. The APQ registration retry and the 401/429/5xx retries do apply
to the stream's initial response (see above).

Errors follow the environment's `GraphQLErrorPolicy` consistently
across top-level, incremental, and `completed` errors: under the
default `DELIVER` (loop6 L6-10) the errors are delivered on the
merged response / chunk (and stored as record `__errors` where the
field is null), unless no data or incremental payload was delivered
at all; under opt-in `THROW` the chunk is published (and emitted, on
flow entry points), then `GraphQLResponseException` terminates
execution.

## Response decoding: streaming normalization (loop4 L4-2)

Built-in paths that receive response **text** — HTTP fetch (including
GET, uploads, and APQ retries), batched responses (each element carried
as its raw slice), `multipart/mixed` incremental chunks, and
graphql-ws `next` payloads (raw slice of the frame) — do not decode a
JSON tree. `GraphQLJsonCodec.decodeResponse(jsonText)` wraps the text
as `GraphQLResponse.rawJson`; `RelayEnvironment` streams it into
records with `StreamingJsonNormalizer` by default, so query, mutation
(optimistic replace/rollback, updaters, handlers), subscription,
live-query, and incremental execution all share the streaming path.
The envelope is parsed once during normalization and primed back onto
the response, so the error policy (`THROW`/`DELIVER`) and incremental
merge never rescan the text; `errors`/`incremental`/`pending`/
`completed`/`hasNext`/`extensions` and the `data` Map also materialize
lazily on first read
when a response is inspected outside the environment (e.g. APQ
`PersistedQueryNotFound` detection, non-2xx GraphQL-errors delivery).

Fallbacks, all deliberate:

- `RelayEnvironment(useStreamingJsonNormalization = false)` (or the
  `relayEnvironment { }` builder property) routes raw-text responses
  through the pre-L4-2 kotlinx tree decoder, including its exception
  type and duplicate-key last-wins behavior.
- Already-decoded payloads from custom networks/mocks — a `data` Map,
  or a JsonElement via `GraphQLJsonCodec.decodeResponse(JsonObject)` —
  always use the Map/tree normalizer; there is no text to stream.
- Mutation `optimisticResponse` is a Map by API shape and normalizes
  through the tree/Map normalizer; the server payload still streams.

Strictness differences on the streaming path: malformed JSON fails
with `IllegalArgumentException` carrying the input position (tree:
`SerializationException`), a duplicate top-level `"data"` key is
rejected (tree: last-wins), and container nesting deeper than 512 is
rejected. Validation is deferred until normalization or first
envelope/`data` read; only the leading object brace is checked at
decode time (non-2xx handling forces the envelope scan so malformed
error bodies still become `GraphQLHttpException`).

Cost note: streaming normalization peeks each object's top level
(`id`/`__typename`/abstract keys) before normalizing it, so object
subtrees are scanned roughly twice (peek + normalize) in exchange for
never allocating the intermediate tree; the recorded allocation win
(3.19 MiB vs 5.02 MiB at 1,000 records) is from
`benchmarks/results.md`, measured on the normalizer before this wiring
— re-measure before quoting end-to-end numbers.

## GraphQL-WS subscriptions

`GraphQLWsSubscriptionClient` (parity item 15) multiplexes every concurrent
subscription over **one** socket: it opens lazily on the first subscription,
closes when the last one ends, and cancelling one collector sends a client
`complete` for that operation only. `connectionParams` plus
`connectionParamsProvider` (evaluated per (re)connect, for rotating tokens)
form the `connection_init` payload. If `connection_ack` does not arrive
within `connectionAckTimeoutMs` (default 10s, 0 disables), the socket is
treated as dropped. Drops, failed connects, and ack timeouts reconnect with
exponential backoff (`initialReconnectDelayMs` × multiplier^attempt, capped
at `maxReconnectDelayMs`, ±`reconnectJitterRatio` jitter, default 0.2) up to
`maxReconnectAttempts` (default 5, 0 disables), re-subscribing all
still-active operations. The attempt counter resets only after a healthy
connection — acked and either alive for `minConnectionLifetimeMs` (default
10s) or having delivered an operation frame — so an ack-then-immediate-drop
loop exhausts attempts instead of reconnecting forever (loop5 L5-12).
Operation `error` frames throw `GraphQLWsException` for that operation only
and never reconnect; exhausted reconnects throw
`GraphQLWsConnectionException` (with `closeCode` when the peer sent one).

Close codes: built-in connectors complete the incoming flow exceptionally
with `WebSocketClosedException(code, reason)` on peer close. Codes in
`fatalCloseCodes` (default 4401 Unauthorized / 4403 Forbidden) never
reconnect — active operations fail immediately with
`GraphQLWsConnectionException(closeCode = …)`, so callers can route 4401
to re-authentication. Custom connectors must surface
`WebSocketClosedException` the same way to get this handling.

Keep-alive: after ack the client sends `ping` every
`keepAlivePingIntervalMs` (default 30s, 0 disables) and treats the socket
as dropped if no `pong` arrives within `pongTimeoutMs` (default 10s, 0
disables the check). Server `ping` is answered with `pong` (payload
echoed). `OkHttpRelayNetwork.create` forwards all of these options.
Connectors: `JdkWebSocketConnector` (JVM) and
`OkHttpWebSocketConnector` (`:relay-network-okhttp`, JVM and Android
variants).
