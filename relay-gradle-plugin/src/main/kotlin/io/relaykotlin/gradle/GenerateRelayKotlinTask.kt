package io.relaykotlin.gradle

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

    @TaskAction
    fun generate() {
        val runner = RelayCompilerRunner(compilerCommand.get())

        if (runRelayCompiler.get()) {
            val exitCode = runner.runCompiler(project.projectDir)
            if (exitCode != 0) {
                throw GradleException("relay-compiler exited with code $exitCode")
            }
        }

        val artifacts = artifactDirectory.orNull?.asFile
        val outDir = outputDirectory.get().asFile
        if (outDir.exists()) {
            outDir.deleteRecursively()
        }
        outDir.mkdirs()

        if (artifacts != null && artifacts.exists()) {
            val files = runner.generateKotlinFromArtifacts(
                artifactDir = artifacts,
                outputDir = outDir,
                packageName = packageName.get(),
                schemaFile = schemaFile.orNull?.asFile,
            )
            logger.lifecycle("Relay-Kotlin generated ${files.size} Kotlin file(s) into ${outDir.path}")
        } else {
            logger.lifecycle("Relay-Kotlin artifact directory not found: ${artifacts?.path}; skipping codegen.")
        }
    }
}
