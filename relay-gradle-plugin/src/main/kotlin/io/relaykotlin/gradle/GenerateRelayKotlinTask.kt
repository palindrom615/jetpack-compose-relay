package io.relaykotlin.gradle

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
        val staleCandidates = staleCandidates(outDir)

        val files = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = artifacts,
            outputDir = outDir,
            packageName = packageName.get(),
            schemaFile = schemaFile.orNull?.asFile,
            clientSchemaFiles = clientSchemaFiles.files.toList(),
            resolverSourceFiles = resolverSourceFiles.files.toList(),
            scalarTypes = scalarTypes.get(),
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
            if (stale !in generated && stale.isFile && stale.delete()) {
                removed++
                pruneEmptyParents(stale.parentFile, outDir.canonicalFile)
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

    private fun staleCandidates(outDir: File): Set<File> {
        val root = outDir.canonicalFile
        val candidates = linkedSetOf<File>()
        val manifest = File(outDir, MANIFEST_NAME)
        if (manifest.isFile) {
            for (line in manifest.readLines()) {
                val rel = line.trim()
                if (rel.isEmpty()) continue
                val file = File(root, rel).canonicalFile
                // Never follow a manifest entry outside the output dir.
                if (file.path.startsWith(root.path + File.separator)) candidates.add(file)
            }
        }
        outDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .forEach { file ->
                val firstLine = runCatching {
                    file.bufferedReader().use { it.readLine() }
                }.getOrNull()
                if (firstLine == KotlinCodeGenerator.GENERATED_HEADER) {
                    candidates.add(file.canonicalFile)
                }
            }
        return candidates
    }

    private fun pruneEmptyParents(dir: File?, root: File) {
        var current = dir
        while (current != null && current != root &&
            current.path.startsWith(root.path + File.separator)
        ) {
            if (!current.delete()) return // non-empty: stop climbing
            current = current.parentFile
        }
    }

    private companion object {
        const val MANIFEST_NAME = ".relay-generated-files.txt"
    }
}
