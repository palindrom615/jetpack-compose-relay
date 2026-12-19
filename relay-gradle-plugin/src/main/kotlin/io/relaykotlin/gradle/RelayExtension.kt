package io.relaykotlin.gradle

import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

abstract class RelayExtension @Inject constructor(objects: ObjectFactory) {
    val packageName: Property<String> = objects.property(String::class.java)
        .convention("io.relaykotlin.generated")

    /** Directory relay-compiler writes artifacts to (`artifactDirectory` in relay.config). */
    val artifactDirectory: DirectoryProperty = objects.directoryProperty()

    val outputDirectory: DirectoryProperty = objects.directoryProperty()

    val schemaFile: RegularFileProperty = objects.fileProperty()

    /**
     * Primary path (default): invoke the official Meta relay-compiler before
     * Kotlin codegen, so GraphQL validation/transforms are the compiler's.
     * Set to false only when artifacts are committed/pre-generated elsewhere.
     */
    val runRelayCompiler: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /**
     * Compiler invocation. Defaults to the version-pinned
     * `npx --yes relay-compiler@21.0.1`; point it at a project-local binary
     * (e.g. `listOf("./node_modules/.bin/relay-compiler")`) when the project
     * pins relay-compiler in its own package.json.
     */
    val compilerCommand: ListProperty<String> = objects.listProperty(String::class.java)
        .convention(RelayCompilerRunner.DEFAULT_COMMAND)

    /** Explicit relay.config file; when unset the compiler searches upward from [compilerWorkingDirectory]. */
    val compilerConfigFile: RegularFileProperty = objects.fileProperty()

    /** Working directory for the compiler process; defaults to the project directory. */
    val compilerWorkingDirectory: DirectoryProperty = objects.directoryProperty()

    val compilerTimeoutSeconds: Property<Long> = objects.property(Long::class.java)
        .convention(RelayCompilerRunner.DEFAULT_TIMEOUT_SECONDS)
}
