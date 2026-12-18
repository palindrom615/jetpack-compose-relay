# Specification 24: Structural Sharing (`recycleNodesInto`)

## Purpose

Mirrors Meta Relay's `recycleNodesInto`: when `RelayStore` computes an updated `Snapshot`, unchanged `Map` and `List` subtrees reuse the exact previous object references (`===`), minimizing Jetpack Compose recompositions.

## Contract

- `recycleNodesInto(prevData: Any?, nextData: Any?): Any?`
  - Identical primitives or references: returns `prevData`.
  - Both `List<*>`: recursively recycles elements; if size and every element reference (`===`) match `prevData`, returns `prevData`.
  - Both `Map<*, *>`: recursively recycles values; if keys and every value reference (`===`) match `prevData`, returns `prevData`.
  - Wired into `RelayStore.notifySubscribers` and `notifyAllSubscribers`.
