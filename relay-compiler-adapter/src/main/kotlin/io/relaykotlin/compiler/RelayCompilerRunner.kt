package io.relaykotlin.compiler

import java.io.File
import java.util.concurrent.TimeUnit

/** The official relay-compiler failed, timed out, or could not be started. */
class RelayCompilerException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

data class RelayCompilerResult(
    val command: List<String>,
    val workingDir: File,
    val exitCode: Int,
    /** Combined stdout+stderr of the compiler process. */
    val output: String,
)

/**
 * Primary pipeline: invoke the **official Meta `relay-compiler`** (Rust
 * binary, distributed via npm) and translate its emitted artifacts into
 * type-safe Kotlin via [RelayArtifactParser] and [KotlinCodeGenerator].
 *
 * All GraphQL document parsing, validation, and transforms
 * (`@connection`/`@refetchable` expansion, `@arguments` inlining,
 * `@required`/`@catch` lowering, declarative-mutation handle fields,
 * operation text printing, hash/cacheID computation) are the official
 * compiler's job; this class deliberately does not reimplement any of it.
 * What remains Kotlin-side, and why:
 *
 * - Artifact extraction/parsing ([JsArtifactExtractor], [RelayArtifactParser]):
 *   relay-compiler emits JS modules, not a Kotlin AST, so the artifact object
 *   must be evaluated and mapped onto `relay-runtime` AST types.
 * - Kotlin code generation ([KotlinCodeGenerator]): typed data classes,
 *   `FragmentRef` data masking, sealed polymorphic hierarchies — the
 *   compiler's JS/Flow/TS type generation has no Kotlin target.
 * - Schema SDL parsing ([GraphQLSchemaParser]): only for what artifacts do
 *   not carry — field types for typed codegen, enum/input types, and
 *   abstract-type possible types. It performs no validation; the compiler
 *   already validated documents against the same schema.
 *
 * The default command pins the compiler version matching the parity
 * baseline: `npx --yes relay-compiler@21.0.1`. Projects that pin
 * relay-compiler in their own `package.json` should pass their local binary
 * instead (e.g. `listOf("./node_modules/.bin/relay-compiler")`), which is
 * what `tools/relay-compiler-fixtures` does.
 */
class RelayCompilerRunner(
    private val compilerCommand: List<String> = DEFAULT_COMMAND,
    private val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
) {
    /**
     * Runs relay-compiler in [workingDir], optionally with an explicit
     * [configFile] (passed as the compiler's positional CONFIG argument;
     * otherwise the compiler searches upward from [workingDir] for
     * `relay.config.json` / a `relay` key in `package.json`).
     *
     * @throws RelayCompilerException if the working directory or config file
     *   does not exist, the process cannot be started, it exceeds
     *   [timeoutSeconds], or it exits non-zero. The exception message carries
     *   the command, exit code, and captured compiler output.
     */
    fun runCompiler(workingDir: File, configFile: File? = null): RelayCompilerResult {
        require(compilerCommand.isNotEmpty()) { "compilerCommand must not be empty" }
        if (!workingDir.isDirectory) {
            throw RelayCompilerException(
                "relay-compiler working directory does not exist: ${workingDir.path}",
            )
        }
        if (configFile != null && !configFile.isFile) {
            throw RelayCompilerException(
                "relay-compiler config file does not exist: ${configFile.path}",
            )
        }
        val command = compilerCommand + listOfNotNull(configFile?.absolutePath)
        val process = try {
            ProcessBuilder(command)
                .directory(workingDir)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            throw RelayCompilerException(
                "Failed to start relay-compiler command ${command.joinToString(" ")} " +
                    "in ${workingDir.path}: ${e.message}. " +
                    "Is Node.js installed and relay-compiler@$RELAY_COMPILER_VERSION available?",
                e,
            )
        }
        // Drain output concurrently so a chatty compiler cannot deadlock on
        // a full pipe buffer while we wait.
        val output = StringBuilder()
        val drainer = Thread {
            process.inputStream.bufferedReader().forEachLine { line ->
                synchronized(output) { output.appendLine(line) }
            }
        }.apply { isDaemon = true; start() }

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            drainer.join(1_000)
            throw RelayCompilerException(
                "relay-compiler timed out after ${timeoutSeconds}s " +
                    "(command: ${command.joinToString(" ")}, working dir: ${workingDir.path}).\n" +
                    "Output so far:\n${output.toString().trim()}",
            )
        }
        drainer.join(5_000)
        val result = RelayCompilerResult(
            command = command,
            workingDir = workingDir,
            exitCode = process.exitValue(),
            output = output.toString(),
        )
        if (result.exitCode != 0) {
            throw RelayCompilerException(
                "relay-compiler exited with code ${result.exitCode} " +
                    "(command: ${command.joinToString(" ")}, working dir: ${workingDir.path}).\n" +
                    "Compiler output:\n${result.output.trim()}",
            )
        }
        return result
    }

    /**
     * Full primary path: run the official compiler, then generate Kotlin
     * from the artifacts it wrote to [artifactDir].
     */
    fun compileAndGenerate(
        workingDir: File,
        artifactDir: File,
        outputDir: File,
        packageName: String,
        configFile: File? = null,
        schemaFile: File? = null,
    ): List<File> {
        runCompiler(workingDir, configFile)
        return generateKotlinFromArtifacts(artifactDir, outputDir, packageName, schemaFile)
    }

    /**
     * Generates Kotlin from already-emitted relay-compiler artifacts
     * (`.graphql.js` / `.graphql.ts` / `.graphql.json`) in [artifactDir].
     * Use when artifacts are committed or produced by an external step;
     * otherwise prefer [compileAndGenerate].
     */
    fun generateKotlinFromArtifacts(
        artifactDir: File,
        outputDir: File,
        packageName: String,
        schemaFile: File? = null,
    ): List<File> {
        val generated = mutableListOf<File>()
        val packageDir = File(outputDir, packageName.replace('.', File.separatorChar))
        packageDir.mkdirs()

        val schema = schemaFile?.takeIf { it.exists() }?.let { GraphQLSchemaParser.parse(it.readText()) }
        if (schema != null && (schema.enums.isNotEmpty() || schema.inputs.isNotEmpty() || schema.possibleTypes.isNotEmpty())) {
            val schemaTypesFile = File(packageDir, "RelaySchemaTypes.kt")
            schemaTypesFile.writeText(KotlinCodeGenerator.generateSchemaTypes(schema, packageName))
            generated.add(schemaTypesFile)
        }

        artifactDir.walkTopDown()
            .filter { it.isFile && ARTIFACT_SUFFIXES.any { suffix -> it.name.endsWith(suffix) } }
            .sortedBy { it.path }
            .forEach { file ->
                val artifact = RelayArtifactParser.parse(file.readText())
                val kotlinCode = KotlinCodeGenerator.generate(artifact, packageName, schema)
                val outName = ARTIFACT_SUFFIXES.fold(file.name) { name, suffix ->
                    name.removeSuffix(suffix)
                } + ".kt"
                val outFile = File(packageDir, outName)
                outFile.writeText(kotlinCode)
                generated.add(outFile)
            }

        return generated
    }

    companion object {
        /** Official relay-compiler version matching the React Relay v21.0.1 baseline. */
        const val RELAY_COMPILER_VERSION: String = "21.0.1"

        /** Version-pinned default invocation via npx. */
        val DEFAULT_COMMAND: List<String> =
            listOf("npx", "--yes", "relay-compiler@$RELAY_COMPILER_VERSION")

        const val DEFAULT_TIMEOUT_SECONDS: Long = 300

        private val ARTIFACT_SUFFIXES = listOf(".graphql.js", ".graphql.ts", ".graphql.json")
    }
}
