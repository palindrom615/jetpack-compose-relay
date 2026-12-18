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

## Inspecting Normalized Store State

```kotlin
println(environment.store.dumpDebugString())
```
