# Specification 36: `MultipartIncrementalParser` & Android R8 Consumer Rules

## 1. `MultipartIncrementalParser` (`commonMain`)

- Parses standard GraphQL over HTTP `multipart/mixed` incremental delivery bodies (`boundary="-"` or custom boundary) into `List<GraphQLResponse>` using `GraphQLJsonCodec.decodeResponse`.
- Supports `@defer` (`incremental[].data`) and `@stream` (`incremental[].items`) chunks from GraphQL Yoga / Apollo Router.

## 2. Android R8 / ProGuard Consumer Rules

- Both `:relay-runtime` and `:relay-compose` AARs bundle `consumer-rules.pro` (wired via `consumerProguardFiles`) preserving the Relay runtime AST and `FragmentRef` implementations under `isMinifyEnabled = true`. The library itself declares no `@Serializable` types (JSON is handled via `kotlinx.serialization` `JsonElement` APIs), but `:relay-runtime`'s rules also keep `$$serializer` classes and `Companion.serializer()` lookups so app/generated `@Serializable` types used with the runtime survive R8. `:relay-network-okhttp` (JVM + Android variants since loop7) ships no consumer rules (OkHttp ships its own).
