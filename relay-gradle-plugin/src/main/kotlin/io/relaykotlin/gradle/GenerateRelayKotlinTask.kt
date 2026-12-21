package io.relaykotlin.gradle

import io.relaykotlin.compiler.GraphQLSchemaParser
import io.relaykotlin.compiler.KotlinCodeGenerator
import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.file.Files

// File-private, not a companion const: a `const val` in even a private
// companion object is hoisted to a public static final field on the
// task class and leaks into the published API dump.
private const val MANIFEST_NAME = ".relay-generated-files.txt"

/**
 * Translates relay-compiler artifacts into type-safe Kotlin. Running the
 * official compiler itself is [RunRelayCompilerTask]'s job (this task
 * depends on it when `relay.runRelayCompiler` is true); with the compiler
 * disabled, [artifactDirectory] must contain committed/pre-generated
 * artifacts.
 */
@CacheableTask
public abstract class GenerateRelayKotlinTask : DefaultTask() {

    @get:Input
    public abstract val packageName: Property<String>

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val artifactDirectory: DirectoryProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val schemaFile: RegularFileProperty

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val clientSchemaFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val resolverSourceFiles: ConfigurableFileCollection

    /** Custom scalar mapping, see `RelayExtension.scalarTypes`. */
    @get:Input
    public abstract val scalarTypes: MapProperty<String, String>

    /** `@Immutable` opt-in for generated data classes, see `RelayExtension.composeImmutable`. */
    @get:Input
    public abstract val composeImmutable: Property<Boolean>

    @get:OutputDirectory
    public abstract val outputDirectory: DirectoryProperty

    @TaskAction
    public fun generate() {
        val artifacts = artifactDirectory.orNull?.asFile
        if (artifacts == null || !artifacts.exists()) {
            throw GradleException(
                "Relay-Kotlin artifact directory not found: ${artifacts?.path}. " +
                    "If relay.runRelayCompiler is false, artifacts must already exist " +
                    "there (or enable it to invoke the official " +
                    "relay-compiler@${RelayCompilerRunner.RELAY_COMPILER_VERSION}).",
            )
        }
        // Fail fast on configured-but-missing inputs (loop8): these are
        // @Optional inputs, so Gradle treats a set-but-missing file as
        // absent instead of erroring, and the runner used to filter
        // missing files out silently — a typo'd schema path degraded
        // codegen to untyped `Any` fields with no signal.
        val schema = schemaFile.orNull?.asFile
        val clientSchemas = clientSchemaFiles.files.toList()
        val resolverSources = resolverSourceFiles.files.toList()
        RelayInputValidation.requireExistingInputs(schema, clientSchemas, resolverSources)
        val pkg = packageName.get()
        RelayInputValidation.requireValidPackageName(pkg)
        val scalars = scalarTypes.get()
        RelayInputValidation.requireValidScalarTypes(scalars)
        warnOnUnknownScalarTypes(scalars, listOfNotNull(schema) + clientSchemas)

        val outDir = outputDirectory.get().asFile
        outDir.mkdirs()
        // Stale-output candidates (loop5 L5-2): files a previous run
        // generated that this run may no longer produce — a deleted or
        // renamed operation, or every file under the old package after a
        // `relay.packageName` change (previously only the *current*
        // package directory was cleaned, so old-package files survived
        // and kept compiling). Candidates come from the previous run's
        // manifest plus any `.kt` file carrying the generated header
        // (recovers outputs when the manifest is missing; files generated
        // before the header was introduced in loop5 have neither marker
        // and are not auto-detected). Hand-written files sharing the
        // output directory are never touched.
        val staleCandidates = RelayStaleOutputs.candidates(outDir)

        val files = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = artifacts,
            outputDir = outDir,
            packageName = pkg,
            schemaFile = schema,
            clientSchemaFiles = clientSchemas,
            resolverSourceFiles = resolverSources,
            scalarTypes = scalars,
            composeImmutable = composeImmutable.get(),
        )
        if (files.isEmpty()) {
            throw GradleException(
                "Relay-Kotlin found no .graphql.js/.graphql.ts/.graphql.json artifacts in " +
                    "${artifacts.path}; check relay.artifactDirectory against your relay.config.",
            )
        }
        val generated = files.map { it.canonicalFile }.toSet()
        var removed = 0
        for (stale in staleCandidates) {
            // Re-verify at deletion time (loop8): never delete through a
            // symlink or outside the output directory, even if the
            // candidate list was built from a tampered manifest/tree.
            if (stale !in generated &&
                RelayStaleOutputs.isDeletable(stale, outDir) &&
                stale.delete()
            ) {
                removed++
                RelayStaleOutputs.pruneEmptyParents(stale.parentFile, outDir.canonicalFile)
            }
        }
        if (removed > 0) {
            logger.lifecycle("Relay-Kotlin removed $removed stale generated file(s) from ${outDir.path}")
        }
        // Manifest of this run's outputs, for the next run's stale check.
        // It lives in the output directory (declared @OutputDirectory, so
        // it is restored from the build cache with the sources).
        File(outDir, MANIFEST_NAME).writeText(
            files.map { it.relativeTo(outDir).path.replace(File.separatorChar, '/') }
                .sorted().joinToString("\n", postfix = "\n"),
        )
        logger.lifecycle("Relay-Kotlin generated ${files.size} Kotlin file(s) into ${outDir.path}")
    }

    /**
     * A `scalarTypes` key that matches no custom scalar in the schema
     * is almost always a typo and would otherwise be silently unused
     * (the field stays `Any`). Only checked when schema SDL is
     * configured; without a schema there is nothing to check against.
     * A schema that fails to parse is left to codegen to report.
     */
    private fun warnOnUnknownScalarTypes(
        scalars: Map<String, String>,
        schemaFiles: List<File>,
    ) {
        if (scalars.isEmpty() || schemaFiles.isEmpty()) return
        val declared = runCatching {
            GraphQLSchemaParser.parse(
                schemaFiles.joinToString("\n") { it.readText() },
            ).scalars
        }.getOrNull() ?: return
        for (name in scalars.keys) {
            // Built-in remaps are rejected by codegen itself; don't
            // also warn that they are undeclared.
            if (name !in declared &&
                name !in setOf("String", "Int", "Float", "Boolean", "ID")
            ) {
                logger.warn(
                    "Relay-Kotlin: relay.scalarTypes maps \"$name\", but no " +
                        "`scalar $name` is declared in the configured schema " +
                        "(${schemaFiles.joinToString { it.path }}); the mapping " +
                        "has no effect. Check for a typo.",
                )
            }
        }
    }
}

/**
 * Fail-fast validation of codegen inputs (loop8), extracted from the
 * task so it is unit-testable without a Gradle daemon. Throws
 * [GradleException] with the offending DSL property named.
 */
internal object RelayInputValidation {

    private val GRAPHQL_NAME = Regex("[_A-Za-z][_0-9A-Za-z]*")
    private val PACKAGE_SEGMENT = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val KOTLIN_TYPE_NAME = Regex(
        "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+",
    )

    // Kotlin hard keywords cannot appear unescaped as a package segment
    // in the generated `package ...` declaration.
    private val KOTLIN_HARD_KEYWORDS = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for",
        "fun", "if", "in", "interface", "is", "null", "object", "package",
        "return", "super", "this", "throw", "true", "try", "typealias",
        "typeof", "val", "var", "when", "while",
    )

    fun requireExistingInputs(
        schemaFile: File?,
        clientSchemaFiles: List<File>,
        resolverSourceFiles: List<File>,
    ) {
        if (schemaFile != null && !schemaFile.isFile) {
            throw GradleException(
                "Relay-Kotlin: relay.schemaFile does not exist: ${schemaFile.path}. " +
                    "Fix the path (it may come from `schema` in your relay.config), " +
                    "or unset it to generate without schema-aware typing.",
            )
        }
        for (file in clientSchemaFiles) {
            if (!file.isFile) {
                throw GradleException(
                    "Relay-Kotlin: relay.clientSchemaFiles entry does not exist: " +
                        "${file.path}. Fix the path (it may come from " +
                        "`schemaExtensions` in your relay.config), or remove it.",
                )
            }
        }
        for (file in resolverSourceFiles) {
            // Files and directories (scanned recursively) are both valid.
            if (!file.exists()) {
                throw GradleException(
                    "Relay-Kotlin: relay.resolverSourceFiles entry does not exist: " +
                        "${file.path}. Fix the path, or remove it.",
                )
            }
        }
    }

    /**
     * `packageName` becomes both the generated `package` declaration
     * and a directory path under the output directory, so anything but
     * dot-separated Kotlin identifiers is rejected: `../` segments
     * would write generated sources outside the output directory, and
     * punctuation/newlines would inject arbitrary text into every
     * generated file's package line.
     */
    fun requireValidPackageName(packageName: String) {
        val segments = packageName.split('.')
        val invalid = packageName.isEmpty() || segments.any { segment ->
            !PACKAGE_SEGMENT.matches(segment) || segment in KOTLIN_HARD_KEYWORDS
        }
        if (invalid) {
            throw GradleException(
                "Relay-Kotlin: relay.packageName is not a valid Kotlin package " +
                    "name: \"$packageName\". Use dot-separated identifiers, e.g. " +
                    "\"com.example.graphql.generated\".",
            )
        }
    }

    /**
     * Shape-checks `scalarTypes` entries before codegen: keys must be
     * GraphQL names and values fully-qualified Kotlin type names (the
     * adapter additionally rejects built-in/enum/input remaps once the
     * schema is known). A malformed value would otherwise be emitted
     * verbatim into generated sources.
     */
    fun requireValidScalarTypes(scalarTypes: Map<String, String>) {
        for ((name, type) in scalarTypes) {
            if (!GRAPHQL_NAME.matches(name)) {
                throw GradleException(
                    "Relay-Kotlin: relay.scalarTypes key \"$name\" is not a valid " +
                        "GraphQL scalar name.",
                )
            }
            if (!KOTLIN_TYPE_NAME.matches(type)) {
                throw GradleException(
                    "Relay-Kotlin: relay.scalarTypes[\"$name\"] = \"$type\" is not " +
                        "a fully-qualified Kotlin type name, e.g. " +
                        "\"java.time.Instant\".",
                )
            }
        }
    }
}

/**
 * Stale generated-output discovery and deletion guards (loop8 symlink
 * hardening), extracted for unit tests. Invariant: a file is only ever
 * deleted when it is a regular file, is not itself a symlink, and its
 * canonical path is strictly inside the canonical output directory —
 * a symlinked `.kt` file or directory inside the output tree must
 * never cause deletion of files outside it.
 */
internal object RelayStaleOutputs {

    fun candidates(outDir: File): Set<File> {
        val root = outDir.canonicalFile
        val candidates = linkedSetOf<File>()
        val manifest = File(outDir, MANIFEST_NAME)
        if (manifest.isFile && !Files.isSymbolicLink(manifest.toPath())) {
            for (line in manifest.readLines()) {
                val rel = line.trim()
                if (rel.isEmpty()) continue
                val file = File(root, rel)
                // Never follow a manifest entry outside the output dir,
                // and never treat a symlink as a deletable generated file.
                if (isDeletable(file, root)) candidates.add(file.canonicalFile)
            }
        }
        // Manual stack walk: File.walkTopDown follows symlinked
        // directories, which would scan (and mark for deletion) files
        // outside the output tree.
        val stack = ArrayDeque<File>()
        stack.add(outDir)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                if (Files.isSymbolicLink(child.toPath())) continue
                when {
                    child.isDirectory -> stack.add(child)
                    child.isFile && child.name.endsWith(".kt") -> {
                        val firstLine = runCatching {
                            child.bufferedReader().use { it.readLine() }
                        }.getOrNull()
                        if (firstLine == KotlinCodeGenerator.GENERATED_HEADER &&
                            isDeletable(child, root)
                        ) {
                            candidates.add(child.canonicalFile)
                        }
                    }
                }
            }
        }
        return candidates
    }

    fun isDeletable(file: File, outDir: File): Boolean {
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile) return false
        val root = outDir.canonicalFile
        val canonical = file.canonicalFile
        return canonical.path.startsWith(root.path + File.separator)
    }

    fun pruneEmptyParents(dir: File?, root: File) {
        var current = dir
        while (current != null && current != root &&
            current.path.startsWith(root.path + File.separator) &&
            !Files.isSymbolicLink(current.toPath())
        ) {
            if (!current.delete()) return // non-empty: stop climbing
            current = current.parentFile
        }
    }
}
