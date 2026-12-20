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
- Object (output-type) resolver return types generate a typed
  `<Artifact>_<Type>_ResolverData` data class (with `fromMap`) per
  artifact — namespaced by artifact so two artifacts in one package
  returning the same GraphQL type do not redeclare it, at the cost of
  the types not being identical across artifacts (same as fragment
  `Data` classes). The `register<Field>Resolver` helper return type and
  the generated `Data` property/`parseData` resolve to that same class;
  typed instances pass through, maps convert via `fromMap`, and lists
  nest recursively (`[[Badge]]` included) with per-level nullability.
  Nested object fields are typed recursively, including recursive types
  (`Node { child: Node }` references its own ResolverData class).
  For client-edge returns (next section) the ResolverData model class
  is limited to the fields the artifact actually selects on the model
  type: a weak model's class carries only the selected docblock fields
  (fragment spreads inside the edge sub-selection are resolved across
  the artifact set), a strong model's class carries `id` plus the
  selected fields, and a server-edge target's class is just the `{id}`
  reference the backing resolver returns (its sub-selection is store
  data, fetched via the waterfall query — not model fields). Nested
  model types reachable only through unselected fields are not
  emitted. Because each artifact's class is selection-limited, a field
  resolver that needs a model property must select that field in the
  artifact whose helper registers it (or use the raw-map registry
  form, which still receives the full model map). Limits: a plain
  object-returning resolver carries no sub-selection in the artifact —
  the whole returned object is the selection — so its ResolverData
  exposes all schema fields of the type (merged over inherited
  interface fields); the same all-fields fallback applies when a
  spread inside an edge sub-selection cannot be resolved (direct
  `KotlinCodeGenerator.generate` without `fragmentDefinitions`; the
  runner/Gradle path always supplies them). Fields declaring a
  required argument are excluded (a static data class cannot satisfy
  them; fields whose arguments are all optional/defaulted are kept);
  interface return types expose `__typename` plus common interface
  fields only — concrete-only fields are not modeled and extra map
  keys are dropped by `fromMap`; union return types (and types whose
  fields all require arguments) expose `__typename` (abstract types
  only) plus the retained raw map.
- Generated reader ASTs reference the root fragment's generated object
  (`UserGreeting_user.fragment`), so artifacts must be generated as a set
  into one package (the runner/Gradle path does this).

## Client edges (object-returning resolvers)

Loop 6 L6-1. When a resolver returns an object type, the compiler lowers
the selection to a client edge — `ClientEdgeToServerObject` (returned
type is a server type) or `ClientEdgeToClientObject` (returned type is a
client type) — and sub-selections, including fragment spreads on the
returned type, traverse the returned object. All three JS forms work
with real relay-compiler 21.0.1 artifacts (fixture:
`tools/relay-compiler-fixtures/src/FixturesClientEdges.js`):

- **Edge to a server type**: `@relayField User.bestFriend: User`; the
  resolver returns `{id: 'u2'}` (Kotlin raw registry: `mapOf("id" to
  "u2")`, a bare id string, or a fragment ref; the generated helper may
  return the typed `ResolverData`, converted to its id). Consuming
  selections need `@waterfall` (compiler-enforced). If the target record
  is not in the store, the field is *omitted* from the snapshot (not
  null), the snapshot is missing data, and `Snapshot.missingClientEdges`
  lists the `ClientEdgeQuery_*` operation + `{id}` variables to fetch —
  the same shape relay-runtime produces. An explicit null return reads
  as null and is not missing.
- **Weak client type**: `@relayType LocalProfile` + `@weak` in the
  resolver sources; the edge resolver returns the model itself (a map,
  or the typed `ResolverData` via the generated helper), and each field
  of the type is its own `@relayField LocalProfile.displayName: String`
  resolver receiving the model. The reader materializes a weak record
  `client:LocalProfile:client:<parentId>:$r:<field>` (plural: `...:<index>`)
  holding `__relay_model_instance`, linked from the parent by a weak
  `$r:<field>` ref, mirroring relay-runtime record IDs and shapes
  (golden-trace verified). Null elements of a plural weak edge are
  dropped from the snapshot list, as in relay-runtime; record indexes
  stay stable. Extra model properties beyond the fields selected in
  the registering artifact (or beyond the docblock fields) are only
  reachable through the raw-map registry form.
- **Strong client type**: `@relayType SavedFilter` with a model
  resolver `SavedFilter(id)`; the edge returns `{id: 'f1'}` and the
  reader materializes `client:SavedFilter:f1`. Register the model
  resolver with the generated `registerSavedFilterModelResolver(registry)
  { id -> ... }` helper (raw form: registry key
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
`mapOf("__relay_model_instance" to model)`; generated helpers unwrap it
to the typed model `ResolverData`. Query-root resolvers register under
parent type `Query` (the root record's `__Root` typename is mapped).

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
