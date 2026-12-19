package io.relaykotlin.gradle

import io.relaykotlin.compiler.RelayCompilerException
import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

@CacheableTask
abstract class GenerateRelayKotlinTask : DefaultTask() {

    @get:Input
    abstract val packageName: Property<String>

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val artifactDirectory: DirectoryProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val schemaFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Input
    abstract val runRelayCompiler: Property<Boolean>

    @get:Input
    abstract val compilerCommand: ListProperty<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compilerConfigFile: RegularFileProperty

    // A path, not content: the compiler's own inputs (schema, documents) are
    // tracked through schemaFile/artifactDirectory; full external-input
    // tracking is parity item 13.
    @get:Internal
    abstract val compilerWorkingDirectory: DirectoryProperty

    @get:Input
    abstract val compilerTimeoutSeconds: Property<Long>

    @TaskAction
    fun generate() {
        val runner = RelayCompilerRunner(
            compilerCommand = compilerCommand.get(),
            timeoutSeconds = compilerTimeoutSeconds.get(),
        )

        if (runRelayCompiler.get()) {
            val workingDir = compilerWorkingDirectory.orNull?.asFile ?: project.projectDir
            try {
                val result = runner.runCompiler(
                    workingDir = workingDir,
                    configFile = compilerConfigFile.orNull?.asFile,
                )
                logger.lifecycle(
                    "Relay-Kotlin: ${result.command.joinToString(" ")} " +
                        "completed in ${workingDir.path}",
                )
                if (result.output.isNotBlank()) {
                    logger.info(result.output.trim())
                }
            } catch (e: RelayCompilerException) {
                throw GradleException(e.message ?: "relay-compiler failed", e)
            }
        }

        val artifacts = artifactDirectory.orNull?.asFile
        val outDir = outputDirectory.get().asFile
        if (outDir.exists()) {
            outDir.deleteRecursively()
        }
        outDir.mkdirs()

        if (artifacts == null || !artifacts.exists()) {
            throw GradleException(
                "Relay-Kotlin artifact directory not found: ${artifacts?.path}. " +
                    if (runRelayCompiler.get()) {
                        "relay-compiler ran but produced no artifacts there; check that " +
                            "relay.artifactDirectory matches artifactDirectory in your relay.config."
                    } else {
                        "runRelayCompiler is false, so artifacts must already exist there " +
                            "(or set relay.runRelayCompiler to true to invoke the official " +
                            "relay-compiler@${RelayCompilerRunner.RELAY_COMPILER_VERSION})."
                    },
            )
        }
        val files = runner.generateKotlinFromArtifacts(
            artifactDir = artifacts,
            outputDir = outDir,
            packageName = packageName.get(),
            schemaFile = schemaFile.orNull?.asFile,
        )
        if (files.isEmpty()) {
            throw GradleException(
                "Relay-Kotlin found no .graphql.js/.graphql.ts/.graphql.json artifacts in " +
                    "${artifacts.path}; check relay.artifactDirectory against your relay.config.",
            )
        }
        logger.lifecycle("Relay-Kotlin generated ${files.size} Kotlin file(s) into ${outDir.path}")
    }
}
