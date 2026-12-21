# Parity fix loop

Baseline: React Relay v21.0.1. Start commit: `5fb0c16`. Local branch: `fix/parity-loop`, pushed directly to remote `main` per user instruction (no PR).
Rule: one issue at a time, add/adjust tests, verify, check the box, commit. Push each item to remote `main` via GitHub connector snapshot.
Checkbox legend (item 30 audit): `[x]` implemented and verified by run tests/compiles; `[~]` implemented but verification partial in this VM (named unrun part in the item notes / final section) — not falsely checked.

## P0 correctness

- [x] 01 GraphQL `errors` policy across query/mutation/subscription/incremental, with tests
  - Decision: non-empty `errors` throw/terminate with `GraphQLResponseException(errors, data)`
    after partial data is published (updaters/handlers run, optimistic rolled back);
    subscription/incremental flows emit the partial chunk first, then terminate.
    Incremental entries carry their own `errors`, merged with top-level chunk errors.
- [x] 02 Reader `Condition` so `@include/@skip` fields survive reading
- [x] 03 Typed codegen fields for `@required/@catch/@client/@relay_resolver`
- [x] 04 Real relay-compiler JS/TS artifact fixtures; unknown selections fail fast instead of silent drop
  - Superseded by 04b: the original fixtures were hand-crafted imitations (no real
    compiler binary had been run); they have been replaced with actual official
    relay-compiler output. Fail-fast unknown selection/argument handling remains.
- [x] 04b Official relay-compiler reuse (user-requested; replaces item 04 fixtures)
  - Official Meta `relay-compiler` **21.0.1** pinned exactly in
    `tools/relay-compiler-fixtures` (`package.json` + `package-lock.json`,
    `node_modules/` gitignored). Inputs: `schema.graphql`, `relay.config.json`,
    `src/*.js` graphql documents covering query/fragment/mutation, `@connection`,
    `@refetchable`, `@arguments`/`@argumentDefinitions`, `@include`/`@skip`,
    `@required`, `@catch`, `@appendEdge`/`@deleteRecord`, `@relay(plural: true)`,
    inline fragments on interface/union. Committed `__generated__/*.graphql.js`
    (13 artifacts, including the subscription document) is unmodified compiler output; provenance:
    `tools/relay-compiler-fixtures/regenerate.sh` = `npm ci` +
    `./node_modules/.bin/relay-compiler` (re-run is byte-identical; also asserted
    through the runner in `RelayCompilerRunnerTest` when installed).
  - Pipeline: `RelayCompilerRunner` default command is the version-pinned
    `npx --yes relay-compiler@21.0.1`; `compileAndGenerate` is the primary path
    (timeout, captured output, exit-code/error surfacing, working-dir/config
    handling). Gradle plugin `runRelayCompiler` now defaults to true with
    `compilerCommand`/`compilerConfigFile`/`compilerWorkingDirectory`/
    `compilerTimeoutSeconds` properties; missing/empty artifacts fail loudly.
  - Real output exposed and fixed: `metadata.refetch.operation = require(...)`,
    refetch `metadata.connection` array with no `@connection` key (recovered from
    reader `__<key>_connection` field), `params.cacheID` now parsed/emitted,
    handle storage key is `__<key>_<handle>` (was `__<key>`), codegen `$`
    escaping in operation text, typed list scalar parsing, sealed `__typename`
    duplication, normalizer `__typename` intrinsic to records. Note: the real
    compiler emits no `TypeDiscriminator` for these documents (discriminator is
    a `__is<Interface>` ScalarField alias + `abstractKey` on InlineFragment).
  - E2E proof (`OfficialCompilerEndToEndTest`): artifacts -> adapter -> generated
    Kotlin compiles (K2JVMCompiler) -> runtime query/pagination/@appendEdge/
    @deleteRecord/interface-union-@skip-@required execution vs fake network.
  - What remains Kotlin-side and why (full table in `docs/relay-compiler.md`):
    artifact extraction/parsing (compiler emits JS modules, not a Kotlin AST),
    Kotlin code generation (compiler typegen targets JS/Flow/TS), and schema SDL
    parsing only for typed fields/enum/input/possible-types that artifacts do
    not carry. No GraphQL validation/transform reimplementation.
  - Verified: verify-compiler 34/34, verify-runtime 116/116,
    verify-compose-tests 7/7; Gradle plugin main+test sources compile-checked
    with kotlinc against Gradle 8.14.3 jars (TestKit run unavailable here).
- [x] 04c Cross-language golden-trace harness (official relay-runtime replay)
  - `tools/golden-traces` pins official `relay-runtime` **21.0.1** exactly
    (`package.json` + `package-lock.json`, `node_modules/` gitignored). The Node
    generator executes scripted scenarios against the real relay-compiler
    21.0.1 artifacts (no React rendering) and records committed JSON traces:
    inputs (operation + variables + payload sequence) and per-step
    canonicalized outputs (normalized store dump, reader/fragment snapshots,
    subscriber notification set, availability status, surfaced GraphQL error
    messages, operation result). Regeneration:
    `tools/golden-traces/regenerate.sh` = `npm ci` + `node generate-traces.js`
    (byte-identical on re-run). Deterministic IDs/clock: fixed payloads,
    `gcReleaseBufferSize: 0`, GC held outside explicit `gc` steps, sorted keys,
    `client:local:<n>` roots renumbered per step. React render/Suspense timing
    and object identity are explicitly out of scope; semantic outputs only.
  - Scenarios: `query-basic`, `fragment-update`, `pagination-merge`,
    `mutation-optimistic-rollback`, `subscription`, `local-update`,
    `gc-retain`, `graphql-errors`, `include-skip`, `connection-handlers`.
    `GoldenTraceReplayTest` replays the same inputs through the Kotlin runtime
    and diffs the same canonicalized outputs.
  - Divergences found by the harness and fixed: mutation/subscription payloads
    normalize under fresh `client:local:<n>` roots (not `client:root`);
    initial `client:root` record; `client:__type:<Type>` type-schema records
    for abstract inline fragments/`TypeDiscriminator`; reader `__typename`
    derived from record type, no injected `__typename` for inline fragments,
    missing fields omitted (JS `undefined`) instead of null; `@appendEdge`/
    `@prependEdge` clone the server edge into the client connection
    (`edges:<nextIndex>`, dedupe by node); operation-level availability check
    (exact operation variables, e.g. `feed(first: 5)` is missing after
    `feed(first: 2)`); operation-level retain/GC marking (unretained query and
    subscription records collected while a retained feed operation survives);
    stored `__errors` for null fields with GraphQL field errors (cleared when
    the field is republished non-null); sealed `parseData` dispatch falls back
    to branch-distinctive fields when `__typename` was not selected.
  - Known canonicalized difference: GraphQL error delivery. JS delivers query
    errors in the response and mutation errors via
    `onCompleted(response, errors)`; Kotlin item-01 policy publishes partial
    data then throws `GraphQLResponseException`. Traces compare surfaced
    messages and store/snapshot state, not delivery mechanism.
  - Verified: verify-runtime 116/116, verify-compiler 35/35 (including
    `GoldenTraceReplayTest` replaying all 10 traces with no divergences),
    verify-compose-tests 7/7. Gradle TestKit/Android not run in this
    environment.
- [x] 05 Abstract inline fragment possible-types handling
  - Match precedence: concrete typename, then `abstractKey` discriminator value
    (normalization writes it as a boolean on the `client:__type:<Type>`
    type-schema record, matching relay-runtime; see 04c), then AST-carried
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
- [x] 07 Fetch policy semantics: default, `STORE_AND_NETWORK` cached-first, stale/invalidation
  - `Availability.STALE` added: present-but-invalidated data is stale, not missing
    (missing still wins). `fetchQuery` default is now `STORE_OR_NETWORK`;
    `STORE_ONLY` serves stale, `STORE_OR_NETWORK` refetches stale (incl. Compose
    `useLazyLoadQuery`/`loadQuery`). New `fetchQueryFlow` gives relay-runtime's
    Observable shape: `STORE_AND_NETWORK` emits cached (even stale) first, then
    network, error terminates after cached emission; suspend `fetchQuery` with
    `STORE_AND_NETWORK` returns the fresh value only. `RelayStore.invalidateRecord(id)`
    and `RecordSourceProxy.invalidateStore()` (wired in commitUpdate/mutation
    updaters, no-op on detached/optimistic proxies) added; republish or local
    write clears staleness. Invalidation does not notify mounted queries.
- [x] 08 Pagination/refetch completeness: loadPrevious, refetch policy, errors, cancellation, non-hardcoded id
  - Logic extracted to runtime `PaginationController`/`RefetchController`
    (Compose hooks delegate): `loadNext`/`loadPrevious`/`refetch` take
    `onComplete` options and return a cancelling `Disposable`
    (dispose/supersede = silent cancel, no callback; refetch supersedes
    in-flight loads; concurrent same-direction load or no-page load is a
    no-op completing with null). Refetch honors fetchPolicy
    (default store-or-network; store-only missing reports via onComplete).
    ID variable derived from refetch operation argument definitions
    (`PaginationMetadata.idVariable` override), never injected for root
    fragments. `hasNext`/`hasPrevious`/cursors read from store records, so
    they work without a `pageInfo` fragment selection; missing pageInfo
    falls back to edge cursors. `isLoadingNext/Previous/isRefetching` are
    StateFlows; Compose `PaginationResult` gained additive
    `isRefetching` + `*WithCallback` variants, `useRefetchableFragmentState`
    added. ConnectionHandler no longer overwrites pageInfo fields with nulls.
- [x] 09 Mutation/subscription callbacks, cancellation, optimisticUpdater coverage, concurrent optimistic updates
  - Server payload now replaces the optimistic layer atomically
    (`publishReplacingOptimistic`): no intermediate revert observed by
    subscribers, incl. out-of-order concurrent completions (still-in-flight
    layers stay visible over newest base; nested increments compose).
    Server payloads normalize against the base source so optimistic values
    never leak into base/updater reads. Throwing optimisticUpdater sends
    nothing and cannot poison the store (validated before entering layer);
    throwing server updater publishes nothing and rolls back.
  - New `commitMutationDisposable`/`requestSubscriptionDisposable`
    (scope + onCompleted/onError/onNext + cancelling Disposable; dispose =
    rollback/stop, callbacks suppressed; subscription data-less payloads
    deliver onNext(null), errors payload terminates via onError).
    Compose `useMutationState`/`MutationResult.commitWithDisposable` added;
    `isInFlight` counts concurrent commits. Deviation: onCompleted carries
    no errors array (GraphQL errors go to onError per item 01).
- [x] 10 Compose (loop7 checkbox audit: resolved by loops 5-6 + CI green at 19c8176) hook lifecycle: null fragment, missing data, variables/fetchKey changes, dispose, stale closures
  - `useFragmentOrNull`/`usePluralFragmentOrNull`/
    `usePaginationFragmentOrNull`/`useRefetchableFragmentStateOrNull`:
    null ref -> null data (pagination/refetch inert, completing with null).
    Non-null hooks throw `MissingFragmentDataException` on missing/deleted
    data instead of parsing empty-map defaults. `useLazyLoadQuery`:
    variables change refetches per policy, fetchKey change forces refetch
    (except store-only), cancellation is not swallowed into Error, data
    becoming missing surfaces Error with cached data. `usePreloadedQuery`
    disposes on unmount (idempotent, disposed fetch is not an error) and
    validates query match. `useQueryLoader` gained argument defaults
    (`load()`/`load(variables)`/`loadQueryWithDefaults`) and latest-ref
    dispose on unmount. `useSubscription` uses rememberUpdatedState for
    callbacks (no stale closures, no resubscribe on callback change) and
    gained `onCompleted`.
  - Compose tests now run headlessly: `ComposeLifecycleTest` (7 tests) on
    the Compose runtime with a BroadcastFrameClock harness
    (`verify-compose-tests.sh` in .tools). Existing ui-test suites still
    not run: no compose ui-test jars available.

## P1 completeness

- [x] 11 Compiler/codegen hardening: typed variables, object/list literals, escaping, custom scalars, nullable enums, keyword fields, CLI
  - Fixtures extended (schema + `FixturesHardening.js`, regenerated with the
    official relay-compiler 21.0.1 via `regenerate.sh`; existing 13 artifacts
    byte-identical, 2 added = 15): keyword fields/aliases/enum values/input
    fields, nullable vs non-null enums, custom scalars, list/singular
    nullability, object/list/enum/string variable defaults with `$`/quotes,
    literal object/list/string field arguments.
  - Typed `Variables` data class + `toVariablesMap()` on generated
    operations (types extracted from the compiler-printed operation text,
    defaults from `argumentDefinitions`; enum/input/list wire conversion,
    `UNKNOWN__` -> null) and on fragments (types inferred from defaults —
    artifacts carry no fragment argument types; persisted queries without
    text fall back the same way). Input-object `toVariablesMap()` now
    converts enum/input/list fields instead of passing them raw.
  - Keyword identifiers backticked everywhere (fields, aliases, enum
    entries, input/variable names, operation/fragment/package names);
    string escaping covers control characters; Long literals keep their
    type (parser no longer degrades >32-bit ints to Double); empty
    list/map literals carry explicit type arguments; NaN/Infinity emit as
    `Double.NaN` etc.
  - Nullable enums parse to null (unknown values still `UNKNOWN__`, with
    collision-safe fallback naming); non-null custom scalars parse to
    non-null `Any` (error on null) instead of uncompilable `Any?`;
    schema list/singular nullability drives typed linked fields
    (`[Post!]!` -> `List<Child>`, `Post!` -> `Child`, null element/field
    is an error, `@required`/`@catch` still convert). Duplicate
    common/branch sealed properties deduped.
  - CLI: `RelayCompilerCli` (`application` main) with
    `--artifacts/--output/--package/--schema` and optional
    `--run-compiler` (+ working dir/config/command/timeout); exit
    0/2/1 for success/usage/failure.
  - Verified: verify-compiler 38/38 (3 new `CodegenHardeningTest` tests
    incl. K2JVMCompiler compile + reflective Variables/parseData checks
    and CLI exit codes). Custom-scalar Kotlin type mapping remains
    unmodeled (`Any`); see docs/relay-compiler.md.
- [x] 12 SDL schema parser: union/scalar/directive/implements, nested braces, block strings
  - Regex parser replaced with a tokenizer + recursive-descent parser for
    the Kotlin-side subset only (documented in `GraphQLSchemaParser`):
    field types, enum values, input fields + defaults, custom scalar
    names, `implements`/union possible types, directive definitions
    (name -> locations), root type names. No validation — that remains
    the official relay-compiler's job.
  - Correctly parses/skips: string + block-string descriptions (incl.
    fake definitions/braces/`#` inside), comments, directives on any
    definition/field/enum value/input field with nested object/list/
    string arguments, field argument definitions with nested-brace
    defaults, leading `&`/`|`, interface-implements-interface
    (transitive possible types), `extend` type/interface/enum/input/
    union/scalar/schema (merged), `schema` root blocks, SDL-keyword
    field names (`type`, `on`). Malformed SDL fails fast with
    line:column instead of silently producing wrong types.
  - Input SDL defaults now become Kotlin parameter defaults in
    generated input classes (fixture `PostFilter.limit = 10` no longer
    sends an explicit null). Field argument types are parsed but not
    retained (typed variables come from operation text); custom
    scalars are recorded in `GraphQLSchema.scalars` but still typed
    `Any`/`Any?` (no Kotlin scalar-mapping model).
  - Verified: verify-compiler 42/42 (4 new `SchemaParserTest` tests).
- [x] 13 Gradle (loop7 checkbox audit: resolved by loops 5-6 + CI green at 19c8176) plugin: Android source wiring, external compiler inputs, cache correctness, compiler execution tests
  - Cache correctness: compiler execution split into a cacheable
    `runRelayCompiler` task (inputs: command, config file, schema file,
    `relay.compilerInputs`; output: artifact directory) that
    `generateRelayKotlin` (artifacts + schema + package -> generated
    Kotlin, cacheable) depends on. Previously the single task declared
    the artifact directory — the compiler's own output — as its input,
    so document changes left it UP-TO-DATE and the compiler never
    re-ran. `compilerWorkingDirectory` remains `@Internal` (a path; its
    relevant contents are tracked via the inputs above).
    `relay.compilerInputs` convention: `relay.config.json`,
    `package.json`, `package-lock.json`, JS/TS/GraphQL under `src/`
    (artifact directory excluded, evaluated lazily); replace with
    `compilerInputs.setFrom(...)` for other layouts. Compiler producing
    no artifacts, and missing artifacts with the compiler disabled,
    fail with explicit guidance. Codegen cleans only the generated
    package directory, not the whole output directory.
  - Android source wiring: generated sources wired into KMP
    `commonMain`, Kotlin JVM `main`, and Kotlin Android `main`
    (reflection, no AGP/Kotlin-plugin compile dependency;
    `named().configure` so late-created source sets are handled), and
    generation depends-on ordering now matches every `compile*Kotlin*`
    task (Android `compileDebugKotlin` etc. previously missed).
    AGP variant-API registration (`addGeneratedSourceDirectory`) is not
    used; the kotlin-android `main` source set feeds all variants.
  - Compiler execution tests: 3 new TestKit tests (up-to-date until a
    document changes, then compiler re-runs; missing artifacts with
    compiler disabled fails; compiler producing no artifacts fails)
    alongside the existing fake-compiler primary-path test.
  - Verified: plugin main + test sources compile-checked with kotlinc
    against Gradle 8.14.3 jars. TestKit/Android builds NOT run: the
    Gradle daemon cannot start in this VM (`Could not receive a
    message from the daemon`, also with `--no-daemon`), so up-to-date
    and Android wiring behavior is asserted by the new tests but
    unexecuted here.
- [x] 14 Network (loop7 checkbox audit: resolved by loops 5-6 + CI green at 19c8176): dynamic auth, status/headers, GET/batch/upload/APQ decision, persisted-query shape
  - Decisions documented in `docs/network.md`. Dynamic auth:
    `headerProvider` evaluated per request/connect (HTTP + graphql-ws),
    merged over static headers, one 401 retry with fresh headers, no
    other automatic retry. Status/headers/extensions exposed on
    `GraphQLResponse` (`httpStatus`/`httpHeaders`/`extensions`);
    non-2xx GraphQL-errors bodies are delivered as responses (item-01
    policy), other non-2xx bodies throw `GraphQLHttpException`.
    Transport interface extended compatibly (`execute(HttpRequestData)`
    with status/headers; `post()`-only custom transports keep working
    with null status); JDK/Android/OkHttp transports report real
    status/headers and support GET + multipart.
  - Persisted-query shape: `PersistedQueryMode.DOC_ID_ONLY` is the new
    default (`doc_id` only when the compiler emitted an id; previously
    id+query were both sent); `ID_AND_QUERY` keeps the legacy shape;
    `APQ` sends `extensions.persistedQuery` sha256Hash first and
    retries once with query text on PersistedQueryNotFound (id must be
    the SHA-256; client does not hash).
  - GET opt-in for queries (percent-encoded params; mutations always
    POST). Batch opt-in (`batchWindowMs`/`maxBatchSize`): concurrent
    queries coalesce into one array POST, demultiplexed in order;
    mutations/uploads/GET never batched. Upload: `GraphQLUpload`
    anywhere in variables switches to GraphQL multipart
    operations/map/files. Incremental multipart stream moved into
    common `HttpGraphQLNetwork` (`incrementalMultipart`), reused by
    the OkHttp factory.
  - Verified: verify-runtime 123/123 (7 new `HttpNetworkHardeningTest`
    tests over a fake transport, no TCP); OkHttp module main+test and
    Android transport compile-checked against okhttp-4.12.0 jars.
    Local-HTTP-server tests remain excluded (VM TCP) / unrun.
- [x] 15 GraphQL-WS (loop7 checkbox audit: resolved by loops 5-6 + CI green at 19c8176): connectionParams, reconnect, multiplexing, ack timeout, Android connector
  - `GraphQLWsSubscriptionClient` rewritten as a multiplexing client: one
    lazily-opened socket for all concurrent subscriptions, closes when the
    last ends, collector cancellation sends client `complete` for that op
    only. `connectionParams` + per-(re)connect `connectionParamsProvider`
    form the `connection_init` payload. Ack timeout (default 10s, 0
    disables) and socket drops/failed connects reconnect with exponential
    backoff (1s x2^attempt capped 30s, no jitter; `maxReconnectAttempts`
    default 5 like graphql-ws, 0 disables; counter resets on ack) and
    resubscribe active ops under their original ids. Operation `error`
    frames throw `GraphQLWsException` (that op only, no reconnect);
    exhausted reconnects throw `GraphQLWsConnectionException`. Server
    `ping` -> `pong` echoing payload; no client keep-alive. Connection
    loop scope injectable (tests use `backgroundScope` virtual time);
    `close()` tears down permanently. `OkHttpRelayNetwork.create` forwards
    the new options; OkHttp connector send-failure now throws instead of
    silently dropping frames, peer close is echoed.
  - Android connector: `AndroidOkHttpWebSocketConnector` in `androidMain`
    (OkHttp dep scoped to `androidMain` in relay-runtime build; the
    relay-network-okhttp module is a JVM artifact and java.net.http does
    not exist on Android).
  - Verified: verify-runtime 128/128 (5 new multiplex/reconnect/ack-timeout/
    backoff-timing/error-terminal tests). OkHttp module + Android connector
    compile-checked with kotlinc against okhttp-4.12.0; no Android SDK /
    device / live-server run available here.
- [x] 16 Client extension/Relay Resolver parser+codegen+registration model; `@inline`; `useClientQuery`
  - Fixtures extended via official relay-compiler 21.0.1 (`clientSchema.graphql`
    + `schemaExtensions` config + `FixturesClient.js`: client fields
    `User.isSelected/draftNote`, `Query.localCounter`, Relay Resolver
    `@relayField User.greeting`/`@rootFragment`, `@inline` fragment;
    15 -> 20 artifacts, existing byte-identical). Parser now handles real
    shapes: reader `RelayResolver` (fragment spread name + `resolverModule`
    require-member access reduced to `FixturesClient.greeting`),
    normalization `RelayResolver` (root-fragment inline selections),
    `InlineDataFragment` artifact (name only), `InlineDataFragmentSpread`.
  - Registration model: `RelayResolverRegistry` (by parent type+field, or
    resolver-module string) on `RelayStore`/`RelayEnvironment`; unregistered
    resolver throws `MissingRelayResolverException` (no null stub). Dep arg
    is the root fragment's typed Data via generated
    `register<Field>Resolver` helpers (JS passes an opaque ref +
    readFragment; documented difference). Values computed at read, no
    live-resolver memo records; object/output return types typed `Any?`
    (client edges/weak models not modeled). See
    docs/client-extensions-and-resolvers.md.
  - Typed codegen: client-extension fields typed from client SDL merged
    into schema (`--client-schema` CLI / `clientSchemaFiles` runner+Gradle);
    resolver fields typed from `@relayField` docblock return types parsed by
    `RelayResolverDocblocks` (`--resolver-sources` / `resolverSourceFiles`;
    malformed docblocks fail fast). `@inline` definitions synthesized from
    spread sites when generating a directory; parent Data implements the
    inline Key without carrying fields (JS snapshot shape), `readInlineData`
    reads synchronously.
  - `useClientQuery` Compose hook + imperative `readClientQuery`: store-only,
    unwritten client fields null, missing server fields throw.
  - Golden traces: new `client-extension-resolver-inline` scenario (11 total)
    executed against official relay-runtime; resolver memo records
    canonicalized out of the store dump (semantic greeting value compared).
  - Verified: verify-runtime 134/134, verify-compiler 45/45 (incl. generated
    typed code compiles + client query executes), verify-compose-tests 8/8;
    Gradle plugin compile-checked against Gradle 8.14.3 jars (TestKit unrun).
- [x] 17 `@live` / polling equivalent and entrypoint preload equivalent
  - Verified against pinned relay-compiler 21.0.1: OSS compiler rejects
    `@live` and `@client_polling` as unknown directives (`@live_query`
    removed in v21), so these are runtime APIs with equivalent semantics,
    not document directives. `startPollingQuery` (interval refetch, error
    callback + continue, retain + dispose stops) and `startLiveQuery`
    (initial fetch + subscription-transport pushes published under the
    query root via new `RelayEnvironment.executeLiveQuery`; errors
    terminate). Compose `usePollingQuery`/`useLiveQuery` wrap
    `useLazyLoadQuery` with dispose-on-unmount.
  - Entrypoint: `RelayEntryPoint(getPreloadProps)` bundle +
    `preloadEntryPoint` -> `PreloadedEntryPoint` owning every preloaded
    query's retain; dispose is idempotent and disposes all queries.
    `PreloadedQuery`/`loadQuery` moved from relay-compose to runtime
    (compose keeps typealias + delegate) so preloading needs no Compose.
    Compose `useEntryPointLoader` (load/dispose, dispose previous on
    reload and active on unmount) + `EntryPointContainer` (render only;
    loader owns disposal). No JSResource/code-split module loading —
    lazy modules stay with app DI/navigation (documented).
  - Verified: verify-runtime 137/137 (polling interval/error/dispose,
    live push/dispose, entrypoint retain/GC/dispose), verify-compose
    compile OK, verify-compose-tests 9/9 (entrypoint loader e2e).
- [x] 18 GC/retention semantics: dispose scheduling, subscriber/optimistic/in-flight protection
  - Operation-level retain/GC marking landed with 04c (retained operations mark
    only normalization-selected records plus handler-created handle graphs;
    hand-built operations with no selections fall back to root-graph marking).
  - Dispose scheduling: `GcScheduler` fun-interface + `RelayStore(gcScheduler)`;
    last-retain dispose schedules GC (immediately when release buffer is 0,
    on buffer overflow otherwise; buffered operations stay marked until
    evicted). `holdGC()` defers scheduled runs until all holds release;
    `scheduleGC()` public, coalesced. Defaults stay manual-GC + buffer 0
    for determinism (relay-runtime defaults: immediate-async scheduler,
    buffer 10 — documented deviation). Recently-executed queries enter the
    release buffer when configured (temporary query roots).
  - Protection: active subscribers' seen records are marked (beyond
    relay-runtime, which relies on React-layer retain); GC defers while
    optimistic updates are active and runs when they drain (dispose or
    publish-replacing); `RelayEnvironment` retains operations in flight
    (query/mutation/incremental/subscription/live) for their duration.
  - Verified: verify-runtime 142/142 (5 new scheduling/buffer/subscriber/
    optimistic/in-flight tests), verify-compiler 45/45 (golden traces incl.
    gc-retain unchanged), verify-compose-tests 9/9.
- [x] 19 Integrate or remove OperationTracker/RelayPublishQueue/QueryResponseCache; fix cache clock
  - All three integrated (none removed). OperationTracker: environment registers
    every in-flight query/mutation/subscription/live/incremental operation
    against retained owners + itself, completes on finish/fail/cancel;
    reference-counted for dedup awaiters; thread-safe. Affected-owner
    detection is conservative (all retained owners).
  - RelayPublishQueue is now the store's publish path: `publish`/`commitUpdate`
    enqueue + drain immediately (single-work semantics unchanged, golden
    traces green); staging on `store.publishQueue` batches into one merge +
    one notification; same-thread re-entrant work defers until the batch's
    notifications finish; cross-thread run blocks so publish stays
    synchronous; a throwing work drops itself, re-queues the rest, still
    notifies applied works.
  - QueryResponseCache: default clock is the platform wall clock
    (`expect/actual currentTimeMillis`, JVM+Android `System.currentTimeMillis`;
    was a per-call counter making TTL inert); thread-safe LRU. Integrated as
    opt-in `RelayEnvironment(queryResponseCache = ...)` / builder
    `queryResponseCache(size, ttlMs)` — the network-layer-cache equivalent:
    fresh hits publish + return without network, error-free query responses
    stored, mutations/subscriptions/errors never cached.
  - Verified: verify-runtime 150/150 (8 new integration tests),
    verify-compiler 45/45 (golden traces; run from repo cwd or fixture
    lookup fails).
- [x] 20 Thread safety and request dedup races; snapshot immutability
  - Store: subscribe/unsubscribe, retain/dispose, holdGC, scheduleGC, gc,
    optimistic apply/dispose, check, invalidate, retained-snapshot reads all
    serialized on the store lock; subscriber callbacks fire outside the lock
    and may re-enter. Optimistic notifications collect under lock like
    publish. Tracker/cache/publish-queue/possible-types/resolver registries
    locked (possible-types copies on register and read).
  - Dedup: check-and-put on the in-flight map is atomic; the shared fetch
    runs in a detached supervisor scope inheriting the leader's dispatcher,
    so cancelling the leader or any follower never cancels the fetch for
    other awaiters (each cancels only its own await; if all cancel, the
    fetch still completes and publishes/caches).
  - Snapshot immutability: `getRecordSourceSnapshot`/`getBaseRecordSourceSnapshot`
    return deep copies (records, field maps, nested scalar containers,
    linked lists) — mutating a snapshot cannot leak into the store and
    later writes cannot mutate a snapshot. `Record.copyDeep` deepened
    accordingly; `paginationState` reads the live source under lock instead
    of copying. `generateUniqueClientID` counter is atomic.
  - Verified: verify-runtime 157/157 (4 new dedup/snapshot/registry tests +
    3 new multi-threaded stress tests: subscribe/retain/gc/optimistic/
    invalidate/check churn, 8000 unique client IDs, registry churn),
    verify-compiler 45/45 (golden traces green).
- [x] 21 Mock (loop7 checkbox audit: resolved by loops 5-6 + CI green at 19c8176) environment/payload generator gaps; logger events; sample app executable demo
  - Mock: getMostRecentOperation/resolveOperation/rejectOperation (reject
    most-recent already existed), subscription preview
    (queueSubscriptionResolver, getMostRecentSubscription,
    next/error/complete most-recent + per-subscription next), clear()
    (cancels pending ops instead of hanging awaiters — documented deviation
    from relay-test-utils), createMockEnvironment(store, logger).
    Test-utils separation: stays in runtime under `runtime.testing` package;
    a separate artifact would break the API or create a circular dependency
    (rationale in docs/testing-and-previews.md).
  - Payload generator: `MockPayloadGenerator.Null` sentinel mocks scalar or
    linked fields as GraphQL null (resolver null still means default),
    `pluralCount` for plural fields, atomic mock ids + `resetIdCounter()`.
  - Logger: all 5 kinds emitted — QueryFetch (query network fetch only),
    StorePublish (batch record count, incl. optimistic replacement),
    OptimisticApply/Revert (revert only on rollback, not server
    replacement), GcCompleted (actual sweep). Throwing logger guarded.
  - Sample: LikePostMutation.parseData fixed (was stub 0); @connection
    pagination fragment + refetch query, PaginatedFeedDemo (loadNext/
    refetch), PreloadedFeedDemo (useQueryLoader/usePreloadedQuery),
    @Preview FeedAppPreview via mock env (uiToolingPreview dep added),
    imperative demo (preloaded loadQuery/fetchQuery/commitMutation/
    commitLocalUpdate/connection) + jvmMain main() against a fake-network
    sample environment.
  - Verified: verify-runtime 162/162 (5 new mock/logger/generator tests),
    verify-compose compile OK, verify-compose-tests 9/9. Sample
    commonMain+jvmMain compile-checked with stubbed foundation/material3/
    Preview (real jars unavailable here; Gradle unrun) and main() executed:
    preloaded/fetchQuery/mutation likes=43/local update/connection page
    printed. New sample unit test (2 tests) compile+run manually the same
    way, 2/2; FeedAppTest ui-tests still unrun (no ui-test jars).
- [x] 22 Persistence fidelity/versioning/atomic write; hydration snapshot API
  - Versioned format v2 (`{"version":2,"records":{...}}`): every scalar
    type-tagged, numbers string-encoded — Int vs Long (>2^53), Float vs
    Double, Boolean/String/null and nested list/map (e.g. __errors)
    round-trip exactly. Custom scalars of unmodeled types restore as
    String (documented lossy case). Legacy unversioned v1 snapshots still
    load; unknown versions and malformed input fail fast with context.
  - Atomic write: FileRecordSourceStorage saves via temp file in the same
    directory + fsync + atomic rename (JVM Files.move ATOMIC_MOVE with
    fallback; Android POSIX renameTo since nio.file needs API 26 > minSdk
    24). Save now exports the base source only (optimistic layer excluded).
  - Hydration API: `store.exportSnapshot()` / `store.importSnapshot(json)`
    (replaces base, discards optimistic, imported records fresh,
    subscribers notified, failed import leaves store unchanged),
    `RelayStore.restoreSnapshot(json)` cold-start factory, and
    `environment.exportStoreSnapshot()/importStoreSnapshot(json)`.
  - Verified: verify-runtime 168/168 (5 new fidelity/versioning/hydration
    tests + atomic-save overwrite/no-temp-leftovers test),
    verify-compiler 45/45 (golden traces green), verify-compose compile
    OK, verify-compose-tests 9/9. Android source set (common+androidMain
    incl. storage) compile-checked with kotlinc against okhttp jars;
    no Android SDK/device run available.

## Performance

- [x] 23 Incremental (loop7 checkbox audit: resolved by loops 5-6 + CI green at 19c8176) payload delta overlay instead of full-store copy; true streaming multipart
  - `applyIncrementalPayload` no longer deep-copies the whole store per
    chunk: `RelayStore.applyBaseDelta` runs the chunk against an
    `OverlayRecordSource` over the live base under the store lock
    (copy-on-write only for target/parent + chunk records) and merges/
    notifies only the delta — O(chunk + path), not O(chunks x records).
    Counting-source test: 20 chunks on a 2,000-record store take zero
    whole-store `entries()` snapshots and <10 record lookups per chunk.
  - True streaming multipart: `MultipartIncrementalStreamParser` (common)
    is fed raw byte chunks and emits each part as soon as the following
    `--<boundary>` delimiter arrives, buffering only the current part;
    delimiters and multi-byte UTF-8 split across chunks are handled.
    `HttpTransport.executeStreaming` (new, default null = whole-body
    fallback) is implemented by OkHttp, JDK, and Android transports
    (headers first, 8 KiB body chunks, cancel/close closes the response;
    401 retry discards and re-requests). `HttpExecutor.executeStream`
    parses/emits incrementally for `multipart/mixed`, honors the
    Content-Type `boundary` parameter (previously ignored, default `-`
    only), and accumulates only plain-JSON/error single payloads.
  - Verified: verify-runtime 173/173 (5 new tests incl. gated streaming
    transport proving chunk 1 emits before the body completes, and
    byte-by-byte parser equivalence with whole-body parse). OkHttp
    module and Android source set compile-checked with kotlinc against
    okhttp-4.12.0; local-HTTP OkHttp/Android tests unrun (VM TCP).
- [x] 24 Optimistic overlay caching and targeted notification
  - The optimistic overlay is cached as a layered `OverlayRecordSource`
    chain: each updater runs exactly once when its layer is applied
    (candidate overlay becomes the cache; a throwing updater discards
    the candidate and never enters the stack), and reads reuse it.
    Precise invalidation: any base write (publish merge that actually
    mutates, local commit, GC sweep, hydration import) or layer
    apply/dispose/replace drops/rebuilds the cache once on next read,
    so updaters observe new base values without re-running per lookup.
  - Targeted notification: each layer records its delta record IDs.
    Apply notifies only subscribers of delta records whose visible
    value actually changed (read-only `proxy.get` touches excluded);
    dispose notifies the removed layer's delta plus later layers'
    deltas (they re-apply over the changed visible base);
    publish/commit replacing an optimistic layer includes those IDs
    too (previously optimistic-only records could miss the revert
    notification). Whole-store re-read remains only for hydration
    import.
  - Verified: verify-runtime 177/177 (4 new counting tests: updater
    call counts across 50 lookups/base-write/dispose, per-subscriber
    callback counts, later-layer dependent notification, throwing
    updater not re-applied).
- [x] 25 JSON intermediate-tree removal; publish copy avoidance; reader storage-key shortcut
  - JSON: `GraphQLResponse`/`IncrementalPayload` carry decoded `data` as
    raw JsonElement (`dataJson`/`itemsJson`, internal API); the Map form
    materializes lazily once on first `data` access (constructor/copy/
    component/equals semantics preserved). `RelayResponseNormalizer`
    consumes `JsonObject` directly via a payload-node abstraction shared
    with the Map path (only leaf scalars/custom-scalar subtrees convert);
    incremental chunks consume JsonElement the same way; batch and
    graphql-ws decoding no longer re-serialize parsed objects to text.
    The Map form still materializes where a caller explicitly wants it
    (updater argument, imperative `parseData(response.data)`, error
    exception payload).
  - Publish copy avoidance: normalization overlays the live base source
    under the store lock (`withBaseOverlay`, copy-on-write for touched
    records) instead of deep-copying a whole-store snapshot per payload;
    delta sources adopt overlay records without re-copying;
    `mergeLocked` compares incoming records directly and copies only
    changed field values — republishing an unchanged record copies
    nothing and preserves stored container identity (new/changed values
    remain defensively copied).
  - Reader storage-key shortcut: scalar/linked fields with a
    precomputed `storageKey` skip argument resolution entirely (args
    resolve lazily only for a missing-field handler); fragment/operation
    variable maps are not copied when no default needs filling. Same
    shortcut in the normalizer's linked fields.
  - Verified: verify-runtime 183/183 (6 new tests: Json/Map
    normalization equivalence, lazy materialization identity,
    zero whole-store `entries()` during query publish on a
    2,000-record store, unchanged-record container identity,
    counting-variables-map arg skipping, equality/copy), verify-compiler
    45/45 (golden traces green).
- [x] 26 Pagination merge, plural parseData, duplicate lookup/recomposition hotspots
  - Pagination merge at ID level: previous edges are read as raw IDs
    (`RecordProxy.getLinkedRecordIds`/`setLinkedRecordIds`,
    copy-on-write-free `childLinkedRecordId`/`childScalar`), so a page
    merge no longer materializes a proxy + delta copy per accumulated
    edge (was O(accumulated) copies per page). Server edges are still
    cloned with relay-runtime edge-index allocation (including for
    deduped edges, golden-trace verified); the merged ID list itself
    remains O(total edges) as the connection's new field value.
    `insertEdgeAfter`/`insertEdgeBefore`/`deleteNode` and declarative
    append/prepend presence checks are ID-level too. Pagination state
    reads no longer copy/filter the edge list or scan parent field keys
    on the exact-handle-key path.
  - Plural parseData: per-item parse cache keyed by record ID — one
    changed item re-parses only that item (counting test: 3 items,
    one update, 4 total parses).
  - Duplicate lookup/parse: `useFragment`/`usePluralFragment` read the
    snapshot once with the store change-version and subscribe to it
    when the store is unchanged since composition (re-lookup only on
    an intervening change); `useLazyLoadQuery` uses
    `store.checkAndLookup` (one traversal instead of check+lookup) and
    a shared parseData cache across initial render/subscription/
    post-fetch paths (fetched data parses exactly once, counting
    test); `usePreloadedQuery` shares the same cache. The
    subscription-effect fresh lookup in `useLazyLoadQuery` remains for
    correctness.
  - Verified: verify-runtime 185/185 (2 new delta-size tests: 100-edge
    forward merge delta <10 records with zero accumulated-edge copies;
    delete/insert likewise), verify-compose compile OK,
    verify-compose-tests 11/11 (2 new counting tests), verify-compiler
    45/45 (golden traces incl. pagination-merge/connection-handlers).
- [~] 27 Benchmark suite (JVM JMH-style fixtures + Android benchmark plan/module) with recorded results
  - JVM suite in `benchmarks/` (Gradle `:benchmarks:runBenchmarks` JavaExec
    task + `run-jvm.sh` kotlinc/JDK script): self-contained JMH-style
    harness (warmup, 25 samples, inner reps, p50/p95/min, ThreadMXBean
    allocation, GC deltas, blackhole checksum) because JMH/
    kotlinx-benchmark need Gradle/annotation processing and this
    environment cannot start a Gradle daemon, so they could not be run
    or verified here (dependency itself is fetchable; documented in
    `docs/benchmarks.md`). Fixtures: flat list 10/100/1k/10k, nested
    feed, argument-heavy (no storage keys), JSON decode+normalize,
    environment execute, fragment read small/large/argument-heavy,
    publish no-change/one-field/single-record, notify 1/1000 and
    100/1000, optimistic lookup + apply/dispose, connection merge
    existing 0/100/1k/10k x page 20/100, incremental chunk on 10k
    store, GC retained/unretained 10k.
  - Node comparison in `tools/benchmarks-node/` against official
    relay-runtime 21.0.1 (pinned; falls back to golden-traces
    node_modules) with identical payloads/AST shapes/counts, plus one
    Node-only official-artifact feed benchmark; incremental chunk has
    no Node counterpart (no public API). Recorded results, environment,
    exact commands, per-record/per-field normalization, and
    cross-platform caveats (runtime differences, commitPayload vs
    normalizer+publish API asymmetry, production NODE_ENV, allocation
    columns not comparable, shared-VM noise) in `benchmarks/results.md`
    + `docs/benchmarks.md`; raw JSON committed alongside. Headline
    medians (shared VM, Temurin 21 vs Node 24): normalize+publish flat
    1000 = 685 us Kotlin vs 5.20 ms Node (0.13x), flat 10000 = 8.10 ms
    vs 56.5 ms, JSON decode+normalize 1000 = 4.37 ms vs 6.27 ms
    (0.70x, decode-dominated), connection merge existing10000/page20 =
    1.09 ms vs 19.3 ms, notify 1/1000 = 3.4 us vs 2.9 us (within
    noise), GC retained 10k = 1.02 ms vs 2.54 ms. No parity claim
    beyond the recorded data.
  - Android: opt-in `android-benchmark` module (included only with
    `RELAY_ANDROID_BENCHMARK=1`) with microbenchmark (BenchmarkRule)
    and startup macrobenchmark (MacrobenchmarkRule, CompilationMode.
    Partial, StartupTimingMetric) skeletons + plan/README. Sources
    compile-checked with kotlinc against real androidx.benchmark
    1.4.1 AAR classes; Gradle build/device run NOT done (no Android
    SDK/device here, sample-app has no Android target yet, so
    targetProjectPath/TARGET_PACKAGE are placeholders).
  - Verified: full JVM + Node benchmark runs recorded; verify-runtime
    185/185, verify-compiler 45/45 (golden traces green),
    verify-compose-tests 11/11. Gradle benchmark task and Android
    module build unrun (Gradle daemon unavailable here).

## Docs / hygiene

- [x] 28 Correct overstated claims (100% compatible, zero-copy/O(1), thread-safe) and stale README/spec counts
  - README: parity framing vs React Relay v21.0.1 (not drop-in/100%), module
    table completed (`:relay-network-okhttp`, `:benchmarks`, opt-in
    `:android-benchmark`; 7 default modules), specs 36 -> 38 (00-37),
    performance section rewritten (sparse-delta not zero-copy, hash-indexed
    not O(1), store-lock scope; numbers only from benchmarks/results.md),
    new "Known deviations" section (GraphQL errors throw policy, GC
    defaults gcReleaseBufferSize=0/no queryCacheExpirationTime, @live as
    runtime API, resolver Any? object returns, custom scalars Any,
    sample JVM-only/Android not device-verified).
  - specs 00 (goal + module layout), 30 (renamed sparse-delta, O(1) removed),
    32 (concurrent-access scope), 33 (HttpURLConnection API 24+ wording);
    CHANGELOG Unreleased section + sample-app claim corrected to JVM tests.
    Remaining "zero-copy/O(1)/100%" mentions are explicit negations.
- [x] 29 Remove tracked `.kotlin/errors` logs, fix `.gitignore`, align specs with code/tests
  - Deleted tracked `.kotlin/errors/errors-1797585809050.log` (only tracked
    file under `.kotlin/`); `.gitignore` now covers `.kotlin/` and
    `**/node_modules/` (previously three per-tool node_modules entries).
  - Spec alignment: 04 test-plan rewritten to actual test classes (73
    *Test.kt files; aspirational names removed), 01 execute signature
    (suspend single-response, not Flow) + executeIncremental/LiveQuery +
    connection handle key `__<key>_connection` + STALE availability,
    17 persistence format v2 (typed scalars, legacy v1 read, atomic file
    write, hydration API), 22 invalidation = STALE not MISSING + opt-in
    QueryResponseCache, 29 logger StorePublish(recordCount) + emission
    rules, 16 publishing modules (incl. :relay-network-okhttp, vanniktech,
    release workflow; sample/benchmarks/android-benchmark excluded),
    36 R8 rules as shipped + kotlinx-serializer keep rules added to
    relay-runtime consumer-rules.pro (library has no @Serializable types),
    23 explicitApi/apiCheck decision documented (not adopted yet,
    @RelayInternalApi only, revisit pre-1.0). CONTRIBUTING module list.
- [x] 30 Final full verification: compile all modules, run available tests, summarize remaining gaps honestly
  - Final verification run (2026-12-19, this VM; kotlinc/JDK 21 harnesses,
    Gradle daemon cannot start here so `./gradlew check` was NOT run):
    - verify-runtime: runtime commonMain+jvmMain compile; JUnit
      **185/185 successful, 0 failed** (HttpGraphQLNetworkTest excluded by
      harness: local-socket test, VM TCP blocked).
    - verify-compose: relay-compose commonMain compile OK;
      verify-compose-tests: **11/11 successful, 0 failed**
      (ComposeLifecycleTest only; compose ui-test suites unrun, no jars).
    - verify-compiler (cwd=repo): compiler-adapter compile + tests
      **45/45 successful, 0 failed**, including golden-trace replay vs
      official relay-runtime 21.0.1 (RelayEndToEndIntegrationTest excluded
      by harness).
    - relay-network-okhttp: main + test compile OK; its single test
      (local HTTP server) **failed to run in this VM** — loopback TCP is
      intercepted/blocked (`ProtocolException: Unexpected status line:
      muse: Other TCP connections is turned off...`), an environment
      limit, not an assertion failure. Not counted as passing.
    - relay-gradle-plugin: main compile-checked against Gradle 8.14.3 jars
      OK (TestKit tests unrun — no Gradle daemon).
    - benchmarks: compile OK (recorded run in benchmarks/results.md, item 27).
    - sample-app: stub-compile OK (commonMain+jvmMain against /tmp stubs
      for foundation/material3/ui-tooling-preview, whose jars are absent
      here) and `main()` imperative demo executed successfully
      (preloaded query, STORE_ONLY fetchQuery, optimistic mutation
      likes=43, local update, connection page). FeedAppTest ui-tests unrun.
    - Regeneration byte-identical: official relay-compiler 21.0.1 re-run in
      tools/relay-compiler-fixtures (20 reader / 11 normalization / 20
      operation text) and `node generate-traces.js` in tools/golden-traces
      (11 traces) both left `git status` clean. (`npm ci` skipped: pinned
      node_modules already installed; binaries/versions verified.)
    - android-benchmark: not compiled/run here (no Android SDK/device);
      skeleton only, as recorded in item 27.
  - Checkbox audit: items 10, 13, 14, 15, 21, 23, 27 marked `[~]`
    (implemented, verification partial as noted); all other items `[x]`
    with run evidence in their notes. Item 04 remains `[x]` only as
    superseded by 04b (see its note).

## Final remaining gaps (honest summary, 2026-12-19)

Behavioral deviations from React Relay v21.0.1 (deliberate/platform):
- GraphQL `errors` throw `GraphQLResponseException` after partial-data
  publish instead of Relay-JS partial-data-with-errors delivery (item 01).
- GC defaults: `gcReleaseBufferSize = 0`, no `queryCacheExpirationTime`
  equivalent; `QueryResponseCache` opt-in only.
- `@live`/`@client_polling` are runtime APIs (`startLiveQuery`,
  `useLiveQuery`/`usePollingQuery`), not directives (OSS compiler rejects
  the directives); no JSResource/code-split module loading.
- Resolver/client-extension object returns surface as `Any?`; custom
  scalars map to `Any` without configured mappings (persistence of custom
  scalars is lossy `toString()`).
- Client edges / weak models not modeled; no per-scalar typed codecs.

Verification gaps (implemented but not proven here):
- `./gradlew check` / `publishToMavenLocal` / TestKit never run in this VM
  (Gradle daemon cannot start); CI is the first real Gradle run.
- Local-socket network tests unrun/blocked (HttpGraphQLNetworkTest,
  OkHttp single test, Android transport): VM TCP interception.
- Compose ui-test suites and sample FeedAppTest unrun (no ui-test jars);
  only headless lifecycle tests (11) ran.
- Android: library targets compile-checked only; no device/emulator run,
  sample-app has no Android target, android-benchmark is a skeleton with
  placeholder target package.
- Benchmarks are shared-VM numbers vs Node, not Android/ART or JMH-grade;
  no performance parity claim beyond benchmarks/results.md.
- `explicitApi()`/`apiCheck` not adopted (spec 23 decision); public API
  stability rests on `@RelayInternalApi` only until pre-1.0 revisit.

## Loop 2 (2026-12-19, base `79df0cc`)

Remaining-gaps follow-up. Work on `main`, commit per item, push to
remote `main`. CI status at loop start: **failing since `21f90f4`**
(items 04b/04c push); last green `533e055` (items 07-10).

- [x] L2-1 CI/Gradle: CI green again (external fixes `07f451a`..
      `cf2b103`: benchmarks Java 17 alignment, runtime api deps,
      compose waitUntil, Gradle 9 TestKit message, OkHttp short-chunk
      read); loop2 push `918e59a` failed, isolation fix `c09113b`
      green. Local Gradle: in-process launcher works, dependency
      resolution blocked by VM proxy/TLS interception; local Maven
      collection was wiped by a VM restart before completion, so CI
      is the Gradle proof. Enhanced workflow (annotations, reports,
      publish dry-run, API-dump diff) cannot be pushed through the
      GitHub App integration (no workflows permission) — needs a
      manual push.
- [x] L2-2 Compose ui-test + sample FeedAppTest run in CI `check`
      (green at `c09113b`); not run locally (no ui-test jars in VM).
- [x] L2-3 FakeTransportParityTest: in-process fake equivalents of
      the socket tests; real socket tests kept and run in CI.
- [x] L2-4 sample-app Android target + MainActivity
      (applicationId `io.relaykotlin.sample`, profileable manifest);
      android-benchmark `targetProjectPath = ":sample-app"`;
      Android variants compile in CI. Device/emulator run still
      pending (no device in VM).
- [x] L2-5 GraphQLErrorPolicy DELIVER option (THROW default),
      gcReleaseBufferSize default 10, queryCacheExpirationTimeMillis,
      scalar codecs (normalizer decode via codegen concreteType,
      persistence round-trip), weak linked records (GC does not mark,
      reads null). Typed resolver returns still `Any?`.
- [x] L2-6 explicitApi measured at 512 errors (runtime alone) —
      not adopted; `docs/api-surface.txt` dump pinned instead
      (CI diff step is in the unpushed workflow enhancement).
- [~] L2-7 Publish adopts internally-created delta records without
      copyDeep (isolation preserved for caller sources). JSON decode
      still tree-based; quick-mode shared-VM numbers too noisy to
      record (json-decode median 68.8ms vs min 15.1ms); streaming
      decode remains future work.
- [x] L2-8 This update. Local evidence: runtime 194/194, compiler
      45/45 before the isolation fix (golden replay mirrors JS
      gcReleaseBufferSize 0); CI `check` green at `c09113b`.

### Loop 2 remaining gaps

- Enhanced CI workflow file not pushed (integration lacks workflows
  permission); current CI is plain `./gradlew check`.
- Android device/emulator runs and macrobenchmark numbers pending.
- JSON streaming decode; typed resolver returns; `@live` directive
  and JSResource/code-split remain deviations.
- Local Gradle dependency resolution impossible in this VM
  (proxy/TLS interception); CI is the only full-build proof.

## Loop 3 (2026-12-19, base `d72ecbe`)

Autonomous loop on `main`, commit per item, push directly to remote `main` (no PR).
Official `relay-compiler@21.0.1` reuse is the default path; semantic changes verified via `tools/golden-traces` (`relay-runtime@21.0.1` replay).

- [x] L3-1 CI 강화 워크플로 적용: 실패 annotation (`mikepenz/action-junit-report@v5`), 테스트 리포트 업로드 (`actions/upload-artifact@v4`), `publishToMavenLocal` dry-run, `docs/api-surface.txt` diff 검사를 `.github/workflows/ci.yml`에 추가.
  - Verified: `./gradlew publishToMavenLocal --no-configuration-cache` (BUILD SUCCESSFUL, 123 tasks), `bash tools/api-dump.sh | diff -u docs/api-surface.txt -` (exit 0).
- [~] L3-2 Android 실기기/에뮬레이터 검증:
  - `:sample-app:installDebug` 빌드 및 로컬 `emulator-5554` (API 35, `cam-api35`) 설치·실행(`am start -W -n io.relaykotlin.sample/.MainActivity`, `Status: ok`) 확인.
  - `android-benchmark` 실실행 중 발견된 결함 2건 수정: (1) `com.android.test` 모듈 규격에 맞게 소스를 `src/androidTest/kotlin` → `src/main/kotlin`으로 이동(기존 `compileDebugKotlin NO-SOURCE`), (2) `experimentalProperties["android.experimental.self-instrumenting"] = true` 추가.
  - 로컬 에뮬레이터는 `adb`/`PropertyFetcher` 타임아웃 및 `BenchmarkRule` 권한 부여 실패로 완전한 micro/macrobenchmark 수치·recomposition/프레임 시간 측정 미완료 → `.github/workflows/android-emulator.yml` (API 34 x86_64 에뮬레이터 CI job) 추가.
- [x] L3-3 JSON 스트리밍 디코딩: `StreamingJsonNormalizer` + `FastJsonReader` (`relay-runtime` `commonMain`) 구현으로 kotlinx `JsonObject`/`JsonArray`/`JsonPrimitive` 트리 디코딩을 우회해 정규화기에 직접 스트리밍.
  - Verified: `./gradlew :relay-runtime:jvmTest --tests "*StreamingJsonNormalizerTest*"` PASS (트리 디코딩 정규화 결과와 레코드 단위 100% 일치 확인), `docs/api-surface.txt` 갱신.
  - Benchmark (`./gradlew :benchmarks:runBenchmarks --args="--filter=json-(decode|stream)"`, Mac OS X aarch64 OpenJDK 27, 25x10):
    - Before (`json-decode-normalize-publish-1000`): median **2.546 ms/op** (p95 3.857 ms, min 2.014 ms), alloc **5.02 MiB/op**, GC 4/5
    - After (`json-stream-normalize-publish-1000`): median **1.447 ms/op** (p95 2.063 ms, min 1.119 ms), alloc **3.17 MiB/op**, GC 2/2 (**1.76x faster**, **-36.9% allocation**)
- [x] L3-4 Typed resolver 반환: `KotlinCodeGenerator`를 확장해 Relay Resolver/client extension의 GraphQL 객체 반환(단일/리스트)을 `Any?` 대신 `<Type>_ResolverData` 생성 데이터 클래스(`fromMap` 파서 포함)로 생성하고, `register<Field>Resolver` 등록 헬퍼 반환 타입과 `parseData` 파싱(타입드 인스턴스 직접 통과 또는 `Map` → `fromMap` 변환)을 연결.
  - Verified: `./gradlew :relay-compiler-adapter:test --no-configuration-cache` BUILD SUCCESSFUL (`TypedResolverReturnTest` + 기존 45개 테스트 및 `GoldenTraceReplayTest` 전체 통과).
- [x] L3-5 `@live`/`@client_polling` 디렉티브와 JSResource/code-split 편차:
  - OSS `relay-compiler@21.0.1` 거부 사유 및 JSResource/code-split 우회 설계를 `docs/live-polling-and-entrypoints.md`에 문서화.
  - 디렉티브 형태 API (`QueryDirective.Live` / `QueryDirective.ClientPolling`, `RelayQuery.withLive()` / `RelayQuery.withClientPolling(intervalMs)`, `startDirectedQuery`) 및 `LazyEntryPointResource<T>`를 `relay-runtime`에 추가.
  - Verified: `./gradlew :relay-runtime:jvmTest --tests "*DirectedQueryTest*" --no-configuration-cache` PASS, `docs/api-surface.txt` 갱신.
- [x] L3-6 `explicitApi()` 도입 및 `apiCheck` CI 연결:
  - 모듈별 단계 적용: `relay-network-okhttp`, `relay-gradle-plugin`, `relay-compose` (3/5 공개 모듈)에 `explicitApi()` strict mode 적용 완료(visibility/반환 타입 명시 일괄 처리). 남은 `relay-runtime`과 `relay-compiler-adapter`는 L4-6에서 완료(5/5).
  - `org.jetbrains.kotlinx.binary-compatibility-validator` 0.17.0 도입, 전체 5개 공개 모듈 `.api` 파일 생성(`apiDump`) 및 `.github/workflows/ci.yml`에 `./gradlew apiCheck --no-configuration-cache` 연결. (`relay-runtime`/`relay-compose` JVM 타깃 17 고정으로 ASM 버전 호환성 해결.)
  - Verified: `./gradlew apiDump --no-configuration-cache && ./gradlew apiCheck --no-configuration-cache` BUILD SUCCESSFUL, `docs/api-surface.txt` 갱신.
- [x] L3-7 벤치마크 재측정: 전용 하드웨어(Mac OS X aarch64, 10코어, OpenJDK 27 vs Node v24.22.1 `relay-runtime@21.0.1` `NODE_ENV=production`)에서 JVM/Node 전체 벤치마크 재실행 및 `benchmarks/results.md`, `benchmarks/jvm-results.json`, `benchmarks/node-results.json` 갱신(공유 VM 수치 폐기).
  - 주요 중앙값: `normalize-publish-flat-1000` 561.61 us vs 3.577 ms (0.16x), `json-decode-normalize-publish-1000` 2.687 ms vs 2.863 ms (0.94x) / `json-stream-normalize-publish-1000` 2.134 ms (alloc 3.19 MiB vs 5.02 MiB), `connection-merge-existing10000-page20` 1.831 ms vs 12.877 ms (0.14x), `gc-retained-10000` 469.32 us vs 1.058 ms (0.44x).
- [x] L3-8 릴리스 준비:
  - `README.md` 버전/릴리스 정책(SemVer, 0.x `apiCheck` + `explicitApi()` 단계 적용, Maven Central `CENTRAL_PORTAL` 배포) 추가 및 패리티 주장·Known deviations·성능 수치를 Loop 2/3 실제 구현 상태와 재대조하여 갱신.
  - `CHANGELOG.md` `[Unreleased]` 섹션에 Loop 2/3 변경사항 전체 반영.
  - Verified: `./gradlew check apiCheck publishToMavenLocal --no-configuration-cache && bash tools/api-dump.sh | diff -u docs/api-surface.txt -` BUILD SUCCESSFUL (313 tasks, exit 0).


## Loop 4 — Loop 3 review findings (all)

- [x] L4-1 StreamingJsonNormalizer semantics: TypeDiscriminator/RelayResolver, ClientExtension client-only rule, InlineFragment abstractKey, argumentDefinitions defaults, LinkedHandle payload, envelope errors/incremental/hasNext/extensions, peekIdentity __typename priority + escaped keys, malformed JSON validation + depth limit, missing-field alignment, handlePayloads reset; differential tests vs RelayResponseNormalizer
  - `StreamingJsonNormalizer` now returns `StreamingNormalizationResult` (records + handle payloads + `errors`/`incremental`/`hasNext`/`extensions`/`hasData`, mirroring `GraphQLJsonCodec.decodeResponse`); duplicate envelope `"data"` key rejected, other duplicate keys last-wins. `RelayResponseNormalizer` LinkedHandle/handle-payload reset aligned to the same payload-derived semantics (absent handle field emits no payload; fieldValue never stale).
  - Strict `FastJsonReader`: exact literals, strict number grammar (Int/Double conversion matching `intOrNull ?: doubleOrNull`, incl. `1e2` -> Int 100), raw control chars/invalid or truncated `\u` escapes rejected, trailing garbage/commas rejected, container depth limit 512 — including skipped unselected subtrees.
  - Verified: manual kotlinc harness (`verify-runtime.sh`, excludes `HttpGraphQLNetworkTest`) 210/210 tests pass, incl. 13 new differential tests in `StreamingJsonNormalizerTest` (connection/handle variants, discriminator, resolver dependency, client extension, envelope, malformed JSON, escaped keys, default variables, missing fields, abstract inline fragments, instance reuse). `docs/api-surface.txt` regenerated; relay-runtime `.api` dumps hand-updated for the new result type (apiCheck itself not run in the harness).
- [x] L4-2 Wire StreamingJsonNormalizer into production RelayEnvironment/JSON path (flag/fallback if prudent) with error policy + incremental intact
  - Raw response text is carried undecoded as `GraphQLResponse.rawJson` (`@RelayInternalApi`) from every built-in text path: HTTP fetch/GET/upload/APQ, batched responses (raw element slices), `multipart/mixed` incremental chunks, and graphql-ws `next` payloads (raw frame slice; frame envelope scanned, no tree). `RelayEnvironment.normalizeToDelta` streams it via `StreamingJsonNormalizer` by default and primes the response envelope from the normalization result, so error policy (THROW/DELIVER), incremental merge, handlers/updaters, optimistic replace/rollback, subscription/live payloads, query-response cache, and in-flight dedup never rescan the text. Envelope fields and the `data` Map materialize lazily on first read outside the environment (APQ detection, non-2xx errors delivery — forced inside `runCatching` so malformed error bodies still become `GraphQLHttpException`).
  - Flag/fallback: `RelayEnvironment(useStreamingJsonNormalization = false)` (+ `relayEnvironment { }` builder property) routes raw text through the pre-L4-2 kotlinx tree decoder (exception type, duplicate-key last-wins). Already-decoded Map/JsonElement payloads (custom networks, mocks, `decodeResponse(JsonObject)`, mutation `optimisticResponse`) keep the Map/tree normalizer regardless of the flag.
  - Strictness on the streaming path (documented in README deviations + `docs/network.md`): malformed JSON -> `IllegalArgumentException` with position, duplicate top-level `"data"` rejected, nesting > 512 rejected, validation deferred to normalization/first envelope-or-data read. Perf note recorded: per-object top-level peek means subtrees are scanned roughly twice in exchange for no intermediate tree; recorded allocation numbers predate the wiring and measure the normalizer directly.
  - Verified: verify-runtime 223/223 (13 new `StreamingProductionPathTest` integration tests over fake HTTP transport with raw JSON: query+cache, duplicate-`data` streaming-vs-fallback proof, malformed exception types, THROW/DELIVER/no-data errors, non-2xx semantics, APQ retry, multipart defer merge, same-chunk incremental errors, connection pagination merge/dedupe, mutation optimistic replace+updater+rollback, graphql-ws subscription partial-error termination, batch demux, Map/JsonElement paths, lazy envelope equality vs tree), verify-compiler 46/46 (incl. golden-trace replay; run from repo dir — fixtures are cwd-relative), benchmarks main sources compile-checked with kotlinc. `docs/api-surface.txt` regenerated; relay-runtime `.api` dumps hand-updated (apiCheck not run in harness).
- [x] L4-3 Typed ResolverData: cross-artifact dedup/namespacing, nested-list parseData, selected-field/nested/interface limits improved or documented, codegen compile tests
  - ResolverData classes are namespaced per artifact (`<Artifact>_<Type>_ResolverData`, transitive nested types included, emitted once per artifact via closure collection in `KotlinCodeGenerator.collectResolverDataClasses`); registration helper return type, `Data` property, and `parseData` all resolve to the same class, so two same-package artifacts returning the same GraphQL type compile together (types are not identical across artifacts, same as fragment `Data`).
  - `parseData`/`fromMap` conversion is recursive (`emitResolverParseExpr`): single/list/nested-list (`[[Badge]]`, `[[Badge!]!]!`) with per-level nullability, typed-instance pass-through and `Map` → `fromMap` at every level, null in a non-null position is an error; `@required` nullability applies only at the outermost level.
  - Nested object fields typed recursively incl. recursive types (visited-set cycle guard, self-reference by name); interface returns expose `__typename` + common interface fields only; union returns (and all-required-argument types) expose `__typename` (abstract only) + retained raw map; fields declaring a required argument are excluded (`GraphQLSchema.fieldsWithRequiredArguments`, parsed from SDL; optional/defaulted-argument fields kept). Remaining documented limits (`docs/client-extensions-and-resolvers.md`): no sub-selection in the artifact, so ResolverData exposes all schema fields (merged over inherited interface fields), not only selected ones; concrete-only interface fields are not modeled and extra map keys are dropped by `fromMap`.
  - Verified: verify-compiler 49/49 (46 before + 3 new `TypedResolverReturnTest` kotlinc compile+runtime tests: cross-fragment same-package dedup, nested-list/null/Map conversion, nested/recursive/interface/union/required-argument; incl. golden-trace replay). Runtime untouched. `relay-compiler-adapter.api` hand-updated for `fieldsWithRequiredArguments`; `docs/api-surface.txt` regeneration is a no-op diff; apiCheck not run in harness.
- [x] L4-4 Directed query polling initial fetch + fetchPolicy; LazyEntryPointResource in-flight coalescing; DirectedRelayQuery data class
  - Polling aligned with live: `startPollingQuery` gained `fetchPolicy` (before `onError`, trailing-lambda callers unaffected) and does an initial fetch honoring it (shared `shouldFetchInitially`), then interval refetches; initial/poll failures report to `onError` and polling continues. `startDirectedQuery`'s polling branch passes its `fetchPolicy` through (was ignored, no initial fetch). Compose `usePollingQuery` passes `STORE_ONLY` (mirroring `useLiveQuery`) since `useLazyLoadQuery` owns its initial fetch — no double fetch.
  - `LazyEntryPointResource.load()` coalesces concurrent callers onto one mutex-guarded in-flight `CompletableDeferred`; the shared load runs in a detached supervisor scope inheriting the first caller's dispatcher (same pattern as `RelayEnvironment.execute` dedup), so cancelling one caller only cancels its await and even all-caller cancellation still completes + caches. Failures clear the in-flight slot before completing exceptionally, so awaiters see the failure and the next `load()` retries (failure never cached). Connected to entrypoints without breaking API: `RelayEntryPoint` gained optional `rootResource` (declared before `getPreloadProps` so trailing-lambda construction still compiles), `preloadEntryPoint` kicks its load off in parallel with the queries (kickoff failure not thrown there; surfaces/retryable on next `load()`), `PreloadedEntryPoint.rootResource` exposes it, dispose does not cancel the shared root load; Compose `useEntryPointLoader` inherits this via `preloadEntryPoint`, `EntryPointContainer` docs updated.
  - `DirectedRelayQuery` is a `data class` (equals/hashCode by query identity + directive value) with directive-replacing `withLive()`/`withClientPolling(intervalMs)` composition (last wins, documented).
  - Verified: verify-runtime 234/234 (223 before + 11 new `DirectedQueryTest`: data-class/redirect, directed polling initial+poll+dispose, fetchPolicy matrix STORE_ONLY/STORE_OR_NETWORK-cached/NETWORK_ONLY/STORE_AND_NETWORK, initial-failure-continues, directed live dispatch, concurrent coalescing loader-once, failure-then-retry, one-caller cancellation, sole-caller cancellation still caches, preload root parallel load, preload root failure retry; existing polling test updated for initial fetch). Compose touched: verify-compose compile OK + verify-compose-tests 11/11. `docs/api-surface.txt` regenerated, relay-runtime jvm/android `.api` dumps hand-updated (apiCheck not run in harness), `docs/live-polling-and-entrypoints.md` + CHANGELOG updated.
- [x] L4-5 CI/docs lows: emulator trigger paths + launch assert + permissions/concurrency, ci.yml '!cancelled()' steps, api-surface line numbers stripped, benchmark caveats restored + slower items mentioned, stale shared-VM raw files removed, CHANGELOG -36.5%, android-benchmark stale comment
  - `android-emulator.yml`: push paths += `relay-runtime/**`, `relay-compiler-adapter/**`, root `build.gradle.kts`/`settings.gradle.kts`; `permissions: contents: read` + per-ref concurrency (cancel-in-progress); launch now asserts `Status: ok` from `am start -W` output and `pidof io.relaykotlin.sample` alive after 2s, failing the script otherwise (previously a startup crash still passed). Follow-up fix: reactivecircus/android-emulator-runner runs each script line in a separate `sh -c`, so the launch assertion, `pidof` check, and benchmark command were collapsed onto single lines (a variable set on one line and a trailing `\` continuation did not survive), and `check-api-order.py` now runs in ci.yml's API surface step.
  - `ci.yml`: `publishToMavenLocal` / `apiCheck` / api-surface diff steps get `if: '!cancelled()'` (loop4 review suggestion, replacing the originally recorded `always()`) so they run (and report) even when `check` fails, but not on cancelled runs, matching the README "verified on every CI build" claim; a failed `check` still fails the job.
  - `tools/api-dump.sh` drops `grep -n` line numbers; `docs/api-surface.txt` regenerated (verified: old file with `:\d+:` stripped is byte-identical to new; `bash tools/api-dump.sh | diff -u docs/api-surface.txt -` clean).
  - `benchmarks/results.md`: caveats section restored (10/8 warmup + 25/21 samples, API-shape asymmetry incl. production-vs-always-on checks, allocation incomparability, single run/no fork isolation, JDK 27 non-LTS vs CI JDK 21) and slower Kotlin items called out in prose: `connection-merge-existing0-page20` 1.87x (46.63 vs 24.96 us) and `notify-1-of-1000-subscribers` 1.23x (1.19 us vs 970 ns), both rechecked against `jvm-results.json`/`node-results.json` medians.
  - Stale shared-VM raw files `benchmarks/results-jvm.json` + `results-node.json` removed (`git rm`); pointers fixed to `jvm-results.json`/`node-results.json` in `docs/benchmarks.md`, `benchmarks/README.md`, `tools/benchmarks-node/README.md` (grep: no stale names left).
  - CHANGELOG allocation -36.9% -> -36.5% (3.19 vs 5.02 MiB recorded run). The L3-3 checklist entry keeps -36.9%: that was its own run (5.02 -> 3.17 MiB), arithmetically correct there.
  - `android-benchmark/build.gradle.kts` header comment updated from "NOT built or run / remaining wiring" to current state (sample-app target + profileable + targetProjectPath wired, local emulator install/launch verified, emulator CI job, no recorded numbers yet).
  - Verified: all three workflow files parse as YAML (python yaml); api-dump diff clean.
  - **Workflow part (loop4 review correction, updated)**: at review time the `.github/workflows/{ci,android-emulator}.yml` edits were not on remote `main` (pushing `.github/workflows/*` 403s with the current GitHub App permissions, confirmed). They were then applied manually and landed as `824b45c` (the `always()` version). The `if: '!cancelled()'` refinement for the 3 ci.yml steps and the follow-up single-line emulator script fix are applied in the next CI fix commit.
- [x] L4-6 explicitApi on relay-runtime + relay-compiler-adapter (staged automated fixes) or exact blocker recorded; apiCheck stays green
  - `explicitApi()` added to `relay-runtime/build.gradle.kts` (mirroring `relay-compose`) and `relay-compiler-adapter/build.gradle.kts` (mirroring `relay-network-okhttp`/`relay-gradle-plugin`); all 5 published modules now enforce strict mode. Fixes were scripted from `-Xexplicit-api=strict` compiler errors (insert explicit `public` at the flagged declaration; `: String` on 7 handler-name `const val`s) -- implicit visibility was `public` in every flagged case (incl. `expect`/`actual` pairs `StoreLock`/`currentTimeMillis`/`currentThreadToken`, already `public` in the `.api` dumps), so semantics and public surface are unchanged: `relay-runtime/api/{jvm,android}` and `relay-compiler-adapter/api` dumps untouched, `docs/api-surface.txt` regenerated (141 lines, `public ` prefix only, same 180 declarations).
  - Error counts (kotlinc 2.1.20 `-Xexplicit-api=strict`): before -- relay-runtime 539 unique (commonMain 521 incl. 7 return-type, jvmMain 9, androidMain 9), relay-compiler-adapter 41, total 580; after -- 0 in all three compilations (runtime common+jvm, runtime common+android with okhttp on classpath, compiler-adapter against the rebuilt runtime). Test compilations need no changes (explicitApi does not apply to them, as in the 3 already-migrated modules).
  - Verified: verify-runtime 234/234, verify-compiler 49/49 (incl. golden-trace replay); api-surface diff clean. Gradle/`apiCheck` not runnable in this sandbox (wrapper download blocked, local Gradle daemon dispatch fails) -- CI is the apiCheck proof; dumps are byte-unchanged so no surface drift is expected. README/CHANGELOG/spec 23/`tools/api-dump.sh` header updated from staged/pending to complete.
- [x] L4-7 Final verification: verify-runtime 234/234, verify-compiler 49/49 (golden-trace replay included), api-surface diff clean; CI status recorded after push

## Loop 4 review fixes (`57d91cf..a4833ab` review)

- [x] L4R-1 [Blocker] `:relay-compiler-adapter:apiCheck` ordering: `component10` moved to right after `component1` in `relay-compiler-adapter/api/relay-compiler-adapter.api` (binary-compatibility-validator sorts members lexicographically by name; the hand edit had it after `component9`). All 7 `.api` dumps audited for member/class ordering — this was the only inversion. Added `tools/check-api-order.py` (fun-name + class-header order per dump; catches the pre-fix file, passes after) so this is checkable without Gradle.
- [x] L4R-2 [High] `.github/workflows/*` L4-5 edits were missing from remote `main` at review time (GitHub App lacks workflows permission, push 403 confirmed); they landed manually as `824b45c` during this fix round. Follow-up: reviewer's `if: '!cancelled()'` for the 3 ci.yml steps is applied, and the emulator workflow's launch assertion was fixed to stay on one line after CI run 50505127108 showed reactivecircus/android-emulator-runner executes each script line in its own `sh -c` (the multi-line `launch_output` variable and trailing `\` continuation did not survive).
- [x] L4R-3 [Medium] `useStreamingJsonNormalization = false` tree fallback no longer leaks `FastJsonReader`: `GraphQLResponse.primeRawTreeFromText()` tree-decodes once and primes envelope + `data` element together; `RelayEnvironment.prepareResponse` runs it on every received response (query incl. cache/dedup leader, mutation, subscription, live, incremental chunks, `throwIfErrors`) before the first `hasData`/`errors`/`data` read when the flag is off; `normalizeToDelta` reuses the primed tree, so mutation updaters reading `response.data` and caller-side reads bypass the streaming reader. HTTP non-2xx errors probe falls back to tree priming; APQ `PersistedQueryNotFound` check no longer throws on streaming-rejected payloads. Regression tests: duplicate `"data"` null-first (query success + empty errors, errors-only, non-2xx), mutation updater data with duplicate keys and 600-deep nesting, subscription/incremental chunks.
- [x] L4R-4 [Low] `GraphQLResponse.hasData` answers directly from a primed envelope (`rawEnvelope?.let { return it.hasData }`) instead of rescanning the text when the primed value is false.
- [x] L4R-6 Emulator CI stabilization (follow-up to CI run 50507272081): `SampleApp` crashed right after launch with `MissingFragmentDataException: UserPosts_user` because `PaginatedFeedDemo` rendered before any query populated `u1`; `SampleApp` now remembers its environment and fetches `UserPostsRefetchQuery` (id `u1`, count 2) before composing the paginated demo, with a JVM Compose regression test (`sampleAppLoadsInitialPaginationPageOnLaunch`). `android-benchmark` now uses `androidx.benchmark.junit4.AndroidBenchmarkRunner` so microbenchmarks stop failing with `ACTIVITY-MISSING` (4/4 pass), and `StartupMacrobenchmark` uses `CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Disable, warmupIterations = 1)` since the sample app has no baseline profile (macro 2/2 pass). Verified locally on `emulator-5554` (API 35): `sample-app:installDebug` + `am start -W` (`Status: ok`, `pidof` alive), `:sample-app:jvmTest` 6/6, `:android-benchmark:connectedDebugAndroidTest` 6/6.
- [~] L4R-5 [Low] Benchmark measurement point: `json-stream-normalize-publish-1000` row predates L4-1 strict parser/peek/missing-field work. Dedicated-hardware re-measurement not possible from the shared VM; `benchmarks/results.md` now records that plus a 2026-12-20 shared-VM spot-check (3 runs, JDK 21: stream 4.28–4.49 ms/op, 5.37–5.41 MiB/op vs tree 4.20–4.34 ms/op, 5.42–5.45 MiB/op — roughly parity, recorded allocation advantage mostly gone) without replacing the dedicated table. README/CHANGELOG allocation claims qualified as pre-L4-1 recording. Dedicated re-measure still pending.

## Loop 5 — top-12 functional improvements (measurement excluded)

Starting head `4ccda46` (version 0.2.0 bumped, tag not yet pushed; API changes land in 0.2.0).
Limits probed: Gradle dependency resolution blocked in this VM (manual kotlinc harness in
`~/workspace/.tools` is the local proof, CI is the Gradle proof); `.github/workflows/*`
pushes may 403 (deliver patch, mark partial); no Android device (emulator CI only).

- [x] L5-1 Compose hook bugs: useSubscription double callback + DELIVER drop; useLazyLoadQuery fetchPolicy key / Loading flip / root deletion
  - Claims verified in code: `.catch { onError }` then unconditional
    `onCompleted`; `errors.isNullOrEmpty()` gate dropped DELIVER
    partial data; `DisposableEffect` lacked `fetchPolicy` (callback
    wrote to the previous policy's remembered state); subscription
    callback flipped Loading->Success unconditionally; deleted root
    record reads `data == null, isMissingData == false` and was ignored.
  - Fixes: try/catch with completion only on normal finish (also
    DELIVER partial-data delivery in runtime
    `requestSubscriptionDisposable`); fetchPolicy in effect + initial
    snapshot keys; Loading refreshes cached data (NETWORK_ONLY keeps
    hiding it) until fetch settles; missing/deleted root surfaces
    `Error(MissingFragmentDataException, cached)`.
  - Verified: verify-runtime 237/237, verify-compose compile OK,
    verify-compose-tests 15/15 (4 new regression tests).
- [x] L5-2 Gradle plugin stale outputs + compilerInputs coverage + clientSchema rerun
  - Claims verified: codegen cleaned only the *current* package directory
    (old-package files survived a packageName change; deleted-operation
    artifacts were never cleaned, so codegen regenerated them);
    `compilerInputs` convention missed `relay.config.js`, yarn/pnpm
    lockfiles, and documents outside `src/`; `clientSchemaFiles` was an
    input of codegen only, not of `runRelayCompiler`.
  - Fixes: generated files carry a `// Generated by Relay-Kotlin` header
    (`KotlinCodeGenerator.GENERATED_HEADER`); codegen deletes previously
    generated files it no longer produces (previous run's
    `.relay-generated-files.txt` manifest in the output dir + header scan
    when the manifest is missing; files generated before the header was
    introduced have neither marker and are not auto-detected), pruning
    empty package dirs and never touching hand-written files or paths
    outside the output dir.
    `runRelayCompiler` deletes previous `.graphql.js`/`.ts`/`.json`
    artifacts under the artifact directory before running (refuses if
    that directory contains the working directory).
    `compilerInputs` convention: relay.config json/js/cjs/mjs,
    package.json, package-lock/yarn.lock/pnpm-lock.yaml, JS/TS/GraphQL
    anywhere under the working directory (node_modules/build/.git/
    __generated__/artifact dir excluded). `clientSchemaFiles` added as
    `runRelayCompiler` @InputFiles, wired from the extension.
  - `.api` dumps hand-edited (adapter `GENERATED_HEADER`, plugin
    `RunRelayCompilerTask.getClientSchemaFiles`), api-order OK,
    api-surface unchanged. Docs: docs/relay-compiler.md, CHANGELOG 0.2.0.
  - Verified: verify-compiler 50/50 (run from repo root; fixture lookup
    is cwd-relative), plugin main+test compile-checked with kotlinc
    (explicitApi strict) against Gradle 8.14.3 jars. Partial: 2 new
    TestKit tests (rename+package change stale removal with hand-written
    file preserved; relay.config.js/yarn.lock/non-src doc/clientSchema
    each re-run the compiler + stale artifact cleanup) executed locally
    via `:relay-gradle-plugin:test` (11/11 PASS after the loop5 review
    fix; `.api` dumps regenerated with `apiDump`).
- [x] L5-3 @live/@client_polling directive support via compiler metadata
  - Experimental findings (pinned relay-compiler 21.0.1, directives
    declared in schema): audit claim confirmed for polling —
    `@client_polling(interval: 5000)` lowers to
    `params.metadata.live.polling_interval = 5000` whether declared in
    the main schema or via `schemaExtensions` (client-schema declaration
    also strips it from the printed text). `@live` alone lowers to **no**
    metadata (`params.metadata = {}`, the default for every operation);
    it is recoverable only from the operation text, which retains
    `@live` only when declared in the main schema — via
    `schemaExtensions` it is stripped and the artifact is
    indistinguishable from a plain query (hash/cacheID aside). Both
    directives together emit only `polling_interval`. Interval must be a
    literal integer (variable/float = compiler error, missing interval
    crashes the compiler, hence `Int!` in the shipped SDL); 0/negative
    are emitted as-is; duplicate `@client_polling` keeps the first; on a
    mutation no live metadata is emitted. Without declarations both are
    `Unknown directive` (the old README/docs claim, now corrected).
  - Shipped: sample SDL `docs/relay-live-directives.graphql` (append to
    the schema fed to the compiler; server need not declare them);
    `RequestParameters.metadata` (`RequestMetadata`/`LiveQueryMetadata`)
    parsed by the adapter (metadata + text-header recovery/fallback,
    unknown metadata keys ignored, non-positive interval and
    mutation/subscription directives fail fast) and emitted by codegen
    only when present. Auto-start: `useLazyLoadQuery` and `loadQuery`
    (hence entrypoint preload) start polling/live via new
    `startMetadataDirectedQuery` with `STORE_ONLY` initial fetch (no
    double fetch), `enableDirectiveLivePolling = false` opt-out,
    `onDirectiveError` for poll/live failures (polling continues, live
    terminates, last data kept); `usePollingQuery`/`useLiveQuery` opt
    the inner hook out so they never double-start; `fetchQuery`
    deliberately does not auto-start (no lifecycle handle). Sent text:
    codec (HTTP/GET/batch/APQ/graphql-ws) sends
    `params.textForNetwork()` stripping operation-level
    `@live`/`@client_polling` when live metadata is present (header-only
    scanner: strings/comments/variable/field directives untouched);
    `params.text`/`cacheID` keep the compiler printing; custom networks
    use the public `textForNetwork()`/`stripLivePollingDirectives`.
    Limits documented: `@live` in client schema extension is
    unrecoverable, persisted `@live` without text does not auto-start,
    APQ hash-verifying servers vs stripped registration text.
  - Fixtures: directives declared in fixture `schema.graphql` +
    `src/FixturesLive.js` (`@live`, `@client_polling`, both) regenerated
    with the real compiler — 3 artifacts added (23 total), existing 20
    byte-identical; runner byte-identical regen test green.
  - `.api` dumps hand-edited (runtime jvm+android: RequestParameters
    metadata/component6/copy/getter, LiveQueryMetadata/RequestMetadata/
    OperationHeaderDirective/LiveQueryMetadataKt,
    startMetadataDirectedQuery, loadQuery signature; compose
    jvm+android: useLazyLoadQuery/loadQuery signatures), api-order OK,
    api-surface regenerated (+7). Docs: live-polling-and-entrypoints
    rewritten, README Known deviations, relay-compiler.md, fixtures
    README, CHANGELOG 0.2.0.
  - Verified: verify-runtime 283/283 (10 new `LivePollingDirectiveTest`:
    strip scanner edge cases, codec stripped text, loadQuery auto
    polling/live/opt-out/error-continue/dispose, virtual time),
    verify-compose compile OK, verify-compose-tests 21/21 (4 new:
    auto-polling no-double-fetch + unmount stop, opt-out,
    usePollingQuery no-double-start, auto-live push + unmount cancel),
    verify-compiler 62/62 from repo cwd (9 new adapter tests: real
    fixtures, codegen emission, metadata-only/text-only/unknown-keys,
    interval + non-query fail-fasts; E2E generated-metadata assertions;
    golden-trace replay green). Android common+androidMain and OkHttp
    module compile-checked; runtime/adapter/compose compile-checked
    with `-Xexplicit-api=strict`. Gradle unrun (daemon blocked).
- [x] L5-4 Network builder wiring + Android OkHttp factory
  - Claims verified: builder `http(url, headers, transport)` forwarded
    no options and rebuilt the network from `httpNet::execute`,
    dropping `streamFetchFn` (incremental degraded to single fetch);
    `subscriptions(...)` after `http(...)` dropped it again.
    `relay-network-okhttp` is `kotlin("jvm")` only.
  - Fixes: `http(...)` takes `headerProvider`/`persistedQueryMode`
    (APQ)/`getForQueries`/`batchWindowMs`/`maxBatchSize`/
    `incrementalMultipart` (builder default true, plain-JSON fallback
    preserved, opt-out available); internal
    `Network.withSubscribeFunction` preserves fetch+stream+request
    hooks in either call order. Android: `AndroidOkHttpTransport` +
    `AndroidOkHttpRelayNetwork.create` (same options as JVM
    `OkHttpRelayNetwork`) in `relay-runtime` androidMain, following
    the `AndroidOkHttpWebSocketConnector` precedent instead of
    converting `:relay-network-okhttp` to KMP (unverifiable here:
    Gradle blocked, OkHttp commonMain variant resolution unproven);
    androidMain OkHttp dep `implementation` -> `api` (public API
    exposes `OkHttpClient`). Docs: docs/network.md entry points.
  - `.api` dumps hand-edited (runtime jvm builder signature; android
    + `AndroidOkHttpRelayNetwork`/`AndroidOkHttpTransport`),
    api-order OK, `docs/api-surface.txt` regenerated (+2 lines).
  - Verified: verify-runtime 249/249 (5 new `NetworkBuilderWiringTest`
    fake-transport tests: headerProvider+GET+APQ, batch, stream
    preserved both orders, opt-out); androidMain + OkHttp module
    main/test compile-checked with kotlinc against okhttp-4.12.0.
    Gradle/Android device unrun.
- [~] L5-5 Transport cancellation/timeout propagation
  - Claims verified: OkHttp/JDK/Android transports blocked in
    `withContext(IO)` (`Call.execute`/`client.send`/
    `HttpURLConnection` read) with no cancellation hook, so cancelling
    waited for the response/read timeout; streaming reads likewise.
    Timeouts: Android had connect/read; OkHttp relied on client
    config, JDK had no request timeout.
  - Fixes: internal `runBlockingCancellable` bridge
    (`suspendCancellableCoroutine.invokeOnCancellation`, since
    `Job.invokeOnCompletion` fires only after the blocked block
    returns) wiring cancellation to `Call.cancel()` (OkHttp JVM +
    Android copies; private duplicate in relay-network-okhttp, whose
    module cannot see relay-runtime internals) and
    `HttpURLConnection.disconnect()` + stream close; JDK uses
    `sendAsync` + future cancel (CompletionException unwrapped to the
    blocking-send exception shape) and stream close on streaming-read
    cancel. Timeouts: OkHttp transports gain
    `connectTimeoutMs`/`readTimeoutMs` (derived client) +
    `callTimeoutMs` (per call, caps streaming too); JDK gains
    `requestTimeoutMs` (`HttpRequest.timeout`). Docs:
    docs/network.md cancellation/timeouts section.
  - `.api` dumps hand-edited (OkHttpTransport, AndroidOkHttpTransport,
    JdkHttpTransport constructors), api-order OK, api-surface
    unchanged.
  - Verified: verify-runtime 253/253 (4 new socket-free
    `JdkHttpTransportCancellationTest` fake-HttpClient tests);
    OkHttp cancellation tests 3/3 run manually via kotlinc+JUnit
    console (interceptor-blocked call/stream, timeout override
    observed via chain); androidMain compile-checked. Partial:
    Android `HttpURLConnection` disconnect path compile-checked only
    (no Android device/emulator run here); Gradle unrun.
- [x] L5-6 Incremental @defer/@stream: deferSpec format, deep merge, query/Compose consumption
  - Claims verified: 20220824 label/path entries already parsed, but
    newer pending/completed id/subPath entries were skipped (empty
    path -> root merge / dropped items), scalar `@stream` items were
    nulled, merge was shallow (response keys as storage keys, scalar
    children only, list indices resolved to the parent), and only
    explicit `executeIncremental` callers consumed chunks.
  - Both envelope generations parse in all three decoders (streaming
    envelope, raw scan, tree): `pending`/`completed` on
    `GraphQLResponse` + `StreamingNormalizationResult`, new
    `IncrementalPending`/`IncrementalCompleted`,
    `IncrementalPayload.id`/`subPath`/`itemValues` (scalar items
    verbatim); numeric ids normalized to strings.
  - AST-based recursive merge (`IncrementalMerger`): path walked
    against operation selections + store (alias/argument storage
    keys, list indices), deferred data merges deeply writing only
    payload-present fields (codecs/handles/inline fragments/
    conditions), streamed items append to declared linked/scalar
    lists, unknown fields merge generically/deeply, unresolvable
    paths drop instead of polluting root. One publish per chunk.
  - Standard path consumes incremental: `execute` routes
    `@defer`/`@stream` operations (AST or operation text) through
    the network stream function when configured, publishing
    progressively and returning the merged final response (Compose
    `useLazyLoadQuery` renders `Loading(partial)` then `Success`);
    ordinary queries keep single-fetch (batch/GET/APQ), single
    responses with incremental entries are applied, mutation/
    subscription/live payloads too, query cache stores merged form
    (no double stream append). `executeIncremental` unchanged in
    shape. THROW/DELIVER consistent across top-level/incremental/
    completed errors (DELIVER no longer throws on incremental-only
    chunks after data was delivered); field-error `__errors`
    resolution is alias/argument aware.
  - `.api` dumps hand-edited (runtime jvm+android), api-order OK,
    api-surface regenerated (+2 declarations). Docs:
    docs/network.md "Incremental delivery" (incl. limits: stream
    path bypasses batch/GET/APQ retry; `@connection` handle records
    not re-merged per streamed edge), CHANGELOG 0.2.0.
  - Verified: verify-runtime 273/273 (13 new
    `IncrementalRealWorldTest`: Apollo multipart 20220824 via HTTP
    network + execute, pending/completed + subPath, alias/args deep
    merge, list paths, scalar stream, completed/data-null errors
    THROW+DELIVER, progressive publish, single-fetch incremental,
    cache no-double-append, parser parity), verify-compose compile
    OK, verify-compose-tests 17/17 (new progressive defer render),
    verify-compiler 50/50 (golden-trace replay green). Gradle unrun.
- [x] L5-7 Custom scalar type mapping (scalarTypes)
  - Claim verified: custom scalars typed `Any`/`Any?` everywhere
    (`GraphQLTypeRef.toKotlinType`, `emitScalarParseExpr`), no mapping
    model in extension/runner/CLI.
  - Fixes: `relay.scalarTypes` MapProperty (declared @Input on
    `generateRelayKotlin`) -> runner `scalarTypes` param ->
    `KotlinCodeGenerator.generate/generateSchemaTypes(scalarTypes)`,
    merged into new `GraphQLSchema.scalarTypes`; CLI `--scalar-type
    DateTime=java.time.Instant` (repeatable). Mapped scalars type
    fields/variables/input fields incl. lists, @required/@catch
    wrappers, and resolver returns; unmapped keep `Any` default.
    Decode: already-typed pass-through (ScalarCodec/resolver), String
    wire via parse/fromString/constructor for java.time.*/UUID/
    BigDecimal/BigInteger/kotlin.time/kotlinx-datetime, Number wire for
    numeric identity mappings; other raw values error with ScalarCodec
    guidance (no silent null). Encode: variables/input `toString()`,
    identity for String/number/Boolean mappings. Defaults decode via
    the same factory; cast-only type default fails generation with
    guidance. Validation: built-in remap, enum/input name, non-FQN
    (generic/nullable/nested) fail fast. Variables typed from operation
    text even without SDL; field typing needs the schema.
  - `.api` dumps hand-edited (adapter: GraphQLSchema +scalarTypes
    ctor/component11/copy/getter, generate/generateSchemaTypes/runner
    signatures; plugin: extension+task getScalarTypes), api-order OK,
    api-surface unchanged. Docs: docs/relay-compiler.md, README,
    CHANGELOG 0.2.0.
  - Verified: verify-compiler 53/53 (3 new `ScalarTypeMappingTest`:
    DateTime->java.time.Instant + custom com.example.Money fields/
    variables/input/default compile-checked with K2JVMCompiler and
    executed reflectively — String decode, typed pass-through, list
    decode, cast-only guidance error, variable/input wire encoding;
    Any default + invalid mappings; CLI option). Plugin main+test
    compile-checked with kotlinc against Gradle 8.14.3 jars. TestKit
    test (extension mapping + mapping-change rerun) executed locally
    via `:relay-gradle-plugin:test` (11/11 PASS).
- [x] L5-8 Errors surface: Success(data, errors), onCompleted(data, errors)
  - `QueryResult.Success(data, errors = emptyList())` (source-compat
    default); populated by `useLazyLoadQuery`/`usePreloadedQuery` from
    the fetch response under DELIVER, preserved across store-update
    transitions. `PreloadedQuery.awaitFetch()` now returns the
    delivered errors (its `@RelayInternalApi` deferred carries them).
  - Mutation: `onCompletedWithErrors(data, errors)` on
    `commitMutationDisposable` and `MutationConfig`, appended after
    existing parameters; legacy `onCompleted(data)` keeps firing.
    THROW remains the default: errors go to `onError`/`QueryResult.Error`
    exactly as before; DELIVER transition documented in README
    (Known deviations) + docs/compose-hooks-guide.md + CHANGELOG 0.2.0.
  - `.api` dumps hand-edited (compose jvm+android, runtime jvm+android),
    `tools/check-api-order.py` OK; `docs/api-surface.txt` unchanged
    (no new top-level declarations, dump diff empty).
  - Verified: verify-runtime 238/238, verify-compose compile OK,
    verify-compose-tests 16/16 (new DELIVER/THROW mutation + compose
    Success-errors tests).
- [x] L5-9 Gradle config cache compat + sample app plugin end-to-end
  - Claims verified: `RunRelayCompilerTask` fell back to
    `project.projectDir` at execution time; `onlyIf` was a Kotlin
    lambda; `compilerInputs` convention was a `project.provider {}`
    lambda capturing Project+extension with an exclude-spec lambda —
    all configuration-cache incompatible. Sample app did not apply
    the plugin at all.
  - Fixes: `compilerWorkingDirectory` convention =
    `layout.projectDirectory` (task fails with guidance if unset, no
    Project fallback); `onlyIf(RunRelayCompilerSpec())`, a named
    Serializable Spec reading the task's own input; `compilerInputs`
    convention rebuilt from lazy providers/file trees
    (`objects.fileTree().from(workingDir)` minus artifact tree,
    config/lock files as `base.file(name)` providers tracked even
    while missing). Task inputs/outputs were already declared
    properties (@Input/@InputFiles/@OutputDirectory, scalarTypes
    @Input from L5-7). Source-set wiring/reflection and
    `configureEach`/`withPlugin` remain configuration-time only.
  - Sample app: Gradle 9 rejects a sibling subproject on the buildscript
    classpath (`classpath(project(":relay-gradle-plugin"))` ->
    "Project dependencies cannot be declared here"), so the sample does
    not apply the plugin inside the same build. Instead the document
    pipeline lives in `relay/SampleViewer.js` (relay-compiler treats
    .graphql files as schema/extensions only), `relay/schema.graphql`,
    `relay.config.json`, and committed official relay-compiler 21.0.1
    artifacts in `relay/__generated__/`; the generated
    `SampleViewerQuery`/`SampleViewer_user` Kotlin is committed under
    `src/commonMain/kotlin/io/relaykotlin/sample/generated/` and used
    by `SampleGeneratedDemo.kt` + `SampleGeneratedDemoTest`. The plugin
    TestKit test `pluginOutputMatchesCommittedSampleGeneratedSources`
    regenerates those sample artifacts with the same package +
    `scalarTypes DateTime -> kotlin.String` config and asserts the
    output matches the committed Kotlin byte-for-byte.
  - CI: no workflow change needed or made — existing `check` runs the
    plugin TestKit tests (incl. the new configuration-cache store/reuse
    and sample-output parity tests) and compiles/tests `:sample-app`;
    the emulator workflow already triggers on `sample-app/**` for
    installDebug.
  - Verified in repo: `:relay-gradle-plugin:test` 11/11,
    `:sample-app:jvmTest` 8/8, `./gradlew check apiCheck --no-configuration-cache`
    BUILD SUCCESSFUL after removing the invalid buildscript plugin
    application and regenerating `.api` dumps with `apiDump`.
- [x] L5-10 Mock DX: PendingOperation operation AST, cancel leak, thread safety
  - `PendingOperation.operation` / `PendingSubscription.operation`
    (normalization AST, default empty named operation for params-only
    calls), plumbed via internal request-aware `Network` hooks that
    `RelayEnvironment` execution paths prefer; public network contract
    unchanged. `MockPayloadGenerator.generate(it.operation)` works in
    `resolveMostRecentOperation`.
  - Cancel leak fixed: awaiting coroutine's cancellation removes the
    pending entry in a finally (query dedup's detached shared fetch is
    unaffected by design — it still completes for other awaiters).
    All mock state lock-guarded; resolvers/completion/close run
    outside the lock.
  - `.api` dumps hand-edited (runtime jvm+android), api-order OK;
    docs/testing-and-previews.md updated.
  - Verified: verify-runtime 241/241 (3 new mock tests).
- [x] L5-11 Persistence codec load bug + fail-fasts (@inline, CRLF, variable encoding)
  - Codec bug verified: `save` -> `store.exportSnapshot()` writes
    `codec:<type>` tags via the store registry; `load()` deserialized
    with no registry and threw unknown-type-tag. Fix:
    `FileRecordSourceStorage(file, scalarCodecs)` secondary constructor
    (JVM + Android), `load()` passes it through; loading without the
    registry still fails fast with guidance.
  - Fail-fasts: `@inline` artifact without synthesized definition now
    errors with guidance instead of emitting an empty Query fragment;
    `GraphQLUpload` rejects control characters (CR/LF header injection)
    in `contentType` at construction; variable JSON encoding rejects
    unsupported value types (ByteArray/Set/data-class/...), non-String
    map keys, and non-finite numbers instead of silent `toString()`
    corruption (enums encode by name).
  - `.api` dumps hand-edited (runtime jvm+android), api-order OK,
    api-surface unchanged.
  - Verified: verify-runtime 244/244, verify-compiler 50/50,
    verify-compose compile OK, verify-compose-tests 16/16, Android
    `FileRecordSourceStorage` compile-checked with kotlinc.
- [x] L5-12 graphql-ws stability: close codes, keep-alive ping, jitter + reconnect cap
  - Claims verified: connectors closed `incoming` normally, losing
    peer close codes (4401 reconnected like any drop); no client
    keep-alive; backoff had no jitter and the attempt counter reset
    on ack, so ack-then-immediate-drop reconnected forever at the
    initial delay.
  - Fixes: new `WebSocketClosedException(code, reason)` completes
    `incoming` exceptionally from OkHttp/JDK/Android connectors
    (self-initiated close stays normal); `fatalCloseCodes` (default
    4401/4403) fail active ops with
    `GraphQLWsConnectionException(closeCode)` and never reconnect,
    including pre-ack closes. Keep-alive: post-ack client `ping`
    every `keepAlivePingIntervalMs` (default 30s, 0 disables), socket
    dropped/reconnected if no `pong` within `pongTimeoutMs` (default
    10s). Backoff jitter ±`reconnectJitterRatio` (default 0.2) around
    the capped delay. Attempt reset only after a healthy connection
    (acked >= `minConnectionLifetimeMs` default 10s, or an operation
    frame delivered). Factories forward all options. Docs:
    docs/network.md GraphQL-WS section.
  - `.api` dumps hand-edited (client/exception constructors,
    `WebSocketClosedException`, both factory `create`s), api-order
    OK, `docs/api-surface.txt` regenerated.
  - Verified: verify-runtime 260/260 (7 new `GraphQLWsStabilityTest`
    virtual-time tests: 4401/4403 fatal, pre-ack fatal, 1012
    reconnect, ack-drop exhaustion, healthy reset timing, ping/pong
    timeout + pong-in-time, jitter bounds; 2 existing timing tests
    pinned to jitter 0); androidMain + OkHttp module compile-checked,
    OkHttp cancellation tests 3/3. Gradle/device unrun.

## Loop 6 — client edges / weak model (L6-1, worktree loop6-a, base `feb2bbc`)

- [x] L6-1 Client edges: `ClientEdgeToClientObject` /
  `ClientEdgeToServerObject` parse + runtime + codegen
  - Real relay-compiler 21.0.1 fixture added
    (`FixturesClientEdges.js` + `FixturesLocalProfile.js`, 14 new
    artifacts incl. `ClientEdgeQuery_*`, `RefetchableClientEdgeQuery_*`,
    `LocalProfile____relay_model_instance`, `SavedFilter__id`):
    server edges (`User.bestFriend`, `LocalProfile.friend`,
    `SavedFilter.owner`, `@waterfall`), `@weak` type `LocalProfile`,
    strong type `SavedFilter` (model resolver), plural weak
    `Query.profiles`. Adapter parses both client-edge kinds,
    `modelResolvers`, `normalizationInfo` (WeakModel), and
    `resolverDataInjector(...)` modules; `@relayType`/`@weak` docblocks
    extracted from resolver sources and merged into codegen schema.
  - Runtime: reader traverses resolver-returned objects incl. fragment
    spreads; weak records materialize as
    `client:<Type>:client:<parentId>:$r:<field>` (plural `:<index>`,
    null weak elements dropped from snapshot, indexes stable), strong
    as `client:<Type>:<id>`, linked from parents by weak `$r:` refs;
    missing server-edge targets omit the field and surface
    `Snapshot.missingClientEdges`/`isMissingOnlyClientEdges`;
    `RelayEnvironment.fetchMissingClientEdges` waterfalls the
    generated `ClientEdgeQuery_*` operations (deduped, capped);
    `fetchQuery`/`fetchQueryFlow`/`loadQuery`/`useLazyLoadQuery` and
    fragment hooks fetch automatically, `execute` does not
    (relay-runtime parity). Normalizer/streaming/mock/incremental/GC/
    availability/persistence (`wl` weak-list kind) handle the new
    selections. Query-root resolvers register under `Query`.
  - Codegen: selection-limited typed `Data` for edge sub-selections,
    `register<Type>ModelResolver` helpers, model-instance dep unwrap
    for field resolvers on client types, typed backing returns
    converted to `{id}` for server/strong edges.
  - Golden traces: new `client-edges` scenario generated with real
    relay-runtime 21.0.1 and replayed green; canonicalization drops
    `$r:` resolver links / `__clientEdgeTraversalPath` and the Kotlin
    strong record's inline model instance (JS keeps it in a resolver
    record) — documented in tools/golden-traces/README.md.
  - Verified: verify-runtime 297/297 (14 new `ClientEdgeRuntimeTest`),
    verify-compiler 65/65 (3 new `ClientEdgeCodegenTest` incl.
    whole-fixture-set generated Kotlin compile + execute through
    `fetchQuery`/`fetchMissingClientEdges`, golden replay incl.
    `client-edges`), verify-compose compile OK,
    verify-compose-tests 21/21. `.api` dumps regenerated with
    binary-compatibility-validator 0.17.0 from compiled classes
    (runtime jvm+android, compiler-adapter), api-order OK,
    `docs/api-surface.txt` regenerated. Gradle/device unrun
    (dependency resolution blocked in VM).
- [x] L6-1 partials (loop7: see Loop 7 section) (documented deviations, not blockers)
  - ResolverData model classes still expose the type's docblock/schema
    fields, not only selected fields: the model shape is not the
    selection set (field resolvers may read unselected model fields;
    backing artifacts carry no sub-selection). Selected `Data` fields
    are selection-limited. Extra weak-model properties beyond docblock
    fields need the raw-map registry form.
  - Fragment-only subscription on a weak record updates when the
    parent selection re-reads, not directly on backing-dep change
    (no live-resolver memo record, existing deviation). Fragment
    hooks render partial data while an edge query is in flight
    instead of suspending. Name-only client-edge operations (no
    generated `ClientEdgeQuery_*` sibling) fail fast in
    `fetchMissingClientEdges`. `serverObjectOperations` is null in
    relay-compiler 21.0.1 output and not modeled.
## Loop 6 — items L6-2/L6-9 (typed variables/entrypoints, mutation unmount policy)

- [x] L6-2 Typed variables in hooks + imperative APIs
  - `RelayVariables<out TOperation>` (runtime query package;
    `toVariablesMap()` + `toMap()` alias) is a phantom binding: codegen
    emits operation `Variables : RelayVariables<Operation>` (a
    `data object Variables` with an empty map when the operation
    declares none; `NoVariables` is the hand-written equivalent) and
    fragment `@argumentDefinitions` `Variables :
    RelayVariables<Fragment>`. Input-object types keep a plain
    `toVariablesMap()` (nested values, not a variable set).
  - Bound typed overloads (another operation's Variables is a compile
    error), all delegating to the retained, non-deprecated Map forms:
    Compose `useLazyLoadQuery`/`useClientQuery`/`useSubscription`/
    `usePollingQuery`/`useLiveQuery`/`loadQuery`; runtime
    `fetchQuery`/`fetchQueryFlow`/`loadQuery`/`commitMutation`/
    `commitMutationDisposable`/`requestSubscription`/
    `requestSubscriptionDisposable`/`readClientQuery`/
    `startPollingQuery`/`startLiveQuery`/`startMetadataDirectedQuery`.
  - Field-checked but ownership-unbound (result/config types do not
    carry the operation type; documented): `MutationConfig(variables =
    LikePostMutation.Variables(...))` secondary constructor,
    `QueryLoader.load(typed[, fetchPolicy])`, refetch/pagination
    `refetch(typed[, fetchPolicy])` extensions. No typed
    `startDirectedQuery` (`DirectedRelayQuery<TData>` erases the
    concrete query type) — use typed startLive/startPolling or Map.
  - Sample: committed generated `SampleViewerQuery` regenerated via
    the adapter CLI with the plugin test's config (package +
    `DateTime -> kotlin.String`) and diffed byte-for-byte identical;
    hand-written sample `LikePostMutation.Variables` + typed
    `MutationConfig` in FeedApp. `.api` dumps (runtime+compose,
    jvm+android) hand-edited from javap descriptors, api-order OK,
    `docs/api-surface.txt` regenerated. Docs: compose-hooks-guide
    "Typed variables", relay-compiler.md, README, CHANGELOG [0.2.0].
  - Verified (manual harness adapted to this worktree; Gradle unrun):
    verify-runtime 283/283 + new `TypedVariablesEntrypointTest` 2/2
    compiled/run separately (285 total excl. HttpGraphQLNetworkTest),
    verify-compose compile OK + verify-compose-tests 25/25 (4 new),
    verify-compiler 61 successful + 1 aborted / 62 on rerun (first
    run under parallel-loop CPU contention failed 20; rerun of the
    same compiled tests passed). Sample generated sources compile
    against the runtime. Plugin TestKit byte-parity test itself
    unrun (Gradle), CLI regeneration diff is the substitute evidence.
- [x] L6-9a useMutation unmount cancellation policy
  - Explicit `MutationUnmountPolicy` on `useMutation`/`useMutationState`
    (`unmountPolicy` parameter; value at commit time governs that
    commit). Default `CONTINUE_ON_UNMOUNT` (React Relay parity,
    behavior change noted in CHANGELOG [0.2.0]): commits run in a
    detached supervisor scope inheriting the composition dispatcher,
    publish to the store and invoke callbacks after unmount (callbacks
    must not assume the composable is alive); `commitWithDisposable`
    still cancels per commit. `CANCEL_ON_UNMOUNT` restores the old
    implicit behavior: unmount (or mutation/environment change)
    disposes tracked in-flight commits — request cancelled, optimistic
    layer rolled back, late response unpublished, callbacks suppressed.
  - Verified: ComposeLifecycleTest `mutationContinuesOnUnmountByDefault`
    (gated network, unmount in flight, completion callback + server
    value published replacing optimistic) and
    `mutationCancelsOnUnmountWithCancelPolicy` (optimistic rollback to
    seed value, no callbacks, late response unpublished), in the
    25/25 compose run above. Docs: compose-hooks-guide "Unmount
    policy", CHANGELOG [0.2.0] Changed.
- [x] L6-9b Entrypoint (loop7: see Loop 7 section) typed queries/props
  - `TypedRelayEntryPoint<TProps, TQueries, TExtraProps>` +
    `preloadTypedEntryPoint` + `TypedEntryPointPreloadProps`/
    `PreloadedTypedEntryPoint` (runtime) and
    `useTypedEntryPointLoader`/`TypedEntryPointContainer` (Compose):
    app-chosen query-bundle/extra-props types replace
    `Map<String, PreloadedQuery<*>>` + `Map<String, Any?>` and the
    unchecked `query<TData>(name)` cast. Same lifecycle as untyped:
    root-resource kickoff in parallel, dispose owns the declared
    `disposables` plus `queries` itself when `Disposable` (single-query
    bundle), idempotent, root load not cancelled. Untyped entrypoint
    retained for dynamic query sets. Docs:
    live-polling-and-entrypoints.md "Typed entrypoints", CHANGELOG.
  - Partial because bundle disposal is explicit: a data-class bundle
    must list each `PreloadedQuery` in `disposables` (no reflection /
    codegen to derive them). Verified: runtime typed-entrypoint test
    (typed props/queries/extraProps, dispose owns bundle query) +
    Compose loader/container test (rendered typed values, unmount
    disposal), in the runs above.
## Loop 6 — items L6-3 (iOS phase 1) + L6-6 (relay.config auto-read)

Worktree branch `loop6-c`, base `feb2bbc`. Other Loop 6 items are handled
in sibling worktrees; this section records only L6-3/L6-6.

- [x] L6-3 iOS (loop7: see Loop 7 section) target phase 1 (iosArm64 + iosSimulatorArm64)
  - Assessment: `relay-runtime` commonMain is platform-clean (imports:
    coroutines/serialization/stdlib only; exactly 3 expects —
    `currentTimeMillis`, `StoreLock`, `currentThreadToken`) and
    `relay-compose` commonMain depends only on `compose.runtime`
    (Compose Multiplatform supports iOS) + runtime, with no expects.
    Both get `iosArm64()` + `iosSimulatorArm64()`.
    `relay-compiler-adapter` is a JVM build-time tool (`java.io.File`,
    `ProcessBuilder` via runner) — converting it to KMP is not clean
    and serves no iOS consumer, so it stays JVM-only, as do the Gradle
    plugin and OkHttp module (per task scope).
  - Actuals in `relay-runtime/src/iosMain`: `NSDate().timeIntervalSince1970`,
    `NSRecursiveLock` (re-entrant, matching JVM/Android `ReentrantLock`
    semantics the store/publish queue rely on), `NSThread.currentThread`
    token (equality-only). No transport/persistence actual is required
    by any expect, so no stub class was added: built-in iOS
    HTTP/WebSocket transport and file persistence are phase 2,
    documented in README + docs/getting-started.md (supply own
    `HttpTransport`/`WebSocketConnector`; persist via
    `RelayStorePersistence` snapshots; `FileRecordSourceStorage` stays
    JVM/Android).
  - Publishing: iOS klibs build only on macOS. iOS
    `PublishToMavenLocal` tasks are disabled on non-mac hosts (CI
    dry-run), remote publishing from non-mac still fails loudly, and
    `release.yml` moves to `macos-latest` so published metadata never
    references un-uploaded iOS variants. New macOS CI job in `ci.yml`:
    compile both iOS targets of runtime+compose, run
    `:relay-runtime:iosSimulatorArm64Test` (common tests), publish
    dry-run. Workflow push may 403 — coordinator delivers patch if so.
  - `.api` dumps: none added for iOS. binary-compatibility-validator
    0.17 klib validation is opt-in (`apiValidation.klib.enabled`,
    default off; root config does not enable it), so `apiCheck`
    requires no iOS/`.klib.api` dumps. Enabling klib validation later
    needs macOS-generated dumps.
  - Verified: source-level only in this VM (Linux, no konan; Apple
    targets require a macOS host) — commonMain+iosMain type-checked
    with kotlinc `-Xmulti-platform -Xexpect-actual-classes
    -Xexplicit-api=strict` against stub `platform.Foundation`
    declarations mirroring the real interop signatures (expect/actual
    matching proven; real Foundation interop + simulator tests are
    the macOS CI job's proof). Hence `[~]`, not `[x]`.
- [x] L6-6 relay.config (loop7: see Loop 7 section) auto-read in the Gradle plugin
  - `schema` / `artifactDirectory` / `schemaExtensions` from the relay
    config become conventions for `relay.schemaFile` /
    `relay.artifactDirectory` / `relay.clientSchemaFiles`; explicit DSL
    overrides (`clientSchemaFiles.from(...)` replaces the config list),
    `relay.readRelayConfig.set(false)` opts out (new extension
    property, `.api` dump hand-edited, api-order OK). Discovery:
    `relay.compilerConfigFile` if set, else first
    `relay.config.json`/`.js`/`.cjs`/`.mjs`, then `package.json`
    `relay` key, searching upward from `compilerWorkingDirectory`
    (like relay-compiler); paths resolve relative to the config file.
    A discovered `relay.config.*` is also passed to the compiler
    explicitly and tracked as a compiler-task input (package.json key
    is left for the compiler to find itself).
  - Parsing (`RelayConfig.kt`): JSON parsed fully by a small built-in
    parser (plugin has no JSON lib on its compile classpath; invalid
    JSON fails fast naming the opt-out). JS configs are never executed:
    only string/array literals extracted; dynamic values
    (`path.join`, template interpolation, spreads) and multi-project
    (`projects`) configs are skipped with a warning to declare those
    paths in the DSL. `src`/`language` parsed but not wired
    (compilerInputs already tracks sources; both artifact suffixes
    recognized).
  - Configuration cache: config read via a Gradle `ValueSource`
    (`RelayConfigValueSource`, serializable values, capture-free
    transform lambdas), so config edits invalidate stored
    configuration instead of reusing stale conventions; warnings are
    logged in `afterEvaluate` without failing unrelated tasks on an
    invalid config (the error re-surfaces when relay conventions are
    resolved).
  - Verified: plugin main compile-checked with kotlinc
    `-Xexplicit-api=strict` against Gradle 8.14.3 jars; new
    `RelayConfigParserTest` 9/9 via manual harness (JSON full,
    package.json, invalid JSON, multi-project, JS literals, JS dynamic
    skip, discovery precedence/fallback, JSON escapes). New TestKit
    tests (auto-read end-to-end; DSL override + opt-out) compile but
    were not executed here: Gradle dependency resolution is blocked in
    this VM, and even a manual offline Gradle run (local 9.8.2/8.14.3
    distributions, harness-compiled plugin on the buildscript
    classpath) cannot start its daemon in this environment
    ("Could not dispatch a message to the daemon", also for
    `gradle help`) — CI `:relay-gradle-plugin:test` is the execution
    proof. Hence `[~]`.
## Loop 6 — items L6-4/L6-5 (semantic nullability/@throwOnFieldError, @required LOG)

- [x] L6-4 SDL directive preservation -> semantic nullability / @throwOnFieldError
  - Verified against real relay-compiler/relay-runtime 21.0.1 first:
    `@throwOnFieldError` is a compiler built-in on
    QUERY | FRAGMENT_DEFINITION only (redeclaring it in SDL is a
    duplicate-definition error; on a field selection it fails
    validation), lowering to fragment
    `metadata: {throwOnFieldError: true}`. `@semanticNonNull` SDL
    annotations carry no artifact metadata and typegen honors them
    only under `@throwOnFieldError` (levels included: `[String]`
    levels [0,1] -> `ReadonlyArray<string>`, levels [0] ->
    `ReadonlyArray<string | null>`); without it the field stays
    nullable in types and a semantic null passes through the JS
    runtime. Any stored field error under `@throwOnFieldError`
    throws ("Relay: Unexpected response payload..."), `@catch`
    converts field errors with or without it, and errors with
    non-null partial data / list-element errors do not throw.
  - Implementation: SDL parser preserves
    `GraphQLSchema.semanticNonNullLevels` (interface fallback) and
    field-level `throwOnFieldErrorFields`; artifact parser reads
    `metadata.throwOnFieldError` into `ReaderFragment.throwOnFieldError`;
    codegen types semantic levels non-null only under the flag
    (nested linked/inline included), emits the flag + field-level
    flags onto reader selections, and `parseData` throws on a
    semantic null (Kotlin cannot hold relay-runtime's pass-through
    null; `@catch(to: NULL)`/`@include` keep null representable).
    Reader throws new `FieldErrorException(fieldPath, errors)` on a
    stored `__errors` entry under the fragment/field flag; `@catch`
    now converts stored field errors to Err/null even without the
    flag (previously it only converted required/missing failures).
  - Deviations, deliberate: field-definition `@throwOnFieldError`
    (ignored by relay-compiler) is honored as a Kotlin-side
    extension; semantic-null `parseData` throw vs JS pass-through;
    `@inline` fragments synthesized from spreads do not recover a
    fragment-level `@throwOnFieldError` (the InlineDataFragment
    artifact carries only a name). ResolverData classes have no
    fragment context, so semantic levels do not apply there.
  - Fixtures: `FixturesSemantic.js` (query + fragment
    `@throwOnFieldError`, plain query) regenerated with the pinned
    compiler; existing artifacts byte-identical.
- [x] L6-5 @required action-aware codegen + LOG logger hook
  - Verified: all actions type non-null in compiler typegen (NONE is
    not "plain nullable" — the parent nulls); THROW throws
    "Missing @required value at path 'viewer.a' in 'ExpQuery'", LOG
    logs `{kind: missing_required_field.log, fieldPath, owner}` to
    `relayFieldLogger` and nulls the parent (dev build throws a
    config error without a logger), NONE nulls the parent silently,
    and `DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD` lowers to
    plain THROW in artifacts.
  - Implementation: reader tracks response-key paths, LOG emits new
    `RelayLogEvent.MissingRequiredField(fieldPath, owner)` through
    the environment logger (wired store -> reader; previously LOG
    never logged and was indistinguishable from NONE), THROW throws
    `RequiredFieldMissingException(path, owner)` with the JS message.
    Codegen `parseData` is action-aware: THROW raises
    `RequiredFieldMissingException`, LOG/NONE raise
    `IllegalStateException` naming the action (unreachable via a
    snapshot, where the reader already nulled the parent). Parser
    accepts the DANGEROUSLY action (hand-written artifacts) and the
    enum/reader/codegen treat it as THROW.
  - Deviation, deliberate: no dev-mode configuration error when LOG
    has no logger; the parent nulls silently.
  - Verified (manual kotlinc harness adapted to this worktree with
    unique output dirs; Gradle blocked in VM): verify-runtime
    296/296 on rerun of the compiled classes (first run 295/296 with
    one unidentified failure under parallel-loop CPU contention),
    incl. 13 new `SemanticNullabilityRequiredTest` tests;
    verify-compiler 67 successful + 1 aborted (runner test assumes
    an installed relay-compiler binary in the fixtures dir) of 68,
    incl. 6 new `SemanticNullabilityCodegenTest` tests and the
    all-artifacts compile over the 3 new fixtures; compose
    commonMain compile OK; `.api` dumps hand-edited (runtime
    jvm+android, compiler-adapter), api-order OK,
    `docs/api-surface.txt` regenerated. apiCheck/Gradle unrun.
## Loop 6 — items 7/8/10 (worktree loop6-e, base `feb2bbc`)

- [x] L6-7 APQ SHA-256 computation + batch/stream/WS retry
  - Claims verified: APQ sent `params.id` verbatim as `sha256Hash`
    (user/compiler-supplied hash required; a compiler doc_id was sent
    as the hash), no-hash operations sent plain query text with no
    APQ shape, and the `PersistedQueryNotFound` registration retry
    existed only on single fetch. WS subscribe resend on reconnect
    already existed (loop5 L5-12, tested) — verified, not re-done.
  - Fixes: new pure-Kotlin common-code `Sha256` (FIPS 180-4, UTF-8);
    APQ hash computed over the text actually sent (after
    `@live`/`@client_polling` stripping, so strict
    `sha256(query) == hash` servers accept registration), falling
    back to `params.id` only for text-less persisted operations.
    Registration retry added to batched queries (only missed entries
    re-sent with text, spliced back in order; non-2xx APQ-miss batch
    arrays also retried), the incremental stream (first-chunk miss
    discarded before emission, re-requested with text, whole-body and
    streaming transports), and graphql-ws subscribe (APQ `error`
    frame re-sends subscribe once on same socket/id with text;
    hash-only retried after reconnect).
    `GraphQLJsonCodec.encodeBatchRequest` gained `includeQueryText`.
  - Verified: FIPS vectors (empty/abc/56-byte/million-a/UTF-8) +
    no-id APQ, batch splice, stream whole-body + streaming, WS
    resend tests in `Loop6ApqAuthRetryTest`; existing APQ shape tests
    updated to the computed hash (doc_id no longer the hash).
- [x] L6-8 Auth single-flight refresh + 429/5xx opt-in retry
  - Claims verified: 401 retry re-evaluated `headerProvider` per
    request (concurrent 401s stampeded any refresh inside the
    provider); no 429/5xx retry at all.
  - Fixes: `authRefresh` hook on `HttpGraphQLNetwork.create`, builder
    `http(...)`, `OkHttpRelayNetwork.create`,
    `AndroidOkHttpRelayNetwork.create`; concurrent 401s of one auth
    generation share one refresh (leader runs `authRefresh` +
    one `headerProvider` evaluation under `NonCancellable`, waiters
    retry with the same headers; stale-generation 401s reuse the
    refreshed headers; refresh failure propagates to all waiters and
    does not advance the generation). `authRefresh` alone enables
    the 401 retry; still exactly one auth retry per request.
    Opt-in `retryPolicy = HttpRetryPolicy(...)` (default null/off):
    429/500/502/503/504, `maxAttempts` total, exponential backoff
    capped at `maxBackoffMs`, ±jitter, `Retry-After` honored as a
    floor (delta-seconds and IMF-fixdate HTTP-date, uncapped).
    Applies to single fetch, batch, and stream initial response
    (discarded streaming responses closed; emitted streams never
    replayed); auth retry does not consume attempts; transport
    exceptions not retried; mutations not excluded (documented
    double-execution caution).
  - Verified: virtual-time tests (5 concurrent 401s -> 1 refresh,
    provider evaluated 5+1 times; Retry-After seconds + HTTP-date;
    backoff 100/200ms exhaustion; non-retryable 400; default-off;
    batch + stream retry) in `Loop6ApqAuthRetryTest`. Batch retry
    timing uses real 1ms backoff (batcher owns a Default scope).
- [x] L6-10 Errors default DELIVER (breaking, 0.2.0 unreleased)
  - `RelayEnvironment.graphQLErrorPolicy` default THROW -> DELIVER;
    builder gained the missing `graphQLErrorPolicy` property
    (default DELIVER, wired in `build()`). THROW remains opt-in.
    Docs/comments updated everywhere the default was stated:
    `GraphQLErrorPolicy`/`GraphQLResponseException` KDoc, imperative
    API (`commitMutation`/`requestSubscription`/disposables),
    `PreloadedQuery.awaitFetch`, Compose hooks
    (`QueryResult.Success.errors`, `MutationConfig`, `useSubscription`),
    README Known deviations, docs/compose-hooks-guide.md,
    docs/network.md; CHANGELOG [0.2.0] BREAKING entry + L5-8 entry
    corrected.
  - Call-site audit: mutation `onCompleted` now fires with partial
    data + errors (plus `onCompletedWithErrors`), subscription
    `onNext` receives partial payloads and the flow continues,
    `QueryResult.Success` carries errors; data-less errors still
    throw on every path. Tests honestly updated, assertions not
    weakened: partial-data throw tests pinned to explicit THROW
    (GraphQLErrorPolicyTest x4, StreamingProductionPathTest x2,
    MutationSubscriptionTest x1; Streaming/Incremental helpers pin
    THROW with comment), query-response-cache test now asserts
    DELIVER delivery + still-not-cached, Compose success/mutation
    test now runs on the default policy. New tests:
    default-policy query/mutation/subscription delivery + builder
    default/opt-in.
  - Verified: verify-runtime 299/299 (16 new: 14
    `Loop6ApqAuthRetryTest` + 2 default-policy), verify-compose
    compile OK, verify-compose-tests 21/21, androidMain +
    relay-network-okhttp main/test compile-checked with kotlinc,
    `.api` dumps hand-updated (runtime jvm+android, okhttp;
    `tools/check-api-order.py` OK), `docs/api-surface.txt`
    regenerated. Gradle/apiCheck/device unrun (deps blocked in VM;
    harness adapted to this worktree with isolated /tmp output —
    shared /tmp dirs collide with sibling worktrees).


## Loop 7 (2026-12-21, remaining partials + OkHttp API exposure)

- [x] L7-1 OkHttp out of relay-runtime API: Android OkHttp impl moved to
  `:relay-network-okhttp` (now KMP jvm+androidTarget, shared jvmAndroidMain,
  `OkHttpRelayNetwork.create` for both); `AndroidOkHttp*` removed from
  relay-runtime androidMain, okhttp `api()` dep removed. Verified: no
  `okhttp3` in relay-runtime .api dumps, common+androidMain compile without
  OkHttp on classpath. Breaking (0.2.0 untagged).
- [x] L7-2 ResolverData selected fields: per-artifact model shapes limited
  to selected docblock fields (weak), id+selected (strong), {id} only
  (server-edge target); plain object resolvers keep all fields (whole
  object is the selection). Real-fixture assertions added.
- [x] L7-3 relay.config JS dynamic values: evaluated via node child process
  (dynamic import; CJS/ESM/function export), gated by
  `relay.evaluateJsRelayConfig` (explicit opt-in only since the loop7
  review fix below; originally defaulted to runRelayCompiler),
  10s timeout, literal-extraction fallback with warning on any failure.
- [x] L7-4 Typed entrypoint disposables: `EntryPointPreloadScope` +
  `typedRelayEntryPoint` factory auto-own handles started in preload;
  explicit disposables still merged with identity dedup.
- [x] L7-5 iOS transport/persistence phase 2: `IosHttpTransport`
  (NSURLSession, streaming delegate), `IosWebSocketConnector`
  (NSURLSessionWebSocketTask; connect returns after resume, handshake
  failure surfaces on first incoming), `IosRelayNetwork.create`,
  iOS `FileRecordSourceStorage`. Initially not compiled in the Linux
  VM; Foundation interop fixed in `4d5f53f`, after which macOS CI
  passed iOS compile + `iosSimulatorArm64Test` + iOS-inclusive
  `publishToMavenLocal` dry-run (user-verified CI at `4d5f53f`:
  build-and-test, ios, and Android Emulator Verification all success).
- [~] L7-6 Android cancellation: `AndroidHttpTransport` closes response
  stream on cancel (not only disconnect), unit tests with fake
  HttpURLConnection 4/4, OkHttp cancellation tests shared jvm+android
  host 3/3. Device-only remainder: real socket teardown timing on
  Android (incl. TLS handshake) needs device/emulator.
- Verified (manual harness, Gradle blocked in VM): runtime 331/331,
  compose-tests 25/25, compiler 71+1 aborted/72 (golden replay green),
  RelayConfigParserTest 16/16, Android cancellation 4/4, OkHttp
  cancellation 3/3, check-api-order OK (8 dumps), api-surface regenerated.
  Gradle/apiCheck/TestKit/iOS compile = CI proof, unrun here.

## Loop 7 review fixes (2026-12-21, review of `44f1597..4d5f53f`)

- [x] L7R-1 [Medium] JS relay.config no longer evaluated at
  configuration time: `wireRelayConfigConventions` no longer resolves
  the value source in `afterEvaluate` (warnings surface from the
  convention transforms when a relay task resolves them, deduplicated
  by `RelayConfigWarnings`), and JS evaluation is explicit opt-in
  only (`relay.evaluateJsRelayConfig.set(true)`; unset/false = literal
  extraction, the `runRelayCompiler`-gated default is removed).
  `help`/`clean`/IDE sync therefore never execute `relay.config.js`.
  TestKit regression test `jsRelayConfigEvaluatedOnlyOnExplicitOptIn`
  (marker-file side effect; help + default task run do not execute,
  opt-in does) — CI proof, Gradle blocked in VM.
- [x] L7R-2 [Low] `:relay-network-okhttp` hierarchy-template warning:
  explicit `jvmAndroidMain`/`jvmAndroidTest` dependsOn edges declared
  intentional via module-local
  `kotlin.mpp.applyDefaultHierarchyTemplate=false`
  (`relay-network-okhttp/gradle.properties`); other modules keep the
  default template. Configure-warning absence is CI proof.
- [x] L7R-3 [Low] L7-5 marked `[x]` with `4d5f53f` macOS CI evidence
  (above); README/CHANGELOG iOS phase 2 wording aligned.
- [x] L7R-4 [Info] CHANGELOG 0.2.0 gains a top "Breaking changes"
  section (OkHttp removal + migration, DELIVER default, mutation
  unmount policy) pointing at the detailed entries.
- Not done: squashing the seven `loop7: remove moved file` commits —
  rewriting pushed `main` history was not authorized.

## Loop 8 — clean-review findings (whole codebase), TDD

Scope: all High/Medium/Low findings from the 2026-12-21 clean review at
`28563f8`, fixed test-first: regression test written, red confirmed on
pre-fix code, fix, green confirmed. Tests live in repo suites
(`Loop8RuntimeCoreTest` 31, `Loop8NetworkHardeningTest` 18+JDK 3,
compose lifecycle +14, `Loop8CodegenHardeningTest` 16, gradle
`RelayTaskLogicTest` 13 + parser +4 + TestKit +5). Gradle blocked in
VM; red/green executed via kotlinc manual harness / ProjectBuilder;
Gradle/TestKit/iOS compile remain CI proof.

- [x] L8-1 Subscriber/reader exception isolation; optimistic layer
  always removable; `RelayLogEvent.StoreError`. Red 29/30 new tests
  fail pre-fix (1 new-API compile-red), green after.
- [x] L8-2 Absent payload fields no longer overwrite cache (tree +
  streaming normalizers); `check()` reports MISSING. Explicit null
  still clears.
- [x] L8-3 Resolver root-fragment missing propagates to snapshot.
- [~] L8-4 Cache/dedup keys collision-free (escaped storage key +
  canonical JSON cache key retaining null args). Storage key itself
  still drops null args for precomputed-key/persisted-snapshot compat,
  so `{a:null}` vs `{}` store-level collision intentionally remains.
- [~] L8-5 graphql-ws registration race atomic under mutex; all sends
  serialized per socket (`graphqlWsSendsAreSerializedAcrossCallSites`
  red concurrent=3, green=1). Exact race window not deterministically
  reproducible single-threaded: registration tests pass pre-fix too;
  fix rests on atomicity argument.
- [x] L8-6 Compose subscription registration race: additive internal
  `RelayStore.subscribeIfUnchanged`; all hooks wired. Red: 14/14 new
  lifecycle tests fail pre-fix; green 41/41 + 2/2.
- [x] L8-7 Client-edge fetch failure: bounded retry + error clearing
  on new trigger; edge-only missing fetches edge, not whole query.
- [~] L8-8 Codegen type loss fixed (Condition/ClientExtension
  inline fragments, polymorphic spreads, nested linked lists,
  SplitOperation argumentDefinitions; 16/16 red→green, golden traces
  green). Remaining: real compiler emits `AliasedInlineFragmentSpread`
  for conditional/branch spreads and runtime `ReaderSelection` has no
  such kind — parser now fails explicitly; runtime AST addition is
  follow-up. `@Immutable` codegen is opt-in (`composeImmutable`),
  wired through the Gradle plugin separately.
- [x] L8-9 Runner/plugin fail-open: missing schema/client-schema/
  resolver/config inputs and zero artifacts fail fast before writing.
- [x] L8-10 Plugin/adapter JVM target 21 → 17 (class major 61;
  repo test asserts it).
- [~] L8-11 Plugin marker: `pluginManagement { mavenCentral() }`
  documented; `tools/verify-plugin-marker.sh` added and CI/release
  steps wired (workflow diff may need manual patch if push 403s);
  marker existence itself is CI publish-dry-run proof.
- [x] L8-M1 Runtime mediums: notification on missingClientEdges
  change, GC root/epoch/schedule-hold, typename change applied,
  ConnectionHandler rejection atomicity, @appendNode dedupe, __errors
  dedupe, unknown handler fail-fast, @catch rethrows cancellation,
  incremental merge validation + truncation integrity (behavior
  change: truncated hasNext streams now fail).
  - Correction (golden-trace CI): the L8 "GC root" seeding of
    `client:root` as always-reachable diverged from relay-runtime
    21.0.1 `_collect`, which sweeps the unretained query root
    (gc-retain steps 8-9: store `{}`, check missing) — seeding left a
    root record with dangling refs to swept records. Reverted to JS
    semantics: root survives only via retained/buffered operations or
    active subscribers; lookup/check on a swept root report missing,
    next publish and `RecordSourceProxy.getRoot()` recreate it.
    Regression: `gcSweepsUnretainedQueryRootLikeRelayRuntime`.
    No golden canonicalization change / deviation.
- [~] L8-M2 Network mediums: batch-flush cancel isolation,
  line-anchored bounded multipart, exact APQ miss (no mutation
  re-execution), upload-map escaping, header casing, streaming/JDK
  cancel leaks, mock resolver exception, bounded WS buffers + binary
  surfacing. iOS actuals hardened (volatile selfClosed, binary error,
  bounded channels, delegate retain) but compile/run unverified —
  macOS CI only, no repo iOS test possible from Linux VM.
- [x] L8-M3 Compose mediums: preloaded missing/deleted, DELIVER
  errors clear on update (+`foldWithErrors`), pagination hasNext
  external updates, env-swap loader reset/dispose, stale-lambda
  no-op, callback exception isolation, README @Immutable claim
  corrected.
- [x] L8-M4 Compiler-adapter mediums: duplicate responseKey merge,
  name-collision disambiguation/fail-fast, non-null fabrication
  removed, parser silent defaults fail-fast, `__typename: String`,
  @inline common abstract type, SDL extend-input/docblock drops,
  explicit-null omission in variables (documented trade-off).
- [x] L8-M5 Gradle/okhttp mediums: api() for leaked types,
  stage-then-swap artifacts, symlink-safe stale cleanup,
  scalarTypes/packageName validation, JS config literal masking +
  warnings, source-set wiring fixed (was silently broken: Groovy
  Closure overload) + warning on failure.
- [x] L8-L Low bundle: tracker prune, codec registry sync, duplicate
  JSON key handler once, deep copy, persistence exception/serialize,
  toString redaction, equals symmetry, method handling, Retry-After
  saturate, MANIFEST_NAME leak removed, doc mismatches. iOS BCV dump
  gap documented (needs macOS dump generation first).

## Loop 9 — Phase C: Kotlin compiler fork integration (2026-12-21)

Code generation moved from the Kotlin `relay-compiler-adapter`
(JS artifact parsing + SDL parsing + Kotlin codegen) to a Relay
v21.0.1 fork with a `kotlin` language target
(`@palindrom615/relay-compiler@21.0.1-kotlin.1`, single npm package,
per-platform binaries; see docs/relay-compiler.md). Generated
artifacts are top-level `<Name>_Data` / `<Name>_Variables` plus
artifact objects carrying enriched `nodeJson` parsed lazily by
`RelayArtifactJson`.

- [x] L9-1 Gradle plugin single task: `generateRelayKotlin` invokes
  the fork (default `npx --yes
  @palindrom615/relay-compiler@21.0.1-kotlin.1`); `runRelayCompiler`
  task removed (property kept: `false` syncs pre-generated
  `.graphql.kt` from `artifactDirectory`). `compilerBinary` property
  > `RELAY_COMPILER_BINARY` env > `compilerCommand`, with actionable
  missing/non-executable/npx-failure errors. JSON relay.config
  merged (`language`/`kotlinPackage`/`artifactDirectory` overridden,
  known paths rebased absolute — compiler resolves paths against
  cwd); JS config validated with exact-fix errors and synced from
  its `artifactDirectory`; no-config synthesized from DSL or exact
  guidance; multi-project configs rejected. DSL removals:
  `scalarTypes` -> `customScalarTypes`, `composeImmutable` ->
  `kotlinComposeImmutable`, `resolverSourceFiles` gone.
  `compilerInputs` covers `.kt`/`.graphql` documents. Unit tests
  (39) + rewritten TestKit suite (fake compiler emitting
  `.graphql.kt`, sample byte-identity) kotlinc-compile in preflight.
- [x] L9-2 Adapter deleted: module, settings include, api dumps,
  preflight adapter steps, docs. Execution-level tests ported to
  runtime jvmTest (`ForkArtifactsExecutionTest`: query/pagination/
  declarative mutations + interface/union/condition/masking from
  nodeJson fixtures; `ForkArtifactsHttpExecutionTest`: live-HTTP
  store masking/unmask/subscribe/commitUpdate, socket test).
- [x] L9-3 Fixtures: JS artifacts kept for golden traces;
  `relay.config.kotlin.json` + committed `__generated_kotlin__`
  (45 artifacts + `RelaySchemaTypes.kt`) generated by the fork
  binary; preflight compile-checks the corpus against the runtime
  (cache-aware) and byte-identity-regenerates Kotlin fixtures/sample
  only when `RELAY_COMPILER_BINARY` is set (skip notice otherwise).
- [x] L9-4 Sample-app: `relay.config.json` language kotlin,
  `customScalarTypes` DateTime=kotlin.String, committed fork
  artifacts in `relay/__generated__/*.graphql.kt`, demo updated to
  `SampleViewerQuery_Data` API, legacy JS artifacts deleted; sample
  demo tests (3) run in preflight.
- [x] L9-5 Docs: README compiler section/architecture, CHANGELOG
  breaking changes, docs/relay-compiler.md rewrite incl. binary
  distribution + publish steps, CONTRIBUTING preflight description.
- [~] L9-6 TestKit new flow first runs in CI (Gradle cannot resolve
  dependencies in the VM; test sources kotlinc-compile only).
  Configuration-cache reuse likewise CI-verified only.
- [~] L9-7 Default `npx` path unproven until the user publishes
  `@palindrom615/relay-compiler@21.0.1-kotlin.1` (push fork
  `kotlin-language`, tag `kotlin-v21.0.1-kotlin.1`, `NPM_TOKEN`
  secret or manual publish, provenance). Binary override is the
  verified route until then.
- [x] L9-8 Fork emits typed `ResolverData` model classes and
  `register<Field>Resolver` helpers since
  `@palindrom615/relay-compiler@21.0.1-kotlin.3` (pin bumped, fixture
  corpus regenerated additive-only); docs/README examples use the
  generated helpers, raw `RelayResolverRegistry.register` kept as
  escape hatch. `RelayPossibleTypes.register()` is generated too.
- [~] L9-9 `ForkArtifactsHttpExecutionTest` socket test runs in CI,
  excluded from preflight by classname (same policy as
  `HttpGraphQLNetworkTest`).

Dropped adapter tests (90-test suite deleted with the module;
superseded by fork printer fixtures, the committed corpus compile
step, and runtime tests): codegen suites
(`AbstractInlineFragmentCodegenTest`, `ClientEdgeCodegenTest`,
`ClientExtensionResolverCodegenTest`, `CodegenHardeningTest`,
`ConditionCodegenTest`, `Loop8CodegenHardeningTest`,
`ScalarTypeMappingTest`, `SchemaAwareCodegenTest`,
`SemanticNullabilityCodegenTest`, `TypedDirectiveCodegenTest`,
`TypedResolverReturnTest`, `LivePollingDirectiveTest`),
`GeneratedKotlinCompilationTest` (-> preflight corpus+sample compile),
`OfficialCompilerEndToEndTest` generated-compile test (-> corpus
compile; its 2 execution tests ported; live/polling metadata
assertions dropped — no dedicated runtime live-metadata test),
`RelayArtifactJsonParityTest` (adapter-vs-fork parity, purpose
served), `RelayCompilerAdapterSpecTest`,
`RelayCompilerArtifactFixturesTest`, `RelayCompilerRunnerTest`,
`SchemaParserTest` (adapter parser/runner/schema-parser units).

## Golden-trace pilot — upstream scenario extraction (2026-12-21)

Cost-gated pilot: 18 scenarios extracted from upstream relay-runtime
tests into `tools/golden-traces` (30 total), each with `upstream`
file+test metadata in `scenarios.json` and its trace. Areas: GC/retention
(double-retain, subscription-not-root, GC during optimistic), optimistic
publish/rollback (network-error rollback, overlapping out-of-order,
@deleteRecord rollback), connection merge (insert-before/unknown cursor,
@appendEdge existing-node dedupe, unknown-cursor page skip + null
endCursor), missing/absent (absent-fields-preserve = Loop8 L8-2,
missing linked record, plural nulls), reader conditions
(condition-missing check, type-refinement + typename change,
@required bubble to fragment, invalidation stale, client-fields absent).
Vocabulary extensions (both generator and replay): `unsubscribe`,
`resolveMutation.networkError`, `invalidateRecord`/`invalidateStore`
local ops, lookup-error capture (`lookupError: true`, unexercised by
this batch — @required THROW bubbles to the fragment boundary with
current artifacts), `__invalidated_at` dropped from store dump
(epoch counter; availability still compared).

- [x] 13/18 replay green outright; JS generation of all 30 traces
  0.8s. One harness bug fixed: @catch(to: RESULT) snapshot values
  canonicalized from Kotlin `RelayResult.Ok/Err` to the JS
  `{ok, value}` / `{ok: false, error}` shape; mutation result
  snapshot now uses the pending mutation's own local root (overlapping
  out-of-order resolves) and is null on network error, matching JS
  onError. Replay also prints every divergence (JUnit console
  truncates assertion messages to a few lines, which hid most diffs
  in early pilot runs). Two scenarios were
  initially vacuous and fixed before
  landing: @required null name was overwritten by the author record
  with the same id in the same payload; subscription-root GC
  expectation was wrong (JS collects everything unretained despite an
  active fragment subscription — Kotlin already matched).
- [~] Divergences found, recorded as `knownDivergence` markers (replay
  tolerates only the recorded diff patterns and fails if the
  divergence stops reproducing), not fixed in pilot scope:
  (1) unretained `check()` after invalidateRecord + republish — JS
  stays `stale` (fetch epoch only for retained operations), Kotlin
  `available` (republish clears the stale mark); the retained variant
  agrees. Aligning means adopting JS's retained-operation epoch model
  in `RelayStore.check`. (2) @required(THROW) — Kotlin throws at read
  (loop6 deliberate), JS bubbles null to the fragment boundary with a
  fieldError. (3) unknown-cursor connection page — Loop8 atomic
  rejection vs JS orphan edge clones + edge-index advance; edges
  list/pageInfo match. (4) GC subscriber rooting (2 scenarios) —
  Kotlin roots active subscribers' seen records (item 18 deliberate),
  JS `_collect` roots only retained operations.
- Cost: ~12min wall total for the batch (measured) (selection/mapping manual;
  payload construction via scripted helpers reusing existing fixture
  artifacts; generation + replay fully scripted; preflight --changed
  ~98s). Marginal ~0.7min/scenario when batched by area and existing
  artifacts suffice. No new fixture artifacts were needed; scenarios
  needing new GraphQL shapes would add fixture + JS artifact +
  nodeJson regeneration per shape.
- Automation assessment: upstream test -> scenario is semantic
  translation, not mechanical extraction. Assertions (store dump,
  snapshot, notifications, availability) map onto the trace format
  well; setup maps where it uses execute/commitUpdate/retain/GC, but
  commitPayload/updater functions, @defer/@stream/@match/@module,
  live resolvers, timers, and React-hook tests have no step-vocabulary
  equivalent. Upstream corpus is ~1,400 `it()`s in 113 files; the
  store-level extractable subset is roughly 300-400. Projected cost
  at pilot rates: 6-10h agent time plus divergence triage (pilot:
  5 known-divergence scenarios (4 causes) + 2 vacuous-scenario fixes per 18).
- Recommendation: scale selectively by area (connection, optimistic/
  publish-queue, GC/retain, check/invalidation next), 30-50 scenarios
  per batch, rather than attempting full-corpus extraction.

## Golden-trace batch 2 — next 30 upstream scenarios (2026-12-21)

30 `batch2-*` scenarios extracted in the pilot's recommended order
(60 total), each with `upstream` file+test metadata: connection 9
(duplicate-node page dedupe, duplicate cursors, null cursors, endCursor
from pageInfo, pageInfo defaults, null server record deletes handle,
nested User.posts pagination, insertEdgeAfter cursor variants +
insertEdgeBefore no-cursor, deleteNode missing/existing/again),
optimistic/publish-queue 8 (updater-only revert, global/local
invalidation inside optimisticUpdater, dispose reverts, rebase same
value across two optimistic updaters, rollback after updater commit,
@deleteRecord success, partial-data GraphQL errors), GC/retain 7
(retain/release, partial cleanup with two operations, re-retain after
dispose, holdGC pause, release-buffer eviction at
`gcReleaseBufferSize: 1`, deleted-record notify, retained connection
pagination), check/invalidation 6 (missing-then-available, global
invalidation before write, updater invalidation after payload, refetch
missing, other operation unaffected, global invalidation with missing
data). Vocabulary extensions in both generator and Kotlin replay:
`disposeMutation` (JS disposable dispose / Kotlin job cancel),
`holdGC`/`releaseGCHold` (replay models scheduleGC deferral; manual
Kotlin `gc()` still runs immediately by design),
`optimisticUpdaterOps`/`updaterOps` on `beginMutation` and mutation
`execute` with `optimisticResponse` now optional, and scenario-level
`storeOptions.gcReleaseBufferSize` carried into the trace. Nested
connection needed `FixturesUserPostsQuery` +
`FixturesUserPostsPaginationQuery` nodeJson fixtures, extracted from
the committed fork Kotlin artifacts by the documented procedure; no
new GraphQL shapes. Non-vacuity was checked against the JS traces
before replay: 4 scenarios initially did not exercise their assertion
(nested pagination payload shape, pageInfo-defaults pagination skipped
on null endCursor, optimistic-invalidation check reading the appended
edge's missing fields, refetch-missing defeated by absent-field
preservation) and were redesigned; one planned scenario
(stale-record-unreachable checks missing) does not reproduce with the
fixture artifacts (JS reports stale) and was replaced.

- [x] 29/30 replay green after fixes; 23/30 green outright on first
  replay. Two real parity bugs found and fixed TDD (regression tests
  in `RelayStoreInvalidationAndCacheTest` first, red: 3 new tests +
  golden replay failing; green: runtime suite 415/415):
  (1) `check()` returned MISSING ahead of STALE — relay-runtime
  returns stale for a global invalidation newer than the operation
  write before running DataChecker, and record invalidation likewise
  precedes missing (`getAvailabilityStatus`). `checkAvailabilityLocked`
  now evaluates staleness first; the one existing test encoding the
  opposite policy (`missingBeatsStale`) was updated to upstream
  semantics. (2) `invalidateRecord` inside an optimistic updater
  marked the record stale during the optimistic layer — relay-runtime
  drops invalidation IDs marked during optimistic updates
  (`RelayPublishQueue._applyUpdates`), as it does `invalidateStore`.
  Optimistic overlays now drop invalidation marks the layer added
  (both the apply-time candidate and rebuild paths), preserving marks
  the base record already carried.
- [~] 1 knownDivergence: `batch2-gc-deleted-record-notify` — Kotlin GC
  roots the active subscriber's seen records (item 18 deliberate),
  keeping the deleted record's tombstone so the snapshot stays
  `isMissingData: false` after GC; JS sweeps it and reports missing.
  Same cause as the pilot GC-subscriber-rooting divergence; store
  contents match. Marker tolerates only
  `snapshots.card.isMissingData` and fails if it stops reproducing.
- Cost: ~21min wall total including two TDD fix cycles and three
  `preflight --changed` runs (~100s each, kotlinc recompile of the
  runtime dominates); scenario authoring+generation itself was
  scripted helpers reusing fixture artifacts, JS generation of all 60
  traces ~1s. Marginal rate stays ~0.7min/scenario at this batch size
  when no new GraphQL shapes are needed; divergence triage was 3
  causes per 30 (2 fixable bugs, 1 known deviation).
- Next batch recommendation: reader/normalizer area next
  (RelayReader/RelayResponseNormalizer/DataChecker upstream tests:
  aliased fields, plural linked fields, inline-fragment type
  refinement edges, @catch/@required variants, absent/null field
  handling), then subscription/execute area; connection and
  optimistic/publish-queue are now comparatively saturated at the
  store level. Remaining known divergences unchanged from pilot
  (unretained-check epoch model, @required THROW, unknown-cursor
  orphan edges, GC subscriber rooting).

## Persisted query manifest consumption (2026-12-21)

- [x] `persistConfig` consumed as-is (format verified against the
  fork compiler source read-only + real
  `@palindrom615/relay-compiler@21.0.1-kotlin.1` runs): local
  `{ file, algorithm: MD5|SHA1|SHA256, include_query_text }` writes
  the manifest as a JSON object mapping persisted id -> operation
  text (sorted keys, pretty, trailing newline); artifacts carry
  `params.id` with `params.text = null` unless `include_query_text`.
  Remote `{ url, params, headers, concurrency, includeQueryText }`
  POSTs `text` + params and writes no file. Missing local manifest
  file makes the compiler reject the config; a corrupt one is
  silently discarded by its local persister.
- [x] Plugin: `persistConfig` auto-read (JSON, JS literals, node
  evaluation), relative manifest path rebased against the config
  directory in the merged config (previously resolved against the
  compiler working directory), manifest created as `{}` when missing
  and validated fail-fast when corrupt, tracked as a compiler-task
  input, `relay.persistedQueryManifestFile` override (JS configs must
  match). Runtime: `PersistedQueryManifest.parse/of/resolve` +
  `persistedQueryManifest` on codec/HTTP/WS/builder/OkHttp/iOS
  factories; text-only -> `doc_id`, id-only -> recovered text for
  `ID_AND_QUERY`/APQ retry, unknown falls back unchanged. APQ
  SHA-256 (loop6) unchanged.
- [x] TDD: red first (runtime + plugin suites failed to compile on
  the new API), green after: runtime 424/424 (9 new manifest tests
  against the real compiler-generated fixture at
  `tools/relay-compiler-fixtures/persisted/`, manifest byte-identical,
  regeneration checked in preflight), gradle-plugin unit 46/46
  (7 new), okhttp 8/8. BCV dumps + api-surface regenerated.
- [~] CI-only: TestKit end-to-end plugin run with persistConfig,
  configuration-cache reuse with the manifest input, iOS compile of
  the new factory parameter, Gradle apiCheck.
## Golden-trace batch 3 — reader/normalizer & subscription/execute (2026-12-21)

30 `batch3-*` scenarios extracted from upstream relay-runtime v21.0.1
tests (90 total), each with `upstream` file+test metadata:
reader/normalizer/DataChecker 19 (missing/absent 3: deleted root,
unfetched root, absent-vs-explicit-null overwrite; abstract/inline
fragment 4: union all-variants, non-implementing interface not missing,
missing abstract discriminator, inline fragment under `@include` on
interface; `@include`/`@skip` & aliases/args 3: `@skip` vs `@include`,
null/unset condition variables, aliases/literal args/defaults/enums/custom
scalars; plural/linked 3: plural linked/scalar overwrite & nulls, empty
plural & missing item, linked null -> incomplete -> populated -> deleted;
client extension 3: missing client fields still available, client field
inside inline fragment, client-extension update & clear; `@required`/
`@catch` 3: `@required(LOG/NONE)` bubbling, `@catch(to: RESULT)` linked
error/ok/clean-null, `@catch(to: RESULT)` scalar error/recovery) and
subscription/execute 11 (subscription 6: updater commits & notifies,
dispose ignores later payloads, multi-payload sequential updates,
network error after payload, GraphQL partial-data error, empty immediate
complete; execute 5: network error preserves store, empty-data response
preserves store, OperationTracker idle/complete/error lifecycle,
in-flight query dedup shared fetch, in-flight dedup leader cancellation).
Vocabulary extensions in both generator and Kotlin replay (all 60 prior
traces verified byte-identical): `networkError` on `execute` and
`subscription`, `updaterOps` on `subscription`, live subscription steps
(`beginSubscription`/`nextSubscription`/`completeSubscription`/
`errorSubscription`/`disposeSubscription`), live query/dedup steps
(`beginQuery`/`resolveQuery`/`cancelQuery`), and `checkOperationTracker`.
10 additional `nodeJson` fixtures (`FixturesHardening*`, `FixturesLoop8*`,
`FixturesSemantic*`, `FixturesFeatured_posts`) were extracted from the
committed `__generated_kotlin__/` artifacts; no new GraphQL shapes were
needed. Non-vacuity was audited against the JS traces before replay: 2
scenarios were redesigned (deleting a plural item produces a tombstone
which DataChecker treats as null/available, so missing-item was switched
to an omitted scalar field; nested `[[Post]]` matrix is flattened as 1D
by JS normalizer, so plural overwrite was switched to 1D plural linked +
scalar fields).

- [x] 28/30 replay green after fixes; 23/30 green outright on first
  replay. One real parity bug found and fixed TDD (regression test
  `GraphQLErrorPolicyTest.republishingFieldWithoutErrorsClearsStoredFieldErrors`
  first — red: `AssertionError` on non-null & clean-null republish; green:
  runtime suite passing + golden replay 90/90):
  (1) Stored `__errors` were never cleared when a field was republished
  without errors. `RelayResponseNormalizer` / `StreamingJsonNormalizer`
  normalized into an `OverlayRecordSource` copy still carrying the base
  record's `__errors`, and `RelayStore.mergeLocked` both re-wrote
  `incoming.fields["__errors"]` after clearing it and skipped clearing
  on clean-null republishes. Both normalizers now call
  `record.clearFieldError(storageKey)` on every normalized field write
  (before `applyFieldErrors` adds errors for the current response), and
  `RelayStore.mergeLocked` clears `target.__errors[fieldKey]` for every
  merged field absent from `incoming.__errors`.
  Harness canonicalization fix: `GoldenTraceReplayTest` now canonicalizes
  `RelayResult.Err` to `{ok: false, errors: [{}]}` matching JS
  relay-runtime 21.0.1 (previously `{ok: false, error: {message}}`,
  unexercised by prior batches).
- [~] 2 `knownDivergence` markers:
  (1) `batch3-catch-result-scalar-error-and-ok` (existing cause #2 —
  `@required(THROW / DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD)`
  throws at read time in Kotlin vs JS null bubble; scoped strictly to
  step 2 `outputs.result`, while the subscribed `FixturesSemantic_user`
  `@catch(to: RESULT)` snapshot and step 3 recovery both match).
  (2) `batch3-reader-aliases-literals-defaults` (**new cause #5 — fork
  compiler finding**): `@palindrom615/relay-compiler@21.0.1-kotlin.1`
  double-escapes `\"` and `\\` inside `nodeJson` string literals
  (`defaultValue` and precomputed `storageKey` on
  `FixturesHardeningQuery`), producing mismatched storage keys on
  `client:root.hardening(...)`; store values, reader snapshots, and
  `check()` availability all match. Fix belongs in the fork compiler repo
  (`relay-codegen` Kotlin JSON printer).
- [~] Additional ABI-affecting finding recorded (not fixed in batch 3
  scope): `ReaderFragment` (public `data class`) does not carry top-level
  `abstractKey`, so `RelayReader.read()` does not mark `isMissingData =
  true` when an abstract fragment (e.g. `on Node`) is read against a
  record lacking its `client:__type:<Type>` discriminator.
- Cost: ~13.1min wall total (~0.44min/scenario) including upstream
  v21.0.1 test survey, 10 `nodeJson` fixture extractions, harness
  vocabulary extensions, non-vacuity audit, TDD fix cycle, Gradle test +
  BCV `apiCheck`, and `npx` fork-compiler regen byte-identity check.
- Next batch recommendation: `@defer`/`@stream` incremental delivery
  (using `SplitQuery` + new incremental fixtures if needed), client-edge
  & resolver edge cases (missing targets, null models, plural weak
  edges), and `RelayStore` missing-field handlers / `QueryResponseCache`
  TTL semantics.
