# Specification 21: Polymorphic (`union` / `interface`) `sealed interface` Codegen

## 1. Runtime Contract (`RelayReader`)

When a selection list contains `ReaderSelection.InlineFragment`, `RelayReader` automatically includes `"__typename" = record.typename` in the output map so generated `parseData` can safely discriminate concrete GraphQL types.

## 2. Generated Kotlin Contract (`KotlinCodeGenerator`)

When a `ReaderFragment` or `ReaderSelection.LinkedField` contains `InlineFragment` selections:
- Generates `sealed interface <Name>` with common fields.
- Generates `data class As<ConcreteType>(...) : <Name>` for each `InlineFragment`.
- Generates `data class Unknown(...) : <Name>` fallback for future server types.
- `parseData(raw)` dispatches on `raw["__typename"] as? String` to return the exact concrete subtype, enabling exhaustive `when` expressions in Jetpack Compose.
