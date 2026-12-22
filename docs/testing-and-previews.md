# Testing, `@Preview` & Debugging

## `@Preview` & UI Tests with `RelayMockEnvironment`

```kotlin
val mockEnv = createMockEnvironment()
mockEnv.mock.queueOperationResolver { _, _ ->
    MockPayloadGenerator.generate(
        SampleFeedQuery.request.operation,
        mockResolvers = mapOf(
            "Post" to { field -> if (field == "title") "Preview Title" else null },
        ),
    )
}

RelayEnvironmentProvider(mockEnv) {
    FeedScreen()
}
```

The sample app has a ready-made `@Preview` (`FeedAppPreview`), pagination/
refetch and preloaded-query demos (`SampleDemos.kt`), and an executable
imperative demo (`main()` in `sample-app/src/jvmMain`, running
`runImperativeDemo` against a fake-network environment).

## Mock environment controls

`mockEnv.mock` mirrors relay-test-utils:

- Operations: `queueOperationResolver`, `getAllOperations()`,
  `getMostRecentOperation()`, `resolveMostRecentOperation { ... }`,
  `resolveOperation(op, payload)`, `rejectMostRecentOperation(error)`,
  `rejectOperation(op, error)`. Each `PendingOperation` (and
  `PendingSubscription`) exposes its `operation` AST, so
  `resolveMostRecentOperation { MockPayloadGenerator.generate(it.operation) }`
  works without capturing the request. Cancelling the awaiting coroutine
  removes the pending operation; mock state is thread-safe.
- Subscriptions: `queueSubscriptionResolver { params, vars -> flow }`,
  `getAllSubscriptions()`, `getMostRecentSubscription()`,
  `nextMostRecentSubscription(payload)`, `nextSubscription(sub, payload)`,
  `errorMostRecentSubscription(error)`, `completeMostRecentSubscription()`.
- `clear()` resets queued resolvers, cancels pending operations (awaiters
  get `CancellationException` instead of hanging — relay-test-utils drops
  them silently), and completes pending subscriptions.

`createMockEnvironment(store = ..., logger = ...)` accepts a custom store
and logger.

### Why there is no separate `relay-test-utils` artifact

The mock environment extends `RelayEnvironment`, so moving it to a
test-utils module while keeping the runtime-side API would create a
circular dependency (runtime → test-utils → runtime), and moving it
without re-exports would break the public API. It therefore stays in the
runtime artifact under the `io.github.palindrom615.relay.runtime.testing` package; the
package boundary is the separation.

## MockPayloadGenerator

- Mock resolvers are keyed by parent type; returning `null` means "use
  the default". Return `MockPayloadGenerator.Null` to mock a scalar or
  linked field as GraphQL `null`.
- `generate(operation, mockResolvers, pluralCount = 3)` controls how many
  items plural linked fields get (each with its own mock id).
- Mock ids are allocated atomically (safe under concurrent generation);
  `MockPayloadGenerator.resetIdCounter()` restores determinism in tests.

## Logger events

Pass a `RelayLogger` to `RelayEnvironment` (or the `relayEnvironment { }`
builder) to observe `QueryFetch` (query network fetch start; not cache
hits, mutations, or subscriptions), `StorePublish` (records changed by a
publish/commit batch), `OptimisticApply` / `OptimisticRevert` (mutation
optimistic layer applied / rolled back — successful server replacement is
not a revert), and `GcCompleted` (a GC sweep actually ran). A throwing
logger never breaks execution.

## Inspecting Normalized Store State

```kotlin
println(environment.store.dumpDebugString())
```
