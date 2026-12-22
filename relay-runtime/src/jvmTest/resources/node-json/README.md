# nodeJson fixtures

Strict-JSON `nodeJson` payloads exactly as emitted by the Relay fork
compiler's Kotlin artifact printer (`relay-codegen`
`Printer::print_*_json`), extracted from the generated
`<Name>.graphql.kt` objects. They are the input
`io.github.palindrom615.relay.runtime.query.RelayArtifactJson` parses at runtime;
the golden-trace replay (`GoldenTraceReplayTest`) and the fork
artifact execution tests (`ForkArtifactsExecutionTest`) load their
artifacts from here.

Provenance (generated 2026-12-21 with the fork `relay` binary,
`language: "kotlin"` config, on copies of the source projects):

- `Fixtures*.node.json`, `ClientEdgeQuery_*.node.json`: from
  `tools/relay-compiler-fixtures` (`src/`, `schema.graphql`,
  `clientSchema.graphql` as schema extension) — the same documents the
  committed official-compiler `.graphql.js` artifacts in
  `tools/relay-compiler-fixtures/__generated__` and the fork Kotlin
  artifacts in `tools/relay-compiler-fixtures/__generated_kotlin__`
  were generated from.
- `SampleViewerQuery.node.json`, `SampleViewer_user.node.json`: from
  `sample-app/relay` + `sample-app/relay/schema.graphql`.
- `SplitQuery.node.json`, `Split_user.node.json`: minimal `@defer`
  project (schema `User { id, name, friend }` / `Query { viewer, node }`,
  `@defer` declared via schema extension) covering reader/normalization
  `Defer` selections, which the fixtures project does not use.

Regenerate by running the fork compiler with a `language: "kotlin"`
config on a copy of the source project and copying each generated
object's `nodeJson` raw-string contents into `<Name>.node.json`
(unescaping Kotlin `${'$'}` template escapes). If the fixture documents
change, regenerate the golden traces and these files together.
