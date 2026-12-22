# Specification 28: `RelayMockEnvironment` & `MockPayloadGenerator`

## Purpose

Mirrors `relay-test-utils` (`createMockEnvironment` + `MockPayloadGenerator`) so developers can write `@Preview` Composables and unit/UI tests in a single line without hand-crafting `RecordSource` maps.

## API (`io.github.palindrom615.relay.runtime.testing`)

- `createMockEnvironment(): RelayMockEnvironment`
- `RelayMockEnvironment`: extends `RelayEnvironment` with `val mock: MockFunctions`
  - `mock.queueOperationResolver { params, vars -> ... }`
  - `mock.resolveMostRecentOperation { pending -> ... }`
  - `mock.rejectMostRecentOperation(throwable)`
  - `mock.getAllOperations(): List<PendingOperation>`
- `MockPayloadGenerator.generate(operation: NormalizationOperation, mockResolvers: Map<String, (String) -> Any?> = emptyMap()): GraphQLResponse`
