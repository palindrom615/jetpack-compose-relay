# Specification 14: `graphql-ws` WebSocket Subscription Client

## 1. Protocol (`graphql-transport-ws`)

Implements the standard GraphQL over WebSocket protocol:
1. Client connects and sends `{"type":"connection_init","payload":{...}}`.
2. Server responds with `{"type":"connection_ack"}`.
3. Client sends `{"id":"<opId>","type":"subscribe","payload":{"query":"...","operationName":"...","variables":{...}}}`.
4. Server streams `{"id":"<opId>","type":"next","payload":{"data":{...}}}` messages.
5. Client responds to `{"type":"ping"}` with `{"type":"pong"}`.
6. On `{"id":"<opId>","type":"complete"}` the Flow completes; on Flow cancellation the client sends `{"id":"<opId>","type":"complete"}`.

## 2. API (`commonMain`)

- `interface WebSocketSession`: `incoming: Flow<String>`, `suspend fun send(text: String)`, `suspend fun close()`
- `fun interface WebSocketConnector`: `suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession`
- `GraphQLWsSubscriptionClient(url, connector, connectionParams, headers).asSubscribeFunction(): SubscribeFunction`
