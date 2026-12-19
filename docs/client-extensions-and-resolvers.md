# Client extensions, Relay Resolvers, `@inline`, `useClientQuery`

Parity item 16. The official relay-compiler 21.0.1 remains the source of
truth for validation and transforms; this document describes the Kotlin
model for the three client-only features and its limits.

## Client schema extensions

Declare client-only fields in a client schema file and pass it to the
compiler via `schemaExtensions` in `relay.config.json`:

```graphql
extend type User { isSelected: Boolean }
extend type Query { localCounter: Int }
```

Selections of these fields need no `@client` directive (the compiler
rejects it — extension fields are client fields by construction). The
compiler lowers them to `ClientExtension` selections in both ASTs and
strips them from the operation text. Runtime semantics:

- Server payloads never write client-extension fields (normalizer skips
  them); write them with `commitLocalUpdate`.
- Unwritten client fields read as `null` and never make a snapshot
  missing data.
- For typed generated fields, pass the same SDL to codegen:
  `--client-schema clientSchema.graphql` (CLI, repeatable),
  `clientSchemaFiles` (runner/Gradle `relay.clientSchemaFiles`). It is
  merged with the server schema before codegen.

## Relay Resolvers

JS definition (unchanged — the compiler reads the docblock):

```js
/**
 * @relayField User.greeting: String
 * @rootFragment UserGreeting_user
 */
function greeting(user) {
  const data = readFragment(graphql`fragment UserGreeting_user on User { name }`, user);
  return data.name ? `Hello, ${data.name}` : null;
}
```

The artifact's `resolverModule: require('./Client').greeting` cannot be
called from Kotlin, so implementations are registered explicitly in a
`RelayResolverRegistry`, passed to `RelayStore(relayResolvers = ...)` or
`RelayEnvironment(relayResolvers = ...)`:

```kotlin
val registry = RelayResolverRegistry()
FixturesClientUser_user.registerGreetingResolver(registry) { dep, args ->
    dep?.name?.let { "Hello, $it" }
}
val environment = RelayEnvironment(network, RelayStore(relayResolvers = registry))
```

The generated `register<Field>Resolver` helper (emitted on every generated
fragment/query object that selects the resolver) types the dep argument as
the root fragment's generated `Data` and the return type from the
`@relayField` docblock. Without the helper, register directly by
parent type + field name, or by resolver-module string
(`registry.registerModule("FixturesClient.greeting") { dep, args -> ... }`,
dep is then the root fragment's raw snapshot map). Reading an unregistered
resolver throws `MissingRelayResolverException` with registration guidance
— there is no silent null stub.

For typed fields/helpers, codegen needs the docblock return types (artifacts
do not carry them): pass the JS/TS sources via `--resolver-sources <path>`
(CLI, repeatable; files or directories), `resolverSourceFiles`
(runner/Gradle `relay.resolverSourceFiles`). `RelayResolverDocblocks`
extracts `@relayField Type.field(args): ReturnType` + `@rootFragment` from
the same docblocks the compiler validated; malformed docblocks fail fast.

Differences from JS, by design:

- The dep argument is the root fragment's typed `Data` (or raw map),
  not an opaque fragment ref + `readFragment`.
- Resolver values are computed at read time; there is no live-resolver
  memo record (`__RELAY_RESOLVER__`) in the store. Subscribers are
  notified through the root fragment's seen records.
- Object (output-type) resolver return types are parsed but typed `Any?`
  in generated code and returned as-is at read time; linked resolver
  results (client edges / weak models) are not modeled.
- Generated reader ASTs reference the root fragment's generated object
  (`UserGreeting_user.fragment`), so artifacts must be generated as a set
  into one package (the runner/Gradle path does this).

## `@inline` fragments

`fragment Foo_user on User @inline { ... }` compiles to an
`InlineDataFragment` artifact containing only the name; spreads become
`InlineDataFragmentSpread` reader selections carrying the selections.
Generating a whole artifact directory synthesizes the fragment definition
(type + selections) from its spread sites. Parent `Data` classes implement
the inline fragment's `Key` but do not carry its fields (matching the
relay-runtime snapshot shape); read them synchronously, without
subscribing:

```kotlin
val data = readInlineData(environment.store, FixturesInlineUser_user, viewerRef)
```

## `useClientQuery`

Reads a client-only query (client-extension fields and/or resolvers,
possibly mixed with already-fetched server fields) from the store,
re-rendering on changes, never touching the network:

```kotlin
@Composable
fun Counter() {
    val data = useClientQuery(FixturesClientQuery)
    Text("${data.localCounter}")
}
```

Imperative equivalent: `readClientQuery(environment, query, variables)`.
Unwritten client fields read as `null`; missing *server* fields throw
`IllegalStateException` (there is nothing to fetch — fetch first or select
only client fields).
