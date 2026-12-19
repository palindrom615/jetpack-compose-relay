# Official relay-compiler reuse

GraphQL compilation is done by the **official Meta `relay-compiler`**, pinned
to **21.0.1** (matching the React Relay v21.0.1 parity baseline). This project
does not reimplement GraphQL document parsing, validation, or transforms.

## Pipeline

```
schema.graphql + src/*.js (graphql literals) + relay.config.json
        |
        v
official relay-compiler 21.0.1          <- validation + transforms:
        |                                  @connection/@refetchable expansion,
        v                                  @arguments inlining, @required/@catch
__generated__/*.graphql.js               lowering, declarative-mutation handle
        |                                  fields, operation text, hash/cacheID
        v
relay-compiler-adapter                  <- artifact extraction/parsing,
        |                                  Kotlin code generation
        v
generated Kotlin (typed data classes, FragmentRef, ConcreteRequest AST)
```

Entry points:

- Gradle: `generateRelayKotlin` runs the compiler by default
  (`relay.runRelayCompiler = true`, `relay.compilerCommand` defaults to
  `npx --yes relay-compiler@21.0.1`; set it to
  `listOf("./node_modules/.bin/relay-compiler")` for a project-local pin, and
  `relay.compilerConfigFile` / `relay.compilerWorkingDirectory` /
  `relay.compilerTimeoutSeconds` as needed). Set `runRelayCompiler = false`
  only for pre-generated/committed artifacts.
- Programmatic: `RelayCompilerRunner.compileAndGenerate(...)` (primary path)
  or `generateKotlinFromArtifacts(...)` for existing artifacts.
  `runCompiler` captures compiler output, enforces a timeout, and throws
  `RelayCompilerException` with command/exit-code/output on failure.

## What remains Kotlin-side, and why

| Piece | Why it cannot be the compiler's |
| --- | --- |
| Artifact extraction/parsing (`JsArtifactExtractor`, `RelayArtifactParser`) | relay-compiler emits JS modules (shared `vN` IIFE vars, `(vN/*:: as any*/)` casts, `node.hash`, `metadata.refetch.operation = require(...)`); something must evaluate that shape and map it onto `relay-runtime` AST types. Unknown selection/argument kinds fail fast. |
| Kotlin code generation (`KotlinCodeGenerator`) | The compiler's type generation targets JS/Flow/TS; typed Kotlin data classes, `FragmentRef` data masking, and sealed polymorphic hierarchies are generated here from the compiler's reader AST. |
| Schema SDL parsing (`GraphQLSchemaParser`) | Only for what artifacts do not carry: field types for typed codegen, enum/input types, abstract-type possible types. No validation — the compiler already validated documents against the same schema. |
| Runtime handle storage keys etc. | Must match the compiler's emitted names (e.g. reader field `__<key>_connection`); verified against real output, see fixtures. |

## Fixtures & provenance

`tools/relay-compiler-fixtures/` pins `relay-compiler@21.0.1` exactly
(`package.json` + `package-lock.json`; `node_modules/` gitignored) with a
schema/document set covering query/fragment/mutation, `@connection`,
`@refetchable`, `@arguments`/`@argumentDefinitions`, `@include`/`@skip`,
`@required`, `@catch`, `@appendEdge`/`@deleteRecord`, `@relay(plural: true)`,
and inline fragments on interface/union. The committed
`__generated__/*.graphql.js` files are unmodified compiler output.

Regenerate (requires Node.js + npm registry access):

```bash
tools/relay-compiler-fixtures/regenerate.sh
# = cd tools/relay-compiler-fixtures && npm ci && ./node_modules/.bin/relay-compiler
```

Adapter tests consume these artifacts directly
(`RelayCompilerArtifactFixturesTest`, `OfficialCompilerEndToEndTest`), and
`RelayCompilerRunnerTest` re-runs the pinned compiler through the runner and
requires byte-identical output when `node_modules` is installed.

## Golden traces (runtime parity)

`tools/golden-traces/` pins official `relay-runtime@21.0.1` and records
canonicalized semantic traces by executing scripted scenarios against the
real compiler artifacts above (query, fragment update, pagination merge,
mutation optimistic/rollback, subscription, local update, GC/retain,
GraphQL errors, `@include`/`@skip`, connection handlers).
`GoldenTraceReplayTest` replays the same inputs through the Kotlin runtime
and diffs store dump, reader snapshots, notifications, and availability.
Regenerate with `tools/golden-traces/regenerate.sh`
(`npm ci` + `node generate-traces.js`); see `tools/golden-traces/README.md`
for the trace format and canonicalization rules. React rendering/Suspense
timing and object identity are out of scope.
