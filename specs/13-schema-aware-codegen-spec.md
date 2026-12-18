# Specification 13: Schema-Aware Type-Safe Kotlin Codegen

## 1. `GraphQLSchemaParser` (`relay-compiler-adapter`)

Parses GraphQL SDL (`.graphql`) into `GraphQLSchema`:
- `type <Name> { field: Type }`: object/interface field type map
- `enum <Name> { VALUE1 VALUE2 }`: enum definitions
- `input <Name> { field: Type }`: input object definitions
- `GraphQLTypeRef`: `Named(name, nonNull)` and `ListType(element, nonNull)`

## 2. Type Mapping in `KotlinCodeGenerator`

When a `GraphQLSchema` is supplied:
- `ID`, `String` -> `String` (or `String?`)
- `Int` -> `Int` (or `Int?`)
- `Float` -> `Double` (or `Double?`)
- `Boolean` -> `Boolean` (or `Boolean?`)
- Schema `enum` -> generated Kotlin `enum class` with `UNKNOWN__` fallback
- Schema `input` -> generated Kotlin `data class` with `toVariablesMap(): Map<String, Any?>`
- Without a schema, gracefully falls back to `Any?`.
