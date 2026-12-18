# Specification 34: Full Meta `relay-compiler` AST Compatibility

## Supported Relay AST Extensions

- **`NormalizationSelection.ScalarHandle`**: handles scalar directives such as `@deleteRecord` on `id`.
- **`NormalizationSelection.Defer` / `NormalizationSelection.Stream`**: preserves incremental delivery labels and nested selections.
- **`ParsedRelayArtifact.SplitOperationArtifact`**: parses `kind == "SplitOperation"` artifacts emitted by Meta `relay-compiler` for `@defer`/`@module`.
- **Recursive `RequiredField` / `CatchField` Unwrapping**: `KotlinCodeGenerator` unwraps `CatchField(RequiredField(ScalarField/LinkedField))` when generating data class properties and `parseData`.
- **Fragment Metadata**: `plural: Boolean` (`@relay(plural: true)`) and `isInline: Boolean` (`@inline`).
