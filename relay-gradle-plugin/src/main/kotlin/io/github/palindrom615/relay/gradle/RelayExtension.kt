package io.github.palindrom615.relay.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

// File-private, not a companion const: a `const val` in even a private
// companion object is hoisted to a public static final field and leaks
// into the published API dump.
private val DEFAULT_COMPILER_COMMAND = listOf(
    "npx", "--yes", "@palindrom615/relay-compiler@21.0.1-kotlin.4",
)
private const val DEFAULT_COMPILER_TIMEOUT_SECONDS = 300L

/**
 * `relay { ... }` DSL (loop9 shape). Code generation is done by the
 * Relay compiler fork itself (`language: "kotlin"` emitting
 * `.graphql.kt` artifacts); there is no Kotlin-side codegen anymore.
 * Custom scalar mapping and Compose `@Immutable` annotation moved to
 * relay.config (`customScalarTypes`, `kotlinComposeImmutable`), and
 * Relay Resolver docblocks are read by the compiler from the
 * document sources — the old `scalarTypes` / `composeImmutable` /
 * `resolverSourceFiles` DSL properties were removed (breaking).
 */
public abstract class RelayExtension @Inject constructor(objects: ObjectFactory) {

    /**
     * Package declaration for generated `.graphql.kt` artifacts.
     * Passed to the compiler as `kotlinPackage` (merged into JSON
     * configs; JS configs must declare the same value).
     */
    public val packageName: Property<String> = objects.property(String::class.java)
        .convention("io.github.palindrom615.relay.generated")

    /**
     * Directory holding pre-generated `.graphql.kt` artifacts, used
     * when [runRelayCompiler] is false (the task syncs them into
     * [outputDirectory]). Convention: `artifactDirectory` from the
     * auto-read relay config ([readRelayConfig]), else `__generated__`
     * in the project directory. When the compiler runs, it writes to
     * [outputDirectory] instead (JSON configs) or to the JS config's
     * `artifactDirectory`, which is then synced — this property does
     * not redirect compiler output.
     */
    public val artifactDirectory: DirectoryProperty = objects.directoryProperty()

    /**
     * Directory the generated `.graphql.kt` sources are wired into
     * Kotlin source sets from. Convention:
     * `build/generated/source/relay/kotlin`. The compiler task owns
     * this directory: stale generated files are removed on each run,
     * so do not point it at a hand-written source tree.
     */
    public val outputDirectory: DirectoryProperty = objects.directoryProperty()

    /**
     * GraphQL SDL schema. Convention: `schema` from the auto-read
     * relay config ([readRelayConfig]) when present. Tracked as a
     * compiler-task input so schema edits re-run the compiler; when
     * no relay.config exists, it (with [clientSchemaFiles]) is used
     * to synthesize one. When a relay.config exists, its `schema`
     * wins for the compiler itself.
     */
    public val schemaFile: RegularFileProperty = objects.fileProperty()

    /**
     * Client schema extension SDL files (the same files passed to
     * relay-compiler via `schemaExtensions`; convention is the
     * auto-read config's `schemaExtensions`, see [readRelayConfig]).
     * Tracked as compiler-task inputs, and used for the synthesized
     * config when no relay.config exists.
     */
    public val clientSchemaFiles: ConfigurableFileCollection = objects.fileCollection()

    /**
     * Primary path (default): invoke the Kotlin Relay compiler fork
     * before Kotlin compilation, so GraphQL validation, transforms,
     * and Kotlin codegen are all the compiler's. Set to false only
     * when `.graphql.kt` artifacts are committed/pre-generated in
     * [artifactDirectory]; the task then syncs them into
     * [outputDirectory] without invoking any compiler.
     */
    public val runRelayCompiler: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /**
     * Compiler invocation. Defaults to the version-pinned fork
     * package `npx --yes @palindrom615/relay-compiler@21.0.1-kotlin.4`
     * (the Relay v21.0.1 fork with the Kotlin language target; the
     * official `relay-compiler` cannot emit Kotlin). Point it at a
     * project-local binary (e.g.
     * `listOf("./node_modules/.bin/relay-compiler")` with the fork
     * pinned in package.json) when the project manages the compiler
     * itself. [compilerBinary] and the `RELAY_COMPILER_BINARY`
     * environment variable take precedence over this command.
     */
    public val compilerCommand: ListProperty<String> = objects.listProperty(String::class.java)
        .convention(DEFAULT_COMPILER_COMMAND)

    /**
     * Explicit fork compiler binary (a locally built `relay`
     * executable), bypassing [compilerCommand] entirely. Precedence:
     * this property, then the `RELAY_COMPILER_BINARY` environment
     * variable, then [compilerCommand]. Use it when the npm package
     * is not published/available in your environment, e.g.
     * `compilerBinary.set(file("/path/to/relay-fork/compiler/target/debug/relay"))`.
     * The binary must exist and be executable, or the task fails
     * naming this property.
     */
    public val compilerBinary: RegularFileProperty = objects.fileProperty()

    /**
     * Explicit relay.config file; when unset the plugin discovers
     * `relay.config.json` / `.js` / `.cjs` / `.mjs` (then a
     * `package.json` `relay` key) searching upward from
     * [compilerWorkingDirectory]. JSON configs are merged with
     * `language: "kotlin"`, `kotlinPackage` = [packageName], and
     * `artifactDirectory` = [outputDirectory] overrides (written to
     * the build directory; your file is not modified). JS configs
     * cannot be merged and are validated instead: they must declare
     * `language: 'kotlin'` and a matching `kotlinPackage` as plain
     * literals (or be evaluated via [evaluateJsRelayConfig]).
     */
    public val compilerConfigFile: RegularFileProperty = objects.fileProperty()

    /**
     * Auto-read the relay-compiler config (loop6 L6-6, default true):
     * `schema`, `artifactDirectory`, and `schemaExtensions` from
     * [compilerConfigFile], or from the first `relay.config.json` /
     * `.js` / `.cjs` / `.mjs` (then a `package.json` `relay` key)
     * found searching upward from [compilerWorkingDirectory], become
     * the conventions for [schemaFile], [artifactDirectory], and
     * [clientSchemaFiles] — declare paths once, in the config the
     * compiler already reads. Explicit DSL values always override
     * the config (`schemaFile.set(...)`, `artifactDirectory.set(...)`;
     * `clientSchemaFiles.from(...)` replaces the config's
     * `schemaExtensions` wholesale). JSON configs are parsed fully;
     * JS configs are evaluated with node when
     * [evaluateJsRelayConfig] allows it, else only plain string/array
     * literals are extracted and dynamic values are skipped with a
     * warning. Multi-project (`projects`) configs are skipped with a
     * warning either way. Set to false to disable the conventions
     * (the config is still located and parsed so the compiler task
     * can merge/validate the Kotlin language overrides; JS configs
     * are still only executed with [evaluateJsRelayConfig] opt-in).
     */
    public val readRelayConfig: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /**
     * Evaluate a JS relay config (`relay.config.js` / `.cjs` / `.mjs`)
     * with node during auto-read (loop7), so dynamic values —
     * variables, spreads, `path.join(__dirname, ...)`, function
     * calls, `process.env` — resolve exactly as relay-compiler sees
     * them, instead of only plain literals being extracted. This
     * also feeds the JS-config validation (`language` /
     * `kotlinPackage` / `artifactDirectory`) in the compiler task.
     *
     * Explicit opt-in only: unset (default) or false never executes
     * the config — only plain string/array literals are extracted
     * and dynamic values are skipped with a warning naming this
     * property. Set to true to evaluate with node when the auto-read
     * conventions are resolved for a relay task; the plugin never
     * resolves them during configuration, so `help`/`clean`/IDE sync
     * do not execute the config either way. Evaluation runs in a
     * child process with a 10s timeout; if node is missing, the
     * config throws, or it times out, auto-read falls back to
     * literal extraction with a warning — the build does not fail.
     * Files/environment the config reads are not tracked by the
     * configuration cache (only the config file is).
     */
    public val evaluateJsRelayConfig: Property<Boolean> =
        objects.property(Boolean::class.java)

    /**
     * Working directory for the compiler process; convention is the
     * project directory (set by the plugin, configuration-cache safe).
     */
    public val compilerWorkingDirectory: DirectoryProperty = objects.directoryProperty()

    public val compilerTimeoutSeconds: Property<Long> = objects.property(Long::class.java)
        .convention(DEFAULT_COMPILER_TIMEOUT_SECONDS)

    /**
     * Files the compiler reads, tracked as inputs of the
     * `generateRelayKotlin` task so document/config changes re-run
     * it. Convention: `relay.config.json` / `relay.config.js` /
     * `.cjs` / `.mjs`, `package.json`, `package-lock.json` /
     * `yarn.lock` / `pnpm-lock.yaml`, and JS/TS/Kotlin/GraphQL
     * sources anywhere under the compiler working directory
     * (`node_modules`, `build`, `.git`, `__generated__`, the
     * artifact directory, and the output directory excluded), so
     * non-`src/` layouts and `graphql("""...""")` Kotlin documents
     * are covered. Add with `compilerInputs.from(...)`, or replace
     * entirely with `compilerInputs.setFrom(...)` — in particular
     * for monorepos where scanning the whole working directory is
     * too broad, or when the compiler binary/version pin is not
     * captured by a lockfile.
     */
    public val compilerInputs: ConfigurableFileCollection = objects.fileCollection()

    /**
     * Persisted query manifest file for a local relay-compiler
     * `persistConfig: { file: "...", algorithm: "MD5"|"SHA1"|"SHA256" }`.
     * Convention: `persistConfig.file` from the auto-read relay config
     * ([readRelayConfig]), resolved against the config directory; set
     * explicitly to override the config path (JSON configs: the merged
     * config handed to the compiler is rewritten to this file; JS
     * configs cannot be merged, so the value must match the config's
     * `persistConfig.file`). The compiler reads the manifest (a JSON
     * object mapping persisted id -> operation text), adds new
     * operations, and rewrites it sorted; artifacts then carry
     * `params.id` with `params.text = null` unless
     * `include_query_text: true`. The plugin creates the file as `{}`
     * when missing (the compiler rejects a local persistConfig whose
     * file does not exist yet) and tracks it as a compiler-task input,
     * so deleting or editing it re-runs the compiler; after a run that
     * added operations the next build re-runs once (the manifest
     * changed under the task) and is then up-to-date. Commit the
     * manifest and deploy it to the server (or ship it to the client
     * for `PersistedQueryManifest.parse`). Remote `persistConfig`
     * (`{ url, params, headers, includeQueryText }`) writes no file
     * and needs no DSL value.
     */
    public val persistedQueryManifestFile: RegularFileProperty =
        objects.fileProperty()
}
