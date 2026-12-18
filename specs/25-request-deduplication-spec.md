# Specification 25: In-Flight Request Deduplication

## Purpose

When multiple Composables or callers execute the same `OperationKind.QUERY` with identical variables concurrently, `RelayEnvironment.execute` coalesces them into a single in-flight network request.

## Contract

- Deduplication key: `StorageKey.format(request.params.id ?: request.params.name, variables)`
- Concurrent callers await the same `CompletableDeferred<GraphQLResponse>`.
- Only 1 `network.execute(...)` call is made and published to `RelayStore`.
- On completion or error, the in-flight entry is removed so subsequent executions hit the network normally.
