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
structural-sharing identity, and wall-clock timestamps. The invalidation
epoch counter (`__invalidated_at`) is likewise dropped from the store dump:
JS keeps the epoch on the record after republish while Kotlin clears the
mark; the semantic output, `check()` availability, is compared per step.
Snapshot/result lookups that throw (e.g. a root-level `@required` THROW)
record `{data: null, isMissingData: true, lookupError: true}`; the error
message text is implementation-specific and not compared.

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

## Pilot batch (2026-12-21): upstream-extracted scenarios

18 `pilot-*` scenarios extracted from upstream relay-runtime tests (each
scenario carries `upstream: {file, test}` metadata, copied into its trace):
GC/retention (`pilot-gc-double-retain`, `pilot-gc-subscription-not-root`,
`pilot-gc-during-optimistic`), optimistic publish/rollback
(`pilot-optimistic-network-error`, `pilot-optimistic-overlapping`,
`pilot-optimistic-delete-rollback`), connection merge
(`pilot-connection-insert-before-unknown`,
`pilot-connection-append-existing-dedupe`,
`pilot-connection-unknown-cursor-page`), missing/absent fields
(`pilot-absent-fields-preserve`, `pilot-missing-linked-record`,
`pilot-plural-null-entries`), and reader conditions
(`pilot-condition-missing-check`,
`pilot-type-refinement-typename-change`,
`pilot-required-bubbles-to-fragment`, `pilot-invalidation-stale`,
`pilot-client-fields-absent`,
`pilot-invalidation-unretained-check`). Step vocabulary gained `unsubscribe`,
`resolveMutation` with `networkError`, and `invalidateRecord` /
`invalidateStore` local-update ops. Scenarios whose Kotlin behavior
deliberately diverges carry a `knownDivergence` marker with reason and
allow-patterns: replay tolerates only those diffs and fails if the
divergence stops reproducing. See the pilot entry in
`docs/parity-fix-loop.md` for cost and the recorded divergences.

## Batch 2 (2026-12-21): next 30 upstream-extracted scenarios

30 `batch2-*` scenarios (60 total) in the pilot's recommended order:
connection (9: duplicate-node page, duplicate cursors, null cursors,
endCursor from pageInfo, pageInfo defaults, null server record, nested
User.posts pagination, insertEdgeAfter variants, deleteNode missing),
optimistic/publish-queue (8: updater-only revert, global/local
invalidation inside optimisticUpdater as no-op, dispose reverts, rebase
same value, rollback after updater commit, @deleteRecord success,
partial-data GraphQL errors), GC/retain (7: retain/release, partial
cleanup, re-retain after dispose, holdGC pause, release-buffer
eviction, deleted-record notify, retained connection pagination), and
check/invalidation (6: missing-then-available, global invalidation
before write, updater invalidation after payload, refetch missing,
other operation unaffected, global invalidation with missing data).
Vocabulary extensions (both generator and replay): `disposeMutation`,
`holdGC`/`releaseGCHold`, `optimisticUpdaterOps`/`updaterOps` on
`beginMutation` and mutation `execute` (optimisticResponse now
optional), and scenario-level `storeOptions.gcReleaseBufferSize`
(carried into the trace). The nested-connection scenario needed
`FixturesUserPostsQuery`/`FixturesUserPostsPaginationQuery` nodeJson
fixtures, extracted from the committed fork Kotlin artifacts like the
existing ones. Two real parity bugs were found and fixed TDD (see the
batch-2 entry in `docs/parity-fix-loop.md`); one scenario carries a
`knownDivergence` marker for the deliberate GC subscriber-rooting
deviation.
