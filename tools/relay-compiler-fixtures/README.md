# Relay compiler fixtures

This directory pins the **official Meta `relay-compiler` 21.0.1** (matching the
React Relay v21.0.1 parity baseline) and holds the real artifacts it generates
for a representative schema + document set, plus the same documents compiled
to Kotlin by the **Relay compiler fork** (`language: "kotlin"`, loop9).
Tests consume these committed artifacts instead of hand-crafted imitations of
the artifact shape: the JS artifacts feed the golden-trace harness
(relay-runtime JS executes them), the Kotlin artifacts are compile-checked
against relay-runtime in preflight and executed by runtime tests.

## Layout

- `package.json` / `package-lock.json` — exact pin `relay-compiler@21.0.1`
  (`node_modules/` is gitignored, never committed).
- `schema.graphql` — Node/Actor interfaces, `SearchResult` union, connection
  types, mutation payloads, enum/input/custom scalar, and (loop5 L5-3)
  `directive @live on QUERY` + `directive @client_polling(interval: Int!)
  on QUERY` in the main schema (not the client schema: `@live` emits no
  metadata and is recovered from the operation text, which only retains
  it when declared here).
- `clientSchema.graphql` — client schema extension (parity item 16):
  `User.isSelected/draftNote`, `Query.localCounter`.
- `relay.config.json` — `src: ./src`, `schema: ./schema.graphql`,
  `schemaExtensions: [./clientSchema.graphql]`,
  `language: javascript`, `artifactDirectory: ./__generated__`.
- `relay.config.kotlin.json` — same inputs with `language: kotlin`,
  `kotlinPackage: io.relaykotlin.fixtures.generated`,
  `artifactDirectory: ./__generated_kotlin__`.
- `src/*.js` — GraphQL documents as `graphql` literals (relay-compiler does
  not accept bare `.graphql` documents; those are schema/extensions only).
  Coverage: query/fragment/mutation/subscription, `@connection`, `@refetchable`,
  `@arguments`/`@argumentDefinitions`, `@include`/`@skip`, `@required`,
  `@catch`, declarative `@appendEdge`/`@deleteRecord`,
  `@relay(plural: true)`, inline fragments on interface and union,
  (loop6 L6-4/L6-5, `FixturesSemantic.js`) `@throwOnFieldError` on a
  query and a fragment (lowers to fragment
  `metadata: {throwOnFieldError: true}`; `@semanticNonNull` SDL levels
  on `User.nickname`/`labels`/`semanticBestFriend` carry no JS artifact
  metadata; the fork enriches Kotlin nodeJson with field-level
  `throwOnFieldError` and abstract `possibleTypes` instead), and
  `@required` LOG/NONE/`DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD`
  (the last lowers to plain `THROW` in the artifact), and
  (parity item 11, `FixturesHardening.js`) keyword fields/aliases/enum
  values/input fields, nullable vs non-null enums, custom scalars,
  list/singular nullability, object/list/enum/string variable defaults
  containing `$` and quotes, and literal field arguments. (Parity item 16,
  `FixturesClient.js`) client-extension fields, a Relay Resolver
  (`@relayField User.greeting` + `@rootFragment`, executed by the
  golden-trace harness), and `@inline` fragments. (Loop6 L6-1,
  `FixturesClientEdges.js` + `FixturesLocalProfile.js`) client edges:
  `User.bestFriend: User` and `LocalProfile.friend: User` /
  `SavedFilter.owner: User` edges to server types (`@waterfall`,
  generated `ClientEdgeQuery_*`/`RefetchableClientEdgeQuery_*`
  artifacts), a `@weak` client type `LocalProfile` (model-instance
  fragment + `resolverDataInjector(...)` field resolvers), a strong
  client type `SavedFilter` (model resolver, `SavedFilter__id`), and
  plural weak `Query.profiles`. (Loop8, `FixturesLoop8.js`) inline fragments under `@include`,
  polymorphic fragment spreads, nested linked lists
  (`[[Post!]!]!`/`[[Post]]` on `Query`), plain `__typename`, and a
  client-extension field inside an inline fragment.
  `FixturesLocalProfile.js` is the
  `@relayType ... @weak` type definition the compiler scans; it is not
  executable JS and must never be required at runtime.
- `__generated__/*.graphql.js` — **actual official compiler output**,
  committed. Includes SignedSource tokens, `node.hash`, `params.cacheID`,
  shared `vN` IIFE variables with `(vN/*:: as any*/)` casts, and
  `metadata.refetch.operation = require('./…PaginationQuery.graphql')`.
- `__generated_kotlin__/*.graphql.kt` + `RelaySchemaTypes.kt` — **actual
  fork compiler output** for the same documents (45 artifacts +
  RelaySchemaTypes), committed. Top-level `<Name>_Data` /
  `<Name>_Variables` types, artifact objects implementing the runtime
  contracts with embedded `nodeJson`.
- `regenerate.sh` — provenance: `npm ci` + official compiler for the JS
  artifacts, then the fork (`$RELAY_COMPILER_BINARY` or
  `npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.1`) with
  `relay.config.kotlin.json` for the Kotlin artifacts.

## Regenerating

```bash
tools/relay-compiler-fixtures/regenerate.sh
```

Requires Node.js + npm and network access to the npm registry for `npm ci`
(and for the fork package unless `RELAY_COMPILER_BINARY` points at a locally
built fork binary). Re-running with unchanged inputs produces byte-identical
artifacts in both directories.
