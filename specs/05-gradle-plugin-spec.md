# Specification 05: `relay-gradle-plugin`

## 1. Plugin Identity

- **Plugin ID**: `io.github.palindrom615.relay`
- **Implementation Class**: `io.github.palindrom615.relay.gradle.RelayGradlePlugin`
- **Gradle DSL Extension**: `relay { ... }` (`RelayExtension`)

## 2. DSL Configuration (`RelayExtension`)

```kotlin
relay {
    packageName.set("com.example.graphql.generated")
    artifactDirectory.set(layout.projectDirectory.dir("__generated__"))
    outputDirectory.set(layout.buildDirectory.dir("generated/source/relay/kotlin"))
    runRelayCompiler.set(false) // true to invoke Meta `relay-compiler` before Kotlin codegen
    compilerCommand.set(listOf("npx", "relay-compiler"))
}
```

## 3. Tasks & Lifecycle

- Registers task **`generateRelayKotlin`** (`GenerateRelayKotlinTask`):
  - Incremental Gradle task (`@InputDirectory` for `artifactDirectory`, `@Input` for `packageName`, `@OutputDirectory` for `outputDirectory`).
  - Optionally invokes `RelayCompilerRunner.runCompiler()` when `runRelayCompiler` is `true`.
  - Runs `RelayCompilerRunner.generateKotlinFromArtifacts()` to translate every `.graphql.js` / `.graphql.json` artifact into Kotlin source files.
- Automatically wires `outputDirectory` into Kotlin compilation tasks (`compileKotlin`, `compileKotlinJvm`, etc.) when the Kotlin plugin is applied.
