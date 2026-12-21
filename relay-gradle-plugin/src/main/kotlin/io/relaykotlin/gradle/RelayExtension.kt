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

    /**
     * Directory relay-compiler writes artifacts to. Convention:
     * `artifactDirectory` from the auto-read relay config
     * ([readRelayConfig]), else `__generated__` in the project directory.
     */
    public val artifactDirectory: DirectoryProperty = objects.directoryProperty()

    public val outputDirectory: DirectoryProperty = objects.directoryProperty()

    /**
     * GraphQL SDL schema for typed codegen. Convention: `schema` from
     * the auto-read relay config ([readRelayConfig]) when present.
     */
    public val schemaFile: RegularFileProperty = objects.fileProperty()

    /**
     * Client schema extension SDL files (the same files passed to
     * relay-compiler via `schemaExtensions`; convention is the
     * auto-read config's `schemaExtensions`, see [readRelayConfig]);
     * merged with [schemaFile] so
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
     * Auto-read the relay-compiler config (loop6 L6-6, default true):
     * `schema`, `artifactDirectory`, and `schemaExtensions` from
     * [compilerConfigFile], or from the first `relay.config.json` /
     * `.js` / `.cjs` / `.mjs` (then a `package.json` `relay` key) found
     * searching upward from [compilerWorkingDirectory], become the
     * conventions for [schemaFile], [artifactDirectory], and
     * [clientSchemaFiles] — declare paths once, in the config the
     * compiler already reads. Explicit DSL values always override the
     * config (`schemaFile.set(...)`, `artifactDirectory.set(...)`;
     * `clientSchemaFiles.from(...)` replaces the config's
     * `schemaExtensions` wholesale). JSON configs are parsed fully; JS
     * configs are evaluated with node when [evaluateJsRelayConfig]
     * allows it, else only plain string/array literals are extracted
     * and dynamic values are skipped with a warning. Multi-project
     * (`projects`) configs are skipped with a warning either way. Set
     * to false to disable auto-read entirely (the compiler still reads
     * its own config).
     */
    public val readRelayConfig: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /**
     * Evaluate a JS relay config (`relay.config.js` / `.cjs` / `.mjs`)
     * with node during auto-read (loop7), so dynamic values —
     * variables, spreads, `path.join(__dirname, ...)`, function calls,
     * `process.env` — resolve exactly as relay-compiler sees them,
     * instead of only plain literals being extracted.
     *
     * Explicit opt-in only: unset (default) or false never executes
     * the config — only plain string/array literals are extracted and
     * dynamic values are skipped with a warning naming this property.
     * Set to true to evaluate with node when the auto-read conventions
     * are resolved for a relay task; the plugin never resolves them
     * during configuration, so `help`/`clean`/IDE sync do not execute
     * the config either way. (There is no "evaluate while
     * [runRelayCompiler] is true" default: conventions resolve while
     * snapshotting task inputs, before the compiler task's
     * `onlyIf`/up-to-date state is known, so that default would run
     * the config for builds that never invoke relay-compiler.)
     * Evaluation runs in a child process with a 10s timeout;
     * if node is missing, the config throws, or it times out, auto-read
     * falls back to literal extraction with a warning — the build does
     * not fail. Files/environment the config reads are not tracked by
     * the configuration cache (only the config file is).
     */
    public val evaluateJsRelayConfig: Property<Boolean> =
        objects.property(Boolean::class.java)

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

    /**
     * Annotate generated data classes (fragment/operation `Data`,
     * nested selection classes, `Variables`, input objects, and
     * schema types) with `@androidx.compose.runtime.Immutable` so
     * Compose treats them as stable and can skip recomposing
     * composables that take them directly (loop8). Opt-in, default
     * false: the annotation forces an `androidx.compose.runtime`
     * dependency on every consumer of the generated sources and
     * asserts an immutability the generator cannot prove for
     * `List`/`Map`/`Any` properties, so enable it only when the
     * generated package compiles with Compose and that assertion
     * holds for your data. Equivalent to `--compose-immutable` in
     * the adapter CLI / `composeImmutable = true` on
     * `RelayCompilerRunner`/`KotlinCodeGenerator.generate`.
     */
    public val composeImmutable: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(false)
}
