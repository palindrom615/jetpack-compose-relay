# Specification 20: Generated Kotlin Compilation E2E Verification

## Purpose

Guarantees that Kotlin source code emitted by `KotlinCodeGenerator` (including `RelaySchemaTypes.kt`, `RelayFragment`, and `RelayQuery` with nested `LinkedField`s and `FragmentSpread`s) actually compiles with zero errors using the real Kotlin compiler (`K2JVMCompiler`) and executes at runtime.
