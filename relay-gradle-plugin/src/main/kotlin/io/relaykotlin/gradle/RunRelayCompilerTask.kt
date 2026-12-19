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
     * Everything else the compiler reads: GraphQL documents, relay config,
     * package.json/lockfile (compiler version pin). The convention covers
     * `relay.config.json`, `package.json`, `package-lock.json`, and
     * JS/TS/GraphQL sources under `src/` (excluding the artifact
     * directory); override with `relay.compilerInputs.setFrom(...)` when
     * the project layout differs.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val compilerInputs: ConfigurableFileCollection

    // A path, not content: what the compiler reads from it is tracked
    // through compilerInputs/compilerConfigFile/schemaFile above.
    @get:Internal
    public abstract val compilerWorkingDirectory: DirectoryProperty

    @get:Input
    public abstract val compilerTimeoutSeconds: Property<Long>

    @get:OutputDirectory
    public abstract val artifactDirectory: DirectoryProperty

    @TaskAction
    public fun runCompiler() {
        val workingDir = compilerWorkingDirectory.orNull?.asFile ?: project.projectDir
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

    private companion object {
        val ARTIFACT_SUFFIXES = listOf(".graphql.js", ".graphql.ts", ".graphql.json")
    }
}
