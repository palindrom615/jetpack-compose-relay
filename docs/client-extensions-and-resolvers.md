# Client extensions, Relay Resolvers, `@inline`, `useClientQuery`

Parity item 16. The Relay compiler fork (v21.0.1 + Kotlin target)
remains the source of truth for validation and transforms; this
document describes the Kotlin model for the three client-only
features and its limits.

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
- For typed generated fields, declare the same SDL in
  `schemaExtensions` in relay.config (the plugin auto-reads it into
  `relay.clientSchemaFiles` for input tracking); the compiler types
  client-extension fields from it directly.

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
`RelayEnvironment(relayResolvers = ...)`. Since
`@palindrom615/relay-compiler@21.0.1-kotlin.3` the fork emits a typed
`register<Field>Resolver` helper on every artifact object that selects
the resolver field, plus a per-artifact `<Artifact>_<Type>_ResolverData`
model class for object-returning resolvers (names below are the real
fixture artifacts in `tools/relay-compiler-fixtures/__generated_kotlin__/`).
The helper's `dep` is the root fragment's typed `Data`; `args` stays a
`Map<String, Any?>`:

```kotlin
val registry = RelayResolverRegistry()
// FixturesClientUser_user selects `greeting`; dep is the root
// fragment's FixturesUserGreeting_user_Data (name: String).
FixturesClientUser_user.registerGreetingResolver(registry) { dep, args ->
    dep?.name?.let { "Hello, $it" }
}
val environment = RelayEnvironment(network, RelayStore(relayResolvers = registry))
```

Object-returning resolvers return the generated `ResolverData` class
(selected fields only, with `fromMap`/`toMap`); client-type field
resolvers receive that same class as `dep`, and a strong client type's
model resolver is `register<Type>ModelResolver` taking the id:

```kotlin
// Edge to a server type: return the target's ResolverData (id only).
FixturesClientEdgeUser_user.registerBestFriendResolver(registry) { dep, args ->
    FixturesClientEdgeUser_user_User_ResolverData(id = "u2")
}
// Weak client type: return the model; its fields are resolvers whose
// dep is the model ResolverData.
FixturesClientEdgeUser_user.registerProfileResolver(registry) { dep, args ->
    FixturesClientEdgeUser_user_LocalProfile_ResolverData(
        displayName = dep?.name,
        score = 42,
    )
}
FixturesClientEdgeUser_user.registerDisplayNameResolver(registry) { dep, args ->
    dep?.displayName
}
// Strong client type: the edge returns the id, the model resolver
// materializes the model from it.
FixturesClientEdgeQuery.registerSavedFilterResolver(registry) { dep, args ->
    FixturesClientEdgeQuery_SavedFilter_ResolverData(id = "f1")
}
FixturesClientEdgeQuery.registerSavedFilterModelResolver(registry) { id ->
    FixturesClientEdgeQuery_SavedFilter_ResolverData(id = id, label = "Favorites")
}
```

Query-root resolvers get their helper on the query artifact with a raw
`Map<String, Any?>?` dep (there is no root fragment), e.g.
`FixturesClientEdgeQuery.registerProfilesResolver(registry) { dep, args -> listOf(...) }`
returning `List<FixturesClientEdgeQuery_LocalProfile_ResolverData?>?`.
Reading an unregistered resolver throws `MissingRelayResolverException`
with registration guidance — there is no silent null stub.

Escape hatch: the raw registry form remains public for cases the
generated helpers do not cover (hand-built ASTs, fields no generated
artifact selects, model properties beyond the selected fields).
`registry.register("User", "greeting") { dep, args -> ... }` registers by
parent type + field name with `dep` as the root fragment's raw snapshot
map, and `registry.registerModule("FixturesClient.greeting") { dep, args -> ... }`
registers by resolver-module string. Prefer the generated helpers in
application code.

Resolver docblocks (`@relayField Type.field(args): ReturnType` +
`@rootFragment`) are read by the compiler from the document sources
themselves; there is no separate resolver-sources input anymore
(the old CLI `--resolver-sources` / Gradle `relay.resolverSourceFiles`
went away with the adapter).

Differences from JS, by design:

- The dep argument is the root fragment's typed `Data` (via the
  generated register helpers), not an opaque fragment ref +
  `readFragment`. Only the raw-registry escape hatch and query-root
  resolvers see the raw snapshot map.
- Resolver values are computed at read time; there is no live-resolver
  memo record (`__RELAY_RESOLVER__`) in the store. Subscribers are
  notified through the root fragment's seen records.
- Object (output-type) resolver returns are typed by the generated
  `<Artifact>_<Type>_ResolverData` data class (selected fields only,
  `fromMap`/`toMap`, nested object/list fields typed recursively).
  The class is per artifact: the same GraphQL type selected through
  two artifacts gets two distinct `ResolverData` classes, so register
  through the artifact you select the field in. Model properties
  beyond the selected fields are only reachable through the
  raw-registry escape hatch.
- Generated artifacts reference each other by name through
  `nodeJson` markers, so artifacts must be generated as a set into
  one package (the compiler does this).

## Client edges (object-returning resolvers)

Loop 6 L6-1. When a resolver returns an object type, the compiler lowers
the selection to a client edge — `ClientEdgeToServerObject` (returned
type is a server type) or `ClientEdgeToClientObject` (returned type is a
client type) — and sub-selections, including fragment spreads on the
returned type, traverse the returned object. All three JS forms work
with real relay-compiler 21.0.1 artifacts (fixture:
`tools/relay-compiler-fixtures/src/FixturesClientEdges.js`):

- **Edge to a server type**: `@relayField User.bestFriend: User`; the
  resolver returns `{id: 'u2'}` (Kotlin helper:
  `FixturesClientEdgeUser_user_User_ResolverData(id = "u2")`; the
  raw-registry form also accepts `mapOf("id" to "u2")`, a bare id
  string, or a fragment ref). Consuming
  selections need `@waterfall` (compiler-enforced). If the target record
  is not in the store, the field is *omitted* from the snapshot (not
  null), the snapshot is missing data, and `Snapshot.missingClientEdges`
  lists the `ClientEdgeQuery_*` operation + `{id}` variables to fetch —
  the same shape relay-runtime produces. An explicit null return reads
  as null and is not missing.
- **Weak client type**: `@relayType LocalProfile` + `@weak` in the
  resolver sources; the edge resolver returns the model itself (the
  generated `ResolverData`; the raw-registry form also accepts a map
  or your own model type), and each field
  of the type is its own `@relayField LocalProfile.displayName: String`
  resolver receiving the model as its typed `ResolverData` dep.
  The reader materializes a weak record
  `client:LocalProfile:client:<parentId>:$r:<field>` (plural: `...:<index>`)
  holding `__relay_model_instance`, linked from the parent by a weak
  `$r:<field>` ref, mirroring relay-runtime record IDs and shapes
  (golden-trace verified). Null elements of a plural weak edge are
  dropped from the snapshot list, as in relay-runtime; record indexes
  stay stable. Extra model properties beyond the fields selected in
  the registering artifact (or beyond the docblock fields) are only
  reachable through the raw-map registry form.
- **Strong client type**: `@relayType SavedFilter` with a model
  resolver `SavedFilter(id)`; the edge returns `{id: 'f1'}`
  (`FixturesClientEdgeQuery_SavedFilter_ResolverData(id = "f1")`) and
  the reader materializes `client:SavedFilter:f1`. Register the model
  resolver with the generated
  `registerSavedFilterModelResolver(registry) { id -> ... }` helper
  (raw-registry equivalent: key
  `("SavedFilter", "__relay_model_instance")`, dep `mapOf("id" to id)`).
  Without a model resolver, a backing return carrying fields beyond
  `id` is used as the model; an id-only return fails fast with
  `MissingRelayResolverException`. Null elements of a plural strong edge
  throw, mirroring the relay-runtime invariant. Plural edges to server
  types are rejected by the compiler; hand-built ASTs are supported by
  the reader anyway.

Fetching missing edges: `RelayEnvironment.execute` deliberately does
not fetch client edges (relay-runtime parity). The waterfall entry
points do: `fetchQuery`/`fetchQueryFlow`, `loadQuery`, `useLazyLoadQuery`,
and the fragment hooks (`useFragment`/`usePluralFragment`, which render
partial data — edge field absent/null — while the edge query is in
flight instead of suspending; other missing data still throws). For
manual control, `environment.fetchMissingClientEdges(selector)` (or the
operation overload) executes each pending `ClientEdgeQuery_*` with its
`{id}` variables, re-reading for nested edges, deduplicated per call
and capped at `RelayEnvironment.MAX_CLIENT_EDGE_FETCHES`. It needs the
generated artifact set: a name-only client-edge operation (parsed
artifact without its `ClientEdgeQuery_*` sibling generated into the same
package) fails fast with guidance instead of guessing a query.

Materialized client records live in the store: fragment refs to weak /
strong records resolve in later lookups, retained operations mark them
through the `$r:` weak links (unretained, they are GC-collectable like
other weak targets), and subscribers are notified when a parent re-read
materializes a changed model. One timing difference from JS: a
fragment-only subscription on a weak record does not recompute the
model by itself when the backing field's dependencies change — it
updates when the parent selection is re-read (the usual mounted-parent
case), because there is no live-resolver memo record. Raw-registry
field resolvers on client types receive dep
`mapOf("__relay_model_instance" to model)` (the generated helpers
unwrap it to the typed `ResolverData`). Query-root resolvers register
under parent type `Query` (the root record's `__Root` typename is
mapped); their generated helper sits on the query artifact.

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
