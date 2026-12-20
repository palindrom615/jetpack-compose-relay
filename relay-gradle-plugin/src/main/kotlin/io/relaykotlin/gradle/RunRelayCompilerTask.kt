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
        cleanStaleArtifacts(workingDir)
        val runner = RelayCompilerRunner(
            compilerCommand = compilerCommand.get(),
            timeoutSeconds = compilerTimeoutSeconds.get(),
        )
        val result = try {
            runner.runCompiler(
                workingDir = workingDir,
                configFile = compilerConfigFile.orNull?.asFile,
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

        val artifacts = artifactDirectory.get().asFile
        val artifactFiles = artifacts.walkTopDown()
            .filter { it.isFile && ARTIFACT_SUFFIXES.any { suffix -> it.name.endsWith(suffix) } }
            .toList()
        if (artifactFiles.isEmpty()) {
            throw GradleException(
                "relay-compiler ran but produced no .graphql.js/.graphql.ts/.graphql.json " +
                    "artifacts in ${artifacts.path}; check that relay.artifactDirectory " +
                    "matches artifactDirectory in your relay.config.",
            )
        }
    }

    /**
     * Deletes previous compiler artifacts before re-running (loop5 L5-2):
     * relay-compiler overwrites artifacts for operations that still exist
     * but a deleted/renamed operation's artifact would otherwise survive
     * and codegen would regenerate Kotlin for it. Only artifact-suffixed
     * files under [artifactDirectory] are removed. Refuses when the
     * artifact directory is the working directory or an ancestor of it
     * (a misconfiguration that would delete documents' neighbouring
     * artifacts project-wide); point `relay.artifactDirectory` at the
     * compiler's dedicated output directory instead.
     */
    private fun cleanStaleArtifacts(workingDir: File) {
        val artifacts = artifactDirectory.get().asFile.canonicalFile
        if (!artifacts.isDirectory) return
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
        artifacts.walkTopDown()
            .filter { it.isFile && ARTIFACT_SUFFIXES.any { suffix -> it.name.endsWith(suffix) } }
            .forEach { it.delete() }
    }

    private companion object {
        val ARTIFACT_SUFFIXES = listOf(".graphql.js", ".graphql.ts", ".graphql.json")
    }
}
