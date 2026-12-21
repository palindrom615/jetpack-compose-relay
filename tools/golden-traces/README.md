# Cross-language golden traces

This harness records semantic behavior from the official Meta
`relay-runtime` **21.0.1** and replays the same inputs through the Kotlin
runtime, diffing canonicalized outputs. It is the parity item **04c**
counterpart to the official `relay-compiler` fixtures in
`../relay-compiler-fixtures` (also 21.0.1): the Node generator executes the
real compiler artifacts in `../relay-compiler-fixtures/__generated__`, not
hand-written ASTs, and does not use React rendering.

## Regenerate

```bash
tools/golden-traces/regenerate.sh
# = cd tools/golden-traces && npm ci && node generate-traces.js
```

`package.json` pins `relay-runtime` to exactly `21.0.1`; `node_modules/` is
gitignored. Regeneration is deterministic: fixed scenario payloads/IDs,
`gcReleaseBufferSize: 0`, GC held except during explicit `gc` steps, sorted
object keys, and `client:local:<n>` mutation/subscription roots renumbered
per step (the counter is process-global in both runtimes; renumbering keeps
distinctness/creation order without process-history dependence).

## Trace format

Inputs live in `scenarios.json`. Each committed trace in `traces/<name>.json`
contains the scenario name/description, `relayRuntimeVersion`, artifact
provenance, and one entry per step:

```json
{
  "action": { "type": "execute", "artifact": "FixturesFeedQuery", "variables": {}, "payload": {} },
  "outputs": {
    "store": {},
    "snapshots": {},
    "notifications": [],
    "availability": null,
    "error": null,
    "result": null,
    "subscriptionEvents": null
  }
}
```

Per-step outputs are canonicalized semantic values only:

- `store`: normalized store dump (`__id`, `__typename`, scalar fields,
  `{__ref}` / `{__refs}` linked fields); deleted tombstone records dropped.
- `snapshots`: reader/fragment snapshot `data` + `isMissingData` for every
  subscribed fragment; `__fragmentOwner` dropped and `__fragments` reduced to
  sorted fragment names.
- `notifications`: sorted subscriber IDs notified during the step.
- `availability`: `available` / `missing` / `stale` status only (fetch time
  is a clock and is excluded).
- `error`: surfaced GraphQL error messages only. Delivery mechanism is
  canonicalized away: JS delivers query errors in the response and mutation
  errors via `onCompleted(response, errors)`, while this Kotlin runtime's
  item-01 policy publishes partial data and then throws
  `GraphQLResponseException`. That delivery difference is a documented
  deviation, not a trace divergence.
- `result`: operation reader snapshot (query result, mutation
  `onCompleted` response, or last subscription `onNext` response).
- `subscriptionEvents`: number of subscription payloads delivered.

Explicitly out of scope: React rendering, Suspense timing, object identity /
structural-sharing identity, and wall-clock timestamps.

## Scenarios

`query-basic`, `fragment-update`, `pagination-merge`,
`mutation-optimistic-rollback`, `subscription`, `local-update`, `gc-retain`,
`graphql-errors`, `include-skip`, `connection-handlers`,
`client-extension-resolver-inline`, and `client-edges` cover query
execution/availability, fragment updates/notifications, `@connection`
pagination merge/dedupe/refetch, optimistic mutation + rollback +
`@deleteRecord`, subscriptions, local updates, operation-level retain/GC,
GraphQL errors with partial data (including stored `__errors` for null
fields), `@include`/`@skip`, imperative connection handlers,
client-extension/resolver/`@inline` reads, and client edges (weak
`LocalProfile` model, strong `SavedFilter`, plural weak profiles, and
server edges fetched via the generated `ClientEdgeQuery_*` operations;
loop6 L6-1). For client edges the canonical store drops relay-runtime's
`__RELAY_RESOLVER__` memo records and `$r:<field>` resolver links on the
JS side and the equivalent Kotlin weak `$r:` refs, plus
`__clientEdgeTraversalPath` fragment-ref metadata; weak-model records
(`__relay_model_instance`) compare directly, while the Kotlin strong
record's inline model instance (kept in a resolver record by JS) is
dropped by the replay canonicalizer.

## Kotlin replay

`GoldenTraceReplayTest` (relay-runtime jvmTest) replays every scenario
through `RelayEnvironment` using fork-compiler `nodeJson` fixtures
(`relay-runtime/src/jvmTest/resources/node-json`) parsed by
`RelayArtifactJson` and diffs the same
canonicalized outputs. A divergence is a finding: fix it if small, otherwise
record it in `docs/parity-fix-loop.md` and mark item 04c partial rather than
canonicalizing the difference away.
