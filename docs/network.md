# Network layer decisions

GraphQL-over-HTTP is implemented in `HttpGraphQLNetwork` (common code)
over a pluggable `HttpTransport` (`JdkHttpTransport`, Android
`AndroidHttpTransport`, OkHttp `OkHttpTransport` /
`OkHttpRelayNetwork.create`). Decisions from parity item 14:

## Dynamic auth headers

Pass `headerProvider: suspend () -> Map<String, String>` to
`HttpGraphQLNetwork.create` / `OkHttpRelayNetwork.create`. It is evaluated
on **every** request (fetch, incremental stream, batch, each retry) and
per WebSocket connect, merged over static `headers`. On HTTP 401 with a
provider present, the request retries **once** with freshly evaluated
headers. There is no other automatic retry/backoff.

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
sha256Hash first, one retry with query text on
`PersistedQueryNotFound`; `params.id` must be the SHA-256 of the text —
this client does not compute hashes).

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

`incrementalMultipart = true` (default in `OkHttpRelayNetwork`) sends
`Accept: multipart/mixed; deferSpec=20220824, application/json` on the
stream fetch and parses `@defer`/`@stream` chunks. The body is still
buffered whole before parsing (true streaming is parity item 23).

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
at `maxReconnectDelayMs`, no jitter) up to `maxReconnectAttempts` (default
5, 0 disables), re-subscribing all still-active operations; the counter
resets on ack. Operation `error` frames throw `GraphQLWsException` for that
operation only and never reconnect; exhausted reconnects throw
`GraphQLWsConnectionException`. Server `ping` is answered with `pong`
(payload echoed); there is no client keep-alive ping. `OkHttpRelayNetwork.create`
forwards these options. Connectors: `JdkWebSocketConnector` (JVM),
`OkHttpWebSocketConnector` (`relay-network-okhttp`, JVM artifact), and
`AndroidOkHttpWebSocketConnector` (`androidMain`, OkHttp dependency scoped
to `androidMain` only).
