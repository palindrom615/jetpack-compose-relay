# Specification 23: v1.0 Public API Stability Boundary

## 1. Opt-In Annotation (`@RelayInternalApi`)

- `io.relaykotlin.runtime.RelayInternalApi` annotated with `@RequiresOptIn(level = RequiresOptIn.Level.ERROR)`.
- Clearly separates stable v1.0 application APIs from internal/compiler-facing runtime machinery, enabling future internal optimizations (e.g., structural sharing, incremental GC) without breaking callers.

## 2. `explicitApi` / binary-compatibility (`apiCheck`) decision

Decision (parity item 29): **not adopted yet**. Neither Kotlin
`explicitApi()` mode nor the binary-compatibility-validator (`apiCheck`)
is configured in any module build; the only API-boundary mechanism today
is the `@RelayInternalApi` opt-in annotation above. Rationale: the public
surface is still moving during the React Relay parity loop, and turning on
explicit-API mode would churn every declaration without a frozen 1.0
surface to protect. Revisit before a 1.0 release: enable `explicitApi()`
in published modules and add `apiCheck` with a committed `.api` dump.

## 3. Stable v1.0 Public API Surface

- **`relay-runtime`**:
  - `RelayEnvironment`, `FetchPolicy`, `RelayStore`, `RecordSource`, `RecordSourceProxy`, `RecordProxy`, `OperationDescriptor`, `OptimisticUpdate`, `Availability`, `Disposable`
  - `Network`, `FetchFunction`, `SubscribeFunction`, `StreamFetchFunction`, `GraphQLResponse`, `GraphQLError`, `IncrementalPayload`, `HttpGraphQLNetwork`, `HttpTransport`, `JdkHttpTransport`, `GraphQLWsSubscriptionClient`, `WebSocketConnector`, `WebSocketSession`, `JdkWebSocketConnector`, `QueryResponseCache`
  - `ConnectionHandler`, `MissingFieldHandler`, `NodeMissingFieldHandler`, `OperationTracker`, `RelayStorePersistence`, `FileRecordSourceStorage`, `readInlineData`
  - `FragmentRef`, `RelayQuery`, `RelayMutation`, `RelaySubscription`, `RelayFragment`, `RelayRefetchableFragment`, `RelayPaginationFragment`, `RelayResult`, `RequiredFieldMissingException`
- **`relay-compose`**:
  - `RelayEnvironmentProvider`, `useRelayEnvironment`, `useLazyLoadQuery`, `QueryResult`, `useFragment`, `usePluralFragment`, `usePaginationFragment`, `PaginationResult`, `useRefetchableFragment`, `loadQuery`, `PreloadedQuery`, `usePreloadedQuery`, `useMutation`, `MutationConfig`, `useSubscription`
