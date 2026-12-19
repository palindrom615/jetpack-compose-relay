# Parity fix loop

Baseline: React Relay v21.0.1. Start commit: `5fb0c16`. Local branch: `fix/parity-loop`, pushed directly to remote `main` per user instruction (no PR).
Rule: one issue at a time, add/adjust tests, verify, check the box, commit. Push each item to remote `main` via GitHub connector snapshot.

## P0 correctness

- [x] 01 GraphQL `errors` policy across query/mutation/subscription/incremental, with tests
  - Decision: non-empty `errors` throw/terminate with `GraphQLResponseException(errors, data)`
    after partial data is published (updaters/handlers run, optimistic rolled back);
    subscription/incremental flows emit the partial chunk first, then terminate.
    Incremental entries carry their own `errors`, merged with top-level chunk errors.
- [x] 02 Reader `Condition` so `@include/@skip` fields survive reading
- [x] 03 Typed codegen fields for `@required/@catch/@client/@relay_resolver`
- [x] 04 Real relay-compiler JS/TS artifact fixtures; unknown selections fail fast instead of silent drop
  - Fixtures are hand-crafted to the relay-compiler artifact shape (shared `vN` IIFE vars,
    `.hash` stamp, Flow/TS wrappers, `params.cacheID`/`metadata`, all selection kinds incl.
    `TypeDiscriminator`/`abstractKey`/`handleArgs`); no real relay-compiler binary was
    available, so exact hash/cacheID computation, SignedSource tokens, and shared-variable
    factoring choices remain unverified against actual compiler output.
- [x] 05 Abstract inline fragment possible-types handling
  - Match precedence: concrete typename, then `abstractKey` discriminator value
    (`TypeDiscriminator` writes it during normalization), then AST-carried
    `possibleTypes`, then `PossibleTypesRegistry`; the `"Node"` hardcode is gone.
    Schema parser derives possible types from `implements` (transitive) and `union`;
    codegen emits them onto the AST, generates a `RelayPossibleTypes` registry object,
    and sealed `parseData` tries concrete branches before abstract possible-type branches.
- [x] 06 Declarative `@deleteRecord/@deleteEdge` end-to-end value delivery
  - Normalizer writes the ScalarHandle field value to the record and carries it on
    `HandleFieldPayload.fieldValue`; `handleArgs` (e.g. `connections`) are merged into
    handler args. Absent handle fields emit no payload (no stale-value firing).
    `ConnectionHandler.deleteNode` compares raw linked IDs so `@deleteEdge` still works
    after `@deleteRecord` deleted the node record. E2E test has no separate `id` selection.
- [ ] 07 Fetch policy semantics: default, `STORE_AND_NETWORK` cached-first, stale/invalidation
- [ ] 08 Pagination/refetch completeness: loadPrevious, refetch policy, errors, cancellation, non-hardcoded id
- [ ] 09 Mutation/subscription callbacks, cancellation, optimisticUpdater coverage, concurrent optimistic updates
- [ ] 10 Compose hook lifecycle: null fragment, missing data, variables/fetchKey changes, dispose, stale closures

## P1 completeness

- [ ] 11 Compiler/codegen hardening: typed variables, object/list literals, escaping, custom scalars, nullable enums, keyword fields, CLI
- [ ] 12 SDL schema parser: union/scalar/directive/implements, nested braces, block strings
- [ ] 13 Gradle plugin: Android source wiring, external compiler inputs, cache correctness, compiler execution tests
- [ ] 14 Network: dynamic auth, status/headers, GET/batch/upload/APQ decision, persisted-query shape
- [ ] 15 GraphQL-WS: connectionParams, reconnect, multiplexing, ack timeout, Android connector
- [ ] 16 Client extension/Relay Resolver parser+codegen+registration model; `@inline`; `useClientQuery`
- [ ] 17 `@live` / polling equivalent and entrypoint preload equivalent
- [ ] 18 GC/retention semantics: operation-level retain, dispose scheduling, subscriber/optimistic/in-flight protection
- [ ] 19 Integrate or remove OperationTracker/RelayPublishQueue/QueryResponseCache; fix cache clock
- [ ] 20 Thread safety and request dedup races; snapshot immutability
- [ ] 21 Mock environment/payload generator gaps; logger events; sample app executable demo
- [ ] 22 Persistence fidelity/versioning/atomic write; hydration snapshot API

## Performance

- [ ] 23 Incremental payload delta overlay instead of full-store copy; true streaming multipart
- [ ] 24 Optimistic overlay caching and targeted notification
- [ ] 25 JSON intermediate-tree removal; publish copy avoidance; reader storage-key shortcut
- [ ] 26 Pagination merge, plural parseData, duplicate lookup/recomposition hotspots
- [ ] 27 Benchmark suite (JVM JMH-style fixtures + Android benchmark plan/module) with recorded results

## Docs / hygiene

- [ ] 28 Correct overstated claims (100% compatible, zero-copy/O(1), thread-safe) and stale README/spec counts
- [ ] 29 Remove tracked `.kotlin/errors` logs, fix `.gitignore`, align specs with code/tests
- [ ] 30 Final full verification: compile all modules, run available tests, summarize remaining gaps honestly
