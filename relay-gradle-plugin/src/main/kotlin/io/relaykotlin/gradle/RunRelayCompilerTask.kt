package io.relaykotlin.gradle

import io.relaykotlin.compiler.RelayCompilerException
import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Runs the official Meta relay-compiler (parity item 13: split out of
 * [GenerateRelayKotlinTask] so Gradle input/output modeling is correct).
 *
 * Previously the compiler ran inside the codegen task whose declared input
 * was the artifact directory — i.e. the compiler's own output. Changing a
 * GraphQL document therefore left the task UP-TO-DATE and the compiler
 * never re-ran. Now:
 *
 * - Inputs: the compiler command, config file, schema file, and
 *   [compilerInputs] (documents + relay.config/package.json by convention;
 *   see `RelayExtension.compilerInputs`).
 * - Output: [artifactDirectory], which [GenerateRelayKotlinTask] consumes
 *   as its input, so codegen re-runs exactly when artifacts change.
 *
 * The task is skipped (`onlyIf`) when `relay.runRelayCompiler` is false,
 * in which case artifacts are expected to be committed/pre-generated.
 */
@CacheableTask
public abstract class RunRelayCompilerTask : DefaultTask() {

    @get:Input
    public abstract val runRelayCompiler: Property<Boolean>

    @get:Input
    public abstract val compilerCommand: ListProperty<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val compilerConfigFile: RegularFileProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val schemaFile: RegularFileProperty

    /**
     * Client schema extension SDL (`schemaExtensions` in relay.config).
     * The official compiler reads these files, so they are inputs of this
     * task as well as of codegen (loop5 L5-2): previously a client-schema
     * change re-ran only `generateRelayKotlin` against stale artifacts.
     */
    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val clientSchemaFiles: ConfigurableFileCollection

    /**
     * Everything else the compiler reads: GraphQL documents, relay config,
     * package.json/lockfile (compiler version pin). The convention covers
     * `relay.config.json`/`relay.config.js`/`.cjs`/`.mjs`, `package.json`,
     * `package-lock.json`/`yarn.lock`/`pnpm-lock.yaml`, and JS/TS/GraphQL
     * sources anywhere under the compiler working directory (excluding
     * `node_modules`, `build`, `.git`, `__generated__`, and the artifact
     * directory), so non-`src/` layouts are tracked too; override with
     * `relay.compilerInputs.setFrom(...)` when that is too broad/narrow.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val compilerInputs: ConfigurableFileCollection

    // A path, not content: what the compiler reads from it is tracked
    // through compilerInputs/compilerConfigFile/schemaFile above. The
    // plugin sets a convention (project directory) so execution never
    // falls back to `project.projectDir` (configuration cache, L5-9).
    @get:Internal
    public abstract val compilerWorkingDirectory: DirectoryProperty

    @get:Input
    public abstract val compilerTimeoutSeconds: Property<Long>

    @get:OutputDirectory
    public abstract val artifactDirectory: DirectoryProperty

    @TaskAction
    public fun runCompiler() {
        val workingDir = compilerWorkingDirectory.orNull?.asFile
            ?: throw GradleException(
                "Relay-Kotlin compiler working directory is not set; " +
                    "set relay.compilerWorkingDirectory (the plugin normally " +
                    "defaults it to the project directory).",
            )
        // Fail fast on configured-but-missing inputs (loop8), same as
        // GenerateRelayKotlinTask: @Optional inputs set to a missing
        // file are treated by Gradle as absent, not as an error.
        val configFile = compilerConfigFile.orNull?.asFile
        if (configFile != null && !configFile.isFile) {
            throw GradleException(
                "Relay-Kotlin: relay.compilerConfigFile does not exist: " +
                    "${configFile.path}. Fix the path, or unset it to let " +
                    "relay-compiler discover its config.",
            )
        }
        RelayInputValidation.requireExistingInputs(
            schemaFile.orNull?.asFile,
            clientSchemaFiles.files.toList(),
            emptyList(),
        )
        val artifacts = artifactDirectory.get().asFile
        // Stage-then-swap (loop8): previous artifacts are moved aside
        // before the compiler runs and only discarded once it has
        // succeeded and produced artifacts. Previously they were
        // deleted up front, so a compiler failure (bad document,
        // missing node, timeout) destroyed committed `__generated__`
        // artifacts that a later `runRelayCompiler=false` build or a
        // `git status` would then show as deleted.
        val staged = RelayArtifactStaging.stage(artifacts, workingDir)
        try {
            val runner = RelayCompilerRunner(
                compilerCommand = compilerCommand.get(),
                timeoutSeconds = compilerTimeoutSeconds.get(),
            )
            val result = try {
                runner.runCompiler(
                    workingDir = workingDir,
                    configFile = configFile,
                )
            } catch (e: RelayCompilerException) {
                throw GradleException(e.message ?: "relay-compiler failed", e)
            }
            logger.lifecycle(
                "Relay-Kotlin: ${result.command.joinToString(" ")} completed in ${workingDir.path}",
            )
            if (result.output.isNotBlank()) {
                logger.info(result.output.trim())
            }
            val artifactFiles = RelayArtifactStaging.artifactFiles(artifacts)
            if (artifactFiles.isEmpty()) {
                throw GradleException(
                    "relay-compiler ran but produced no .graphql.js/.graphql.ts/.graphql.json " +
                        "artifacts in ${artifacts.path}; check that relay.artifactDirectory " +
                        "matches artifactDirectory in your relay.config.",
                )
            }
        } catch (e: Exception) {
            staged?.restore(artifacts)
            throw e
        }
        staged?.discard()
    }
}

/**
 * Moves previous relay-compiler artifacts aside while the compiler
 * re-runs (loop8 stage-then-swap), extracted for unit tests.
 *
 * Stale-artifact removal itself is loop5 L5-2: relay-compiler
 * overwrites artifacts for operations that still exist, but a
 * deleted/renamed operation's artifact would otherwise survive and
 * codegen would regenerate Kotlin for it. Only artifact-suffixed
 * files under the artifact directory are staged; other files are
 * never touched, and symlinks are neither followed nor moved.
 * Refuses when the artifact directory is the working directory or an
 * ancestor of it (a misconfiguration that would stage documents'
 * neighbouring artifacts project-wide).
 */
internal class RelayArtifactStaging private constructor(
    private val backupDir: File,
    private val stagedRelativePaths: List<String>,
) {

    /** Compiler succeeded: the staged previous artifacts are obsolete. */
    fun discard() {
        backupDir.deleteRecursively()
    }

    /**
     * Compiler failed: remove whatever partial artifacts it produced
     * and move the previous artifacts back, so the artifact directory
     * is exactly as it was before the run. If restoring itself fails,
     * the backup is left in place and named in the exception.
     */
    fun restore(artifactDir: File) {
        try {
            for (partial in artifactFiles(artifactDir)) {
                partial.delete()
            }
            for (rel in stagedRelativePaths) {
                val from = File(backupDir, rel)
                val to = File(artifactDir, rel)
                to.parentFile?.mkdirs()
                if (!from.renameTo(to)) {
                    from.copyTo(to, overwrite = true)
                    from.delete()
                }
            }
            backupDir.deleteRecursively()
        } catch (e: Exception) {
            throw GradleException(
                "Relay-Kotlin: relay-compiler failed and restoring the previous " +
                    "artifacts from ${backupDir.path} also failed (${e.message}); " +
                    "the previous artifacts are preserved there.",
                e,
            )
        }
    }

    internal companion object {
        val ARTIFACT_SUFFIXES = listOf(".graphql.js", ".graphql.ts", ".graphql.json")

        fun artifactFiles(artifactDir: File): List<File> {
            if (!artifactDir.isDirectory) return emptyList()
            val result = mutableListOf<File>()
            val stack = ArrayDeque<File>()
            stack.add(artifactDir)
            while (stack.isNotEmpty()) {
                val dir = stack.removeLast()
                val children = dir.listFiles() ?: continue
                for (child in children) {
                    // Never follow symlinks out of the artifact tree.
                    if (java.nio.file.Files.isSymbolicLink(child.toPath())) continue
                    when {
                        child.isDirectory -> stack.add(child)
                        child.isFile && ARTIFACT_SUFFIXES.any { child.name.endsWith(it) } ->
                            result.add(child)
                    }
                }
            }
            return result
        }

        /**
         * Moves existing artifacts under [artifactDir] into a sibling
         * backup directory, or returns null when there is nothing to
         * stage. The backup lives next to (not inside) the artifact
         * directory so it is not part of the task's declared output
         * and the compiler cannot see or overwrite it.
         */
        fun stage(artifactDir: File, workingDir: File): RelayArtifactStaging? {
            val artifacts = artifactDir.canonicalFile
            if (!artifacts.isDirectory) return null
            val working = workingDir.canonicalFile
            if (artifacts == working ||
                working.path.startsWith(artifacts.path + File.separator)
            ) {
                throw GradleException(
                    "Relay-Kotlin artifact directory ${artifacts.path} contains the compiler " +
                        "working directory ${working.path}; refusing to clean stale artifacts " +
                        "there. Set relay.artifactDirectory to the dedicated directory " +
                        "relay-compiler writes to (artifactDirectory in relay.config).",
                )
            }
            val existing = artifactFiles(artifacts)
            if (existing.isEmpty()) return null
            val parent = artifacts.parentFile ?: return null
            val backupDir = File(
                parent,
                ".relay-kotlin-artifacts-backup-" +
                    java.util.UUID.randomUUID().toString(),
            )
            val staged = mutableListOf<String>()
            try {
                for (file in existing) {
                    val rel = file.relativeTo(artifacts).path
                    val to = File(backupDir, rel)
                    to.parentFile?.mkdirs()
                    if (!file.renameTo(to)) {
                        file.copyTo(to, overwrite = false)
                        if (!file.delete()) {
                            throw GradleException(
                                "Relay-Kotlin: could not stage previous artifact " +
                                    "${file.path} before running relay-compiler.",
                            )
                        }
                    }
                    staged.add(rel)
                }
            } catch (e: Exception) {
                // Roll back a partial staging so no artifact is lost
                // between the two directories.
                RelayArtifactStaging(backupDir, staged).restore(artifacts)
                throw e
            }
            return RelayArtifactStaging(backupDir, staged)
        }
    }
}
