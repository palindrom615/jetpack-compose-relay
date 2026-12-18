# Specification 37: `:relay-network-okhttp` & Remaining `react-relay` Parity APIs

## 1. `:relay-network-okhttp` Module (JVM / Android)

- `OkHttpTransport(client: OkHttpClient)`: implements `HttpTransport` for GraphQL HTTP POST.
- `OkHttpWebSocketConnector(client: OkHttpClient)`: implements `WebSocketConnector` for `graphql-ws` subscriptions on Android & JVM.
- `OkHttpRelayNetwork.create(url, wsUrl, headers, client)`: 1-line factory creating a full `Network` with HTTP + `graphql-ws` WebSocket + `multipart/mixed` `@defer`/`@stream` incremental delivery support.

## 2. `react-relay` Parity APIs

- **`relay-runtime` Imperative APIs**:
  - `fetchQuery(environment, query, variables, fetchPolicy): TData`
  - `commitLocalUpdate(environment, updater)`
  - `commitMutation(environment, mutation, config): TData?`
  - `requestSubscription(environment, subscription, variables, updater): Flow<TData>`
- **`relay-compose` Hooks**:
  - `useQueryLoader(query)`: returns `QueryLoader<TData>` (`queryRef`, `loadQuery(variables, fetchPolicy)`, `disposeQuery()`) matching `react-relay`'s `useQueryLoader`.
