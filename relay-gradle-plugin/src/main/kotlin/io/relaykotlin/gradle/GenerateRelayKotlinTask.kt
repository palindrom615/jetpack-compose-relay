package io.relaykotlin.gradle

import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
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
        // Clean only the generated package directory (stale files from
        // renamed/removed operations), never the whole output directory,
        // which the user may have pointed at a shared location.
        val packageDir = File(outDir, packageName.get().replace('.', File.separatorChar))
        if (packageDir.exists()) {
            packageDir.deleteRecursively()
        }
        outDir.mkdirs()

        val files = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = artifacts,
            outputDir = outDir,
            packageName = packageName.get(),
            schemaFile = schemaFile.orNull?.asFile,
            clientSchemaFiles = clientSchemaFiles.files.toList(),
            resolverSourceFiles = resolverSourceFiles.files.toList(),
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
