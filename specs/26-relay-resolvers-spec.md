# Specification 26: Relay Resolvers (`@relayResolver`)

## Purpose

Enables derived client-side GraphQL fields computed from normalized store records, with automatic reactive invalidation whenever any underlying fragment dependency record changes.

## Contract

- `ReaderSelection.RelayResolver(name: String, alias: String? = null, fragment: ReaderFragment? = null, resolverFunction: (Map<String, Any?>?) -> Any?)`
- When `RelayReader` encounters a `RelayResolver`:
  1. Reads `fragment` (if provided) starting at `record.id`, adding all read record IDs to `state.seenRecords`.
  2. Invokes `resolverFunction(fragmentData)` and writes the result to `target[responseKey]`.
  3. Because all dependency records are tracked in `seenRecords`, any `RelayStore` update to those records automatically recomputes the derived value and notifies subscribers.
