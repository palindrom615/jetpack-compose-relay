# Specification 36: `MultipartIncrementalParser` & Android R8 Consumer Rules

## 1. `MultipartIncrementalParser` (`commonMain`)

- Parses standard GraphQL over HTTP `multipart/mixed` incremental delivery bodies (`boundary="-"` or custom boundary) into `List<GraphQLResponse>` using `GraphQLJsonCodec.decodeResponse`.
- Supports `@defer` (`incremental[].data`) and `@stream` (`incremental[].items`) chunks from GraphQL Yoga / Apollo Router.

## 2. Android R8 / ProGuard Consumer Rules

- Both `:relay-runtime` and `:relay-compose` AARs bundle `consumer-rules.pro` preserving Relay runtime AST, generated `FragmentRef` interfaces, and `kotlinx.serialization` serializers under `isMinifyEnabled = true`.
