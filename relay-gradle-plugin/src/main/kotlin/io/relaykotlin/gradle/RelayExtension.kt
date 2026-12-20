package io.relaykotlin.gradle

import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

public abstract class RelayExtension @Inject constructor(objects: ObjectFactory) {
    public val packageName: Property<String> = objects.property(String::class.java)
        .convention("io.relaykotlin.generated")

    /** Directory relay-compiler writes artifacts to (`artifactDirectory` in relay.config). */
    public val artifactDirectory: DirectoryProperty = objects.directoryProperty()

    public val outputDirectory: DirectoryProperty = objects.directoryProperty()

    public val schemaFile: RegularFileProperty = objects.fileProperty()

    /**
     * Client schema extension SDL files (the same files passed to
     * relay-compiler via `schemaExtensions`); merged with [schemaFile] so
     * client-extension fields are typed in generated Kotlin. Tracked as
     * an input of both the compiler task and codegen, so editing one
     * re-runs relay-compiler, not just codegen over stale artifacts.
     */
    public val clientSchemaFiles: ConfigurableFileCollection = objects.fileCollection()

    /**
     * JS/TS files/directories carrying `@relayField` Relay Resolver
     * docblocks; return types are merged so resolver fields are typed.
     */
    public val resolverSourceFiles: ConfigurableFileCollection = objects.fileCollection()

    /**
     * Primary path (default): invoke the official Meta relay-compiler before
     * Kotlin codegen, so GraphQL validation/transforms are the compiler's.
     * Set to false only when artifacts are committed/pre-generated elsewhere.
     */
    public val runRelayCompiler: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /**
     * Compiler invocation. Defaults to the version-pinned
     * `npx --yes relay-compiler@21.0.1`; point it at a project-local binary
     * (e.g. `listOf("./node_modules/.bin/relay-compiler")`) when the project
     * pins relay-compiler in its own package.json.
     */
    public val compilerCommand: ListProperty<String> = objects.listProperty(String::class.java)
        .convention(RelayCompilerRunner.DEFAULT_COMMAND)

    /** Explicit relay.config file; when unset the compiler searches upward from [compilerWorkingDirectory]. */
    public val compilerConfigFile: RegularFileProperty = objects.fileProperty()

    /**
     * Working directory for the compiler process; convention is the
     * project directory (set by the plugin, configuration-cache safe).
     */
    public val compilerWorkingDirectory: DirectoryProperty = objects.directoryProperty()

    public val compilerTimeoutSeconds: Property<Long> = objects.property(Long::class.java)
        .convention(RelayCompilerRunner.DEFAULT_TIMEOUT_SECONDS)

    /**
     * Files the official compiler reads, tracked as inputs of the
     * `runRelayCompiler` task so document/config changes re-run it
     * (parity item 13, loop5 L5-2). Convention: `relay.config.json` /
     * `relay.config.js` / `.cjs` / `.mjs`, `package.json`,
     * `package-lock.json` / `yarn.lock` / `pnpm-lock.yaml`, and
     * JS/TS/GraphQL sources anywhere under the compiler working
     * directory (`node_modules`, `build`, `.git`, `__generated__`, and
     * the artifact directory excluded), so non-`src/` layouts are
     * covered. Add with `compilerInputs.from(...)`, or replace entirely
     * with `compilerInputs.setFrom(...)` — in particular for monorepos
     * where scanning the whole working directory is too broad, or when
     * the compiler binary/version pin is not captured by a lockfile.
     */
    public val compilerInputs: ConfigurableFileCollection = objects.fileCollection()

    /**
     * Custom scalar type mapping (loop5 L5-7): GraphQL scalar name ->
     * fully-qualified Kotlin type name, e.g.
     * `scalarTypes.put("DateTime", "java.time.Instant")`. Mapped scalars
     * type generated fields, operation variables, and input fields
     * (including inside lists) instead of `Any`; unmapped scalars keep
     * the `Any`/`Any?` default. String wire values decode via
     * parse/fromString/constructor for well-known types
     * (java.time.*, UUID, BigDecimal/BigInteger, kotlinx-datetime);
     * other mapped types must arrive already typed (register a runtime
     * `ScalarCodec` for the scalar). Variables encode via `toString()`
     * (identity for String/number/Boolean mappings).
     */
    public val scalarTypes: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java)
}
