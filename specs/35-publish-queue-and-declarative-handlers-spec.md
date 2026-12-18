# Specification 35: `RelayPublishQueue` & Declarative Node/Edge Handlers

## 1. `RelayPublishQueue`

- Batches multiple `commitSource(RecordSource)` and `commitUpdate((RecordSourceProxy) -> Unit)` calls into a single `RelayStore` flush when `run()` is invoked.
- **Re-entrant safe**: if a subscriber callback triggers another `commitUpdate` + `run()`, the queue defers it until the active flush finishes and drains it in FIFO order without stack overflow.

## 2. Declarative Mutation Handlers

- `AppendNodeHandler` (`@appendNode`): creates an edge record from the returned node (`edgeTypeName`) and appends it to every connection ID in `connections`.
- `PrependNodeHandler` (`@prependNode`): creates an edge record from the returned node (`edgeTypeName`) and prepends it to every connection ID in `connections`.
- `DeleteEdgeHandler` (`@deleteEdge`): removes the node/edge ID from every connection ID in `connections`.
