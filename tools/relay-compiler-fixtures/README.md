# Official relay-compiler fixtures

This directory pins the **official Meta `relay-compiler` 21.0.1** (matching the
React Relay v21.0.1 parity baseline) and holds the real artifacts it generates
for a representative schema + document set. The Kotlin adapter
(`relay-compiler-adapter`) consumes these committed artifacts in tests instead
of hand-crafted imitations of the artifact shape.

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
- `src/*.js` — GraphQL documents as `graphql` literals (relay-compiler does
  not accept bare `.graphql` documents; those are schema/extensions only).
  Coverage: query/fragment/mutation/subscription, `@connection`, `@refetchable`,
  `@arguments`/`@argumentDefinitions`, `@include`/`@skip`, `@required`,
  `@catch`, declarative `@appendEdge`/`@deleteRecord`,
  `@relay(plural: true)`, inline fragments on interface and union, and
  (parity item 11, `FixturesHardening.js`) keyword fields/aliases/enum
  values/input fields, nullable vs non-null enums, custom scalars,
  list/singular nullability, object/list/enum/string variable defaults
  containing `$` and quotes, and literal field arguments. (Parity item 16,
  `FixturesClient.js`) client-extension fields, a Relay Resolver
  (`@relayField User.greeting` + `@rootFragment`, executed by the
  golden-trace harness), and `@inline` fragments.
- `__generated__/*.graphql.js` — **actual compiler output**, committed.
  Includes SignedSource tokens, `node.hash`, `params.cacheID`, shared `vN`
  IIFE variables with `(vN/*:: as any*/)` casts, and
  `metadata.refetch.operation = require('./…PaginationQuery.graphql')`.
- `regenerate.sh` — provenance: `npm ci` then
  `./node_modules/.bin/relay-compiler` in this directory.

## Regenerating

```bash
tools/relay-compiler-fixtures/regenerate.sh
```

Requires Node.js + npm and network access to the npm registry for `npm ci`.
Re-running with unchanged inputs produces byte-identical artifacts.
