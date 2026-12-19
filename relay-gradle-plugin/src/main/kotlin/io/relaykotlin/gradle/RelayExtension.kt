package io.relaykotlin.gradle

import io.relaykotlin.compiler.RelayCompilerRunner
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

public abstract class RelayExtension @Inject constructor(objects: ObjectFactory) {
    public val packageName: Property<String> = objects.property(String::class.java)
        .convention("io.relaykotlin.generated")

    /** Directory relay-compiler writes artifacts to (`artifactDirectory` in relay.config). */
    public val artifactDirectory: DirectoryProperty = objects.directoryProperty()

    public val outputDirectory: DirectoryProperty = objects.directoryProperty()

    public val schemaFile: RegularFileProperty = objects.fileProperty()

    /**
     * Client schema extension SDL files (the same files passed to
     * relay-compiler via `schemaExtensions`); merged with [schemaFile] so
     * client-extension fields are typed in generated Kotlin.
     */
    public val clientSchemaFiles: ConfigurableFileCollection = objects.fileCollection()

    /**
     * JS/TS files/directories carrying `@relayField` Relay Resolver
     * docblocks; return types are merged so resolver fields are typed.
     */
    public val resolverSourceFiles: ConfigurableFileCollection = objects.fileCollection()

    /**
     * Primary path (default): invoke the official Meta relay-compiler before
     * Kotlin codegen, so GraphQL validation/transforms are the compiler's.
     * Set to false only when artifacts are committed/pre-generated elsewhere.
     */
    public val runRelayCompiler: Property<Boolean> = objects.property(Boolean::class.java)
        .convention(true)

    /**
     * Compiler invocation. Defaults to the version-pinned
     * `npx --yes relay-compiler@21.0.1`; point it at a project-local binary
     * (e.g. `listOf("./node_modules/.bin/relay-compiler")`) when the project
     * pins relay-compiler in its own package.json.
     */
    public val compilerCommand: ListProperty<String> = objects.listProperty(String::class.java)
        .convention(RelayCompilerRunner.DEFAULT_COMMAND)

    /** Explicit relay.config file; when unset the compiler searches upward from [compilerWorkingDirectory]. */
    public val compilerConfigFile: RegularFileProperty = objects.fileProperty()

    /** Working directory for the compiler process; defaults to the project directory. */
    public val compilerWorkingDirectory: DirectoryProperty = objects.directoryProperty()

    public val compilerTimeoutSeconds: Property<Long> = objects.property(Long::class.java)
        .convention(RelayCompilerRunner.DEFAULT_TIMEOUT_SECONDS)

    /**
     * Files the official compiler reads, tracked as inputs of the
     * `runRelayCompiler` task so document/config changes re-run it
     * (parity item 13). Convention: `relay.config.json`, `package.json`,
     * `package-lock.json`, and JS/TS/GraphQL sources under `src/` of the
     * compiler working directory (artifact directory excluded). Add with
     * `compilerInputs.from(...)`, or replace entirely with
     * `compilerInputs.setFrom(...)` for non-standard layouts — in
     * particular when documents live outside `src/` or the compiler
     * binary/version pin is not captured by package.json.
     */
    public val compilerInputs: ConfigurableFileCollection = objects.fileCollection()
}
