# Specification 18: `JdkWebSocketConnector` (`jvmMain`)

## Purpose

Provides a zero-dependency JVM/Android `WebSocketConnector` implementation backed by `java.net.http.WebSocket`:
- Connects with `Sec-WebSocket-Protocol` (e.g. `graphql-transport-ws`) and custom headers.
- Reassembles multi-part text frames (`last == false` -> buffer -> emit when `last == true`) into `incoming: Flow<String>`.
- Implements `suspend fun send(text: String)` and `suspend fun close()`.
- Plugs directly into `GraphQLWsSubscriptionClient`.
