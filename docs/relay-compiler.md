# Kotlin relay-compiler fork

GraphQL compilation and Kotlin code generation are done by a **Relay
compiler fork**: Relay **v21.0.1** (matching the React Relay v21.0.1
parity baseline) plus a `kotlin` language target. The official Meta
`relay-compiler` cannot emit Kotlin, and this project no longer
reimplements artifact parsing or code generation in Kotlin — the
`relay-compiler-adapter` module was deleted in loop9. The fork lives
in the `kotlin-language` branch of the Relay fork repository and is
distributed as the single npm package
**`@palindrom615/relay-compiler@21.0.1-kotlin.4`** (see
[Binary distribution](#binary-distribution)).

## Pipeline

```
schema.graphql + documents (graphql literals in JS/TS/Kotlin)
        + relay.config.json
        |
        v
relay-gradle-plugin generateRelayKotlin   <- merges/validates config,
        |                                  invokes the fork compiler
        v
fork relay-compiler (language: "kotlin") <- validation + transforms:
        |                                  @connection/@refetchable expansion,
        v                                  @arguments inlining, @required/@catch
<Name>.graphql.kt + RelaySchemaTypes.kt  lowering, declarative-mutation
        |                                  handle fields, operation text,
        v                                  hash/cacheID, Kotlin typegen
Kotlin source sets (commonMain/main)      <- typed <Name>_Data /
                                             <Name>_Variables, artifact
                                             objects with embedded nodeJson
        |
        v
relay-runtime RelayArtifactJson          <- parses nodeJson lazily into
                                             ConcreteRequest / ReaderFragment
```

Generated artifacts are top-level declarations in `kotlinPackage`:
`<Name>_Data` (plus nested selection classes and `<Name>_Data_parse`
reader-snapshot parsers), `<Name>_Variables` implementing
`RelayVariables<Name>` with `toVariablesMap()` (input objects get
`toVariablesMap()` too; nulls and the enum `UNKNOWN__` fallback are
omitted, matching JS `undefined` behavior), `<Fragment>_Key`
interfaces implemented directly by the first unconditional spread's
Data class (additional/conditional spreads become `<Fragment>_ref`
properties, since Kotlin rejects implementing multiple
`FragmentRef<TData>` instantiations), and the artifact object itself
(`RelayQuery`/`RelayMutation`/`RelaySubscription`/`RelayFragment`,
`RelayRefetchableFragment`/`RelayPaginationFragment` for
`@refetchable`/`@connection`) carrying `hash`, `nodeJson`, a lazy
`request`/`fragment` parsed by `RelayArtifactJson`, and `parseData`.
Artifacts selecting Relay Resolver fields also carry typed
`register<Field>Resolver(registry) { dep, args -> ... }` helpers
(dep = the root fragment's typed `Data`, or the client type's
`ResolverData`; strong client types get `register<Type>ModelResolver`)
and selection-limited `<Artifact>_<Type>_ResolverData` model classes
for object-returning resolvers, since
`@palindrom615/relay-compiler@21.0.1-kotlin.4`. The raw
`RelayResolverRegistry.register(parentType, fieldName)` form remains
as an escape hatch; see docs/client-extensions-and-resolvers.md.
Enums and input objects are emitted once in `RelaySchemaTypes.kt`,
together with `RelayPossibleTypes` (+ `register()`) when the schema
has abstract types. This replaces the pre-loop9 nested shape
(`FeedQuery.Data`, `FeedQuery.Variables`) — a breaking change for
call sites, mechanical to migrate (`FeedQuery_Data`,
`FeedQuery_Variables`).

Kotlin `nodeJson` is strict JSON enriched by the fork where the JS
artifact shape loses information the runtime needs: custom-scalar
fields carry `concreteType`, abstract inline fragments carry
`possibleTypes`, and SDL field-level `@throwOnFieldError` is
preserved per field. JS/TS/Flow artifacts from the same compiler are
unchanged upstream output.

## Gradle plugin

One cacheable task, `generateRelayKotlin` (the old `runRelayCompiler`
task is gone; the `relay.runRelayCompiler` *property* remains). It
owns `relay.outputDirectory` (default
`build/generated/source/relay/kotlin`), wired into KMP `commonMain`,
Kotlin JVM `main`, and Kotlin Android `main`, ordered before every
`compile*Kotlin*` task, and configuration-cache compatible (no
`Project` access at execution time; conventions are lazy file
trees/providers).

Compiler invocation, in precedence order:

1. `relay.compilerBinary` — explicit fork binary file.
2. `RELAY_COMPILER_BINARY` environment variable — same, tracked by
   the configuration cache via a provider.
3. `relay.compilerCommand` — default
   `listOf("npx", "--yes", "@palindrom615/relay-compiler@21.0.1-kotlin.4")`;
   point it at a project-local pin
   (`listOf("./node_modules/.bin/relay-compiler")`) when the fork is
   in your `package.json`.

A binary from (1)/(2) must exist and be executable; failures name
the property/variable, the npm package, and the local-build path
(`cd compiler && cargo build -p relay` in the fork, then
`compiler/target/debug/relay`). `relay.compilerTimeoutSeconds`
(default 300) bounds the process; output is captured and included
in failure messages. Previous artifacts are staged aside before the
compiler runs and restored on failure, stale generated files
(renamed operations, legacy adapter outputs recognized by their
header/manifest) are removed on success, and hand-written files
sharing the output directory are never touched.

`relay.compilerInputs` defaults to `relay.config.json` / `.js` /
`.cjs` / `.mjs`, `package.json`, `package-lock.json` / `yarn.lock` /
`pnpm-lock.yaml`, and JS/TS/Kotlin/GraphQL sources anywhere under
`relay.compilerWorkingDirectory` (`node_modules`/`build`/`.git`/
`__generated__`/`__generated_kotlin__`, the artifact directory, and
the output directory excluded), so document/config/lockfile changes
— including Kotlin `graphql("""...""")` documents — re-run the
compiler in non-`src/` layouts too. Replace it with
`compilerInputs.setFrom(...)` for monorepos where that scan is too
broad. `relay.schemaFile` / `relay.clientSchemaFiles` are tracked
inputs as well, so schema edits re-run the compiler.

Set `relay.runRelayCompiler.set(false)` only for pre-generated
artifacts: `.graphql.kt` files committed in `relay.artifactDirectory`
are synced into the output directory (validated in place when both
directories coincide) and no compiler runs.

### Config handling: merge (JSON) / validate (JS)

The plugin must guarantee `language: "kotlin"`,
`kotlinPackage = relay.packageName`, and artifacts landing in the
output directory, without editing the user's config file:

- **JSON config** (`relay.config.json`, or a `package.json` `relay`
  key): the user object is preserved verbatim (`src`, `schema`,
  `schemaExtensions`, `customScalarTypes`, `kotlinComposeImmutable`,
  feature flags, …) except the three fields above, which are
  overridden, and known path fields (`src`, `schema`,
  `schemaExtensions`, `customScalarTypes.*.path`), which are rebased
  to absolute paths. The merged config is written under the build
  directory (`build/generated/source/relay/relay.config.json`) and
  passed to the compiler. Rebasing is required because the compiler
  resolves config-relative paths against its working directory, not
  the config file's directory (verified against the fork binary);
  relative paths inside *unknown* config fields are not rebased —
  declare those absolute.
- **JS config** (`relay.config.js` / `.cjs` / `.mjs`): cannot be
  merged without executing/rewriting user code, so it is validated
  instead. It must declare `language: 'kotlin'`,
  `kotlinPackage: '<relay.packageName>'`, and a resolvable
  `artifactDirectory` as plain string literals (or dynamic values
  resolved via the `relay.evaluateJsRelayConfig` opt-in); the
  compiler writes to that `artifactDirectory` and the task syncs
  the `.graphql.kt` artifacts into the output directory. Any
  mismatch fails with the exact lines to add. Converting to
  `relay.config.json` gets automatic merging.
- **No config found**: a minimal config is synthesized from the DSL
  when `relay.schemaFile` is declared (`src` = compiler working
  directory, `schemaExtensions` from `relay.clientSchemaFiles`);
  otherwise the task fails naming the `relay.config.json` to create.
- **Multi-project** (`projects: { ... }`) configs are rejected with
  guidance: which project the Gradle module corresponds to is
  unknown. Point `relay.compilerConfigFile` at a single-project
  config, or commit pre-generated artifacts with
  `runRelayCompiler=false`.

Relay config auto-read (loop6 L6-6) still applies: `schema`,
`artifactDirectory`, and `schemaExtensions` from the config become
the conventions for `relay.schemaFile`, `relay.artifactDirectory`,
and `relay.clientSchemaFiles` (paths resolved relative to the
config file; explicit DSL values override;
`relay.readRelayConfig.set(false)` disables the conventions — the
config is still located and parsed for merge/validation, but JS
configs are still only *executed* with the
`relay.evaluateJsRelayConfig.set(true)` opt-in, in a node child
process with a 10s timeout, never during configuration of unrelated
tasks). When a config exists, its `schema`/`schemaExtensions` win
for the compiler itself; the DSL properties are input-tracking and
synthesized-config inputs.

`:sample-app` keeps the real end-to-end sample pipeline:
`relay/SampleViewer.js` documents + `relay/schema.graphql` ->
committed fork artifacts in `relay/__generated__/*.graphql.kt`
(`relay.config.json`: language kotlin, `kotlinPackage`
`io.github.palindrom615.relay.sample.generated`, `customScalarTypes`
`DateTime=kotlin.String`), wired into commonMain and used by
`SampleGeneratedDemo.kt` / `SampleGeneratedDemoTest`. A TestKit test
syncs the committed artifacts through the plugin
(`runRelayCompiler=false`) and asserts byte-identity. The plugin is
not applied inside `:sample-app` itself because Gradle 9 forbids a
sibling subproject on the buildscript classpath; external users
apply `id("io.github.palindrom615.relay")` from the plugins block. Note the sample
layout (committed artifacts inside a compiled source directory) is
only safe because the plugin does not also run there — with the
plugin active and `runRelayCompiler=true`, do not also compile a
committed artifact directory, or declarations duplicate.

### Removed DSL (breaking)

- `relay.scalarTypes` -> relay.config `customScalarTypes`
  (e.g. `"DateTime": "kotlin.String"`; unmapped scalars type as
  `Any`/`Any?`. Mapped values decode through a registered runtime
  `ScalarCodec` — an undecodable raw value fails `parseData` with
  guidance instead of silently nulling — and encode via
  `toString()`).
- `relay.composeImmutable` -> relay.config
  `"kotlinComposeImmutable": true` (annotates generated data
  classes `@androidx.compose.runtime.Immutable`; opt-in, default
  off, same Compose-dependency caveat as before).
- `relay.resolverSourceFiles` -> gone; the compiler reads Relay
  Resolver docblocks from the document sources itself.
- The adapter CLI and `RelayCompilerRunner` programmatic API are
  gone with the module; run the fork binary / npm package directly
  for non-Gradle generation.

### Known generated-code gaps

- `@alias(as: ...)` conditional spreads
  (`AliasedInlineFragmentSpread`) still have no runtime reader AST
  kind and fail fast in `RelayArtifactJson`.
- Keyword-named GraphQL fields/aliases/enum values/input
  fields/variables are backticked; nullable enums parse to null
  (only unknown values map to `UNKNOWN__`); schema
  list/singular nullability is reflected in typed fields.

## Semantic nullability, `@throwOnFieldError`, `@required` actions

Verified against relay-compiler/relay-runtime 21.0.1 (loop6
L6-4/L6-5; fixtures in `FixturesSemantic.js`):

- `@throwOnFieldError` is a compiler built-in on
  `QUERY | FRAGMENT_DEFINITION` (do not redeclare it in your schema —
  that is a duplicate-definition error, and using it on a field
  selection fails validation). It lowers to artifact fragment
  `metadata: {throwOnFieldError: true}` and is stripped from the
  operation text. At read time, any field under the annotated
  query/fragment that carries a stored GraphQL error throws
  `FieldErrorException` ("Relay: Unexpected response payload - check
  server logs for details.", matching relay-runtime) instead of
  reading as null. `@catch(to: RESULT|NULL)` still converts field
  errors to `RelayResult.Err` / null, with or without
  `@throwOnFieldError`. Errors accompanying non-null partial data and
  list-element errors do not throw — the same cases relay-runtime
  does not throw for, because field errors are only stored for null
  field values.
- `@semanticNonNull(levels: [Int] = [0])` on a field definition is
  schema-side only. The fork honors the levels in Kotlin typegen
  **only** under `@throwOnFieldError` — the annotated levels type as
  non-null (`labels: [String] @semanticNonNull(levels: [0, 1])` is
  `List<String>`, levels `[0]` is `List<String?>`), including fields
  nested under linked fields and inline fragments — exactly like the
  compiler's TypeScript typegen. Without `@throwOnFieldError` the
  annotation is ignored and the field stays nullable. A null at an
  annotated level with no field error passes through relay-runtime
  (a type-level lie); Kotlin cannot hold it in a non-null property,
  so generated `parseData` throws naming the field instead.
  `@catch(to: NULL)` and `@include`/`@skip` keep the property
  nullable and a null stays null.
- A field definition annotated `@throwOnFieldError` in SDL is ignored
  by upstream relay-compiler; the fork enriches it into Kotlin
  `nodeJson` as a per-field flag, so such a field throws
  `FieldErrorException` on a stored error even without the
  query/fragment annotation.
- `@required(action:)` types the property non-null for **every**
  action. At read time: `THROW` (and
  `DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD`, which the
  compiler lowers to plain `THROW` in artifacts) throws
  `RequiredFieldMissingException` with the response-key path and
  owner; `LOG` emits `RelayLogEvent.MissingRequiredField(fieldPath,
  owner)` through the environment `RelayLogger` (the
  `relayFieldLogger` equivalent) and the parent object reads as null;
  `NONE` nulls the parent silently. With no logger configured, `LOG`
  still nulls the parent, silently — no dev-mode configuration error
  like relay-runtime's. Generated `parseData` on raw data that
  bypassed the reader throws `RequiredFieldMissingException` for
  THROW and an `IllegalStateException` naming the action for
  LOG/NONE (unreachable through a store snapshot, where the reader
  has already nulled the parent).

## Binary distribution

The fork is distributed as **one npm package**,
`@palindrom615/relay-compiler`, mirroring upstream's single-package
layout: per-platform binaries (`linux-x64`, `linux-arm64`,
`macos-x64`, `macos-arm64`, `win-x64`) inside the package plus a
`cli.js` shim that spawns the matching binary and forwards
arguments (so `npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4
<config>` and a direct binary invocation take the same positional
config argument). One package (rather than per-platform optional
dependencies) keeps the Gradle default command and version pin
trivial and matches how upstream ships `relay-compiler`; the cost
is a larger tarball carrying all five binaries. The version is a
prerelease of the upstream base (`21.0.1-kotlin.4`): the Kotlin
target is fork-only and not intended for upstream.

Until the package is published, the default `npx` command cannot
resolve it — use `relay.compilerBinary` / `RELAY_COMPILER_BINARY`
with a locally built fork binary, or commit pre-generated artifacts
with `runRelayCompiler=false`. The plugin's failure messages say
exactly this.

Publish steps (maintainer):

1. Push the fork's `kotlin-language` branch.
2. Tag `kotlin-v21.0.1-kotlin.4` and push the tag. The fork's
   GitHub Actions workflow builds the five platform binaries
   (matrix mirroring upstream `build-compiler`), assembles the
   package (`packages/relay-compiler/scripts/assemble.sh` stages
   binaries into the package; platform binaries are build
   artifacts, never committed), verifies with `npm pack --dry-run`,
   and publishes on `kotlin-v*` tags.
3. Provide an `NPM_TOKEN` repository secret with publish access to
   the `@palindrom615` scope (package `publishConfig.access` is
   `public`), or publish manually: assemble the binaries, then
   `npm login` + `npm publish --access public` from
   `packages/relay-compiler`. Enable npm provenance
   (`--provenance` with the workflow's OIDC token) when publishing
   from CI so consumers can verify the tarball came from the fork
   repository workflow.
4. After publishing, verify the Gradle default path end-to-end
   (`npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4` on the
   sample/fixtures configs produces byte-identical artifacts) —
   until then that path is unproven and the binary override is the
   supported route.

## Fixtures & provenance

`tools/relay-compiler-fixtures/` pins official `relay-compiler@21.0.1`
exactly (`package.json` + `package-lock.json`; `node_modules/`
gitignored) with a schema/document set covering
query/fragment/mutation, `@connection`, `@refetchable`, `@arguments`/
`@argumentDefinitions`, `@include`/`@skip`, `@required`, `@catch`,
`@appendEdge`/`@deleteRecord`, `@relay(plural: true)`, inline
fragments on interface/union, client extensions/Relay
Resolvers/`@inline`, `@throwOnFieldError`/`@semanticNonNull`/
`@required` actions, and `@live`/`@client_polling` (declared in the
fixture schema; polling lowers to `params.metadata.live.
polling_interval`, `@live` alone to no metadata — see
docs/live-polling-and-entrypoints.md). The committed
`__generated__/*.graphql.js` files are unmodified official compiler
output (kept because the golden-trace harness executes them under
relay-runtime JS), and `__generated_kotlin__/*.graphql.kt` +
`RelaySchemaTypes.kt` are unmodified fork output for the same
documents (`relay.config.kotlin.json`, package
`io.github.palindrom615.relay.fixtures.generated`; 45 artifacts + schema types).

Regenerate:

```bash
tools/relay-compiler-fixtures/regenerate.sh
# JS:  npm ci && ./node_modules/.bin/relay-compiler
# Kotlin: "$RELAY_COMPILER_BINARY" relay.config.kotlin.json
#         (or npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4 ...)
```

Preflight compile-checks the Kotlin corpus against the runtime and
verifies Kotlin fixture/sample regeneration is byte-identical, via
`RELAY_COMPILER_BINARY` when set and otherwise via the published
fork package (`npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4`).
There is no silent skip: missing node/npx fails the step; the only
opt-out is explicit `PREFLIGHT_SKIP_KOTLIN_REGEN=1`.
Runtime execution tests (`ForkArtifactsExecutionTest`) run the
fixture operations through the store from committed `nodeJson`
fixtures (`relay-runtime/src/jvmTest/resources/node-json`).

## Golden traces (runtime parity)

`tools/golden-traces/` pins official `relay-runtime@21.0.1` and records
canonicalized semantic traces by executing scripted scenarios against the
real compiler artifacts above (query, fragment update, pagination merge,
mutation optimistic/rollback, subscription, local update, GC/retain,
GraphQL errors, `@include`/`@skip`, connection handlers).
`GoldenTraceReplayTest` (in `relay-runtime` jvmTest, loading artifacts as
fork-compiler `nodeJson` fixtures from
`relay-runtime/src/jvmTest/resources/node-json`) replays the same inputs
through the Kotlin runtime and diffs store dump, reader snapshots,
notifications, and availability.
Regenerate with `tools/golden-traces/regenerate.sh`
(`npm ci` + `node generate-traces.js`); see `tools/golden-traces/README.md`
for the trace format and canonicalization rules. React rendering/Suspense
timing and object identity are out of scope.
