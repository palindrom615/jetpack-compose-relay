package io.relaykotlin.compiler

import java.io.File
import java.io.PrintStream
import kotlin.system.exitProcess

/**
 * Command-line entry point for the official-relay-compiler pipeline, for
 * builds that do not use the Gradle plugin:
 *
 * ```
 * relay-compiler-adapter \
 *   --artifacts build/__generated__ --output build/generated/relay \
 *   --package com.example.relay --schema schema.graphql
 * # or, running the official compiler first:
 * relay-compiler-adapter --run-compiler --working-dir . \
 *   --artifacts __generated__ --output ... --package ...
 * ```
 *
 * Exit codes: 0 success (or --help), 2 usage error, 1 compiler/generation
 * failure. [run] is separate from [main] so tests can drive it without
 * exiting the process.
 */
public object RelayCompilerCli {

    public const val USAGE: String = """Usage: relay-compiler-adapter --artifacts <dir> --output <dir> --package <name> [options]

Generates type-safe Kotlin from official relay-compiler artifacts
(.graphql.js/.graphql.ts/.graphql.json). GraphQL validation/transforms are
the official relay-compiler's job; this tool only translates its artifacts.

Required:
  --artifacts <dir>        Directory containing relay-compiler artifacts
  --output <dir>           Output directory for generated Kotlin sources
  --package <name>         Kotlin package for generated sources

Options:
  --schema <file>          GraphQL SDL schema (typed fields, enums, inputs,
                           possible types); without it fields degrade to Any?
  --client-schema <file>   Client schema extension SDL (repeatable); merged
                           with --schema so client-extension fields are typed
  --resolver-sources <path> JS/TS file or directory with @relayField Relay
                           Resolver docblocks (repeatable); return types are
                           merged so resolver fields are typed
  --scalar-type <S=FQN>    Map a custom GraphQL scalar to a fully-qualified
                           Kotlin type, e.g. DateTime=java.time.Instant
                           (repeatable); unmapped scalars stay Any
  --compose-immutable      Annotate generated data classes with
                           @androidx.compose.runtime.Immutable (opt-in;
                           generated code then requires Compose runtime)
  --run-compiler           Run the official relay-compiler before generating
  --working-dir <dir>      Compiler working directory (default: current dir;
                           only with --run-compiler)
  --config <file>          relay.config.json passed to the compiler
                           (only with --run-compiler)
  --compiler-command <cmd> Compiler command, split on whitespace
                           (default: npx --yes relay-compiler@21.0.1;
                           only with --run-compiler)
  --timeout-seconds <n>    Compiler timeout (default: 300;
                           only with --run-compiler)
  --help                   Print this usage and exit
"""

    public fun run(
        args: Array<String>,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
    ): Int {
        var artifacts: File? = null
        var output: File? = null
        var packageName: String? = null
        var schema: File? = null
        val clientSchemas = mutableListOf<File>()
        val resolverSources = mutableListOf<File>()
        val scalarTypes = mutableMapOf<String, String>()
        var runCompiler = false
        var composeImmutable = false
        var workingDir: File? = null
        var config: File? = null
        var compilerCommand: List<String>? = null
        var timeoutSeconds: Long? = null

        var i = 0
        fun value(flag: String): String? {
            if (i + 1 >= args.size) {
                err.println("Missing value for $flag")
                return null
            }
            i++
            return args[i]
        }
        while (i < args.size) {
            when (val arg = args[i]) {
                "--help", "-h" -> {
                    out.print(USAGE)
                    return 0
                }
                "--artifacts" -> artifacts = value(arg)?.let(::File) ?: return 2
                "--output" -> output = value(arg)?.let(::File) ?: return 2
                "--package" -> packageName = value(arg) ?: return 2
                "--schema" -> schema = value(arg)?.let(::File) ?: return 2
                "--client-schema" -> clientSchemas.add(value(arg)?.let(::File) ?: return 2)
                "--resolver-sources" -> resolverSources.add(value(arg)?.let(::File) ?: return 2)
                "--scalar-type" -> {
                    val raw = value(arg) ?: return 2
                    val parts = raw.split("=", limit = 2)
                    if (parts.size != 2 || parts.any { it.isBlank() }) {
                        err.println("--scalar-type must be <ScalarName>=<fully.qualified.KotlinType>, was: $raw")
                        return 2
                    }
                    scalarTypes[parts[0].trim()] = parts[1].trim()
                }
                "--run-compiler" -> runCompiler = true
                "--compose-immutable" -> composeImmutable = true
                "--working-dir" -> workingDir = value(arg)?.let(::File) ?: return 2
                "--config" -> config = value(arg)?.let(::File) ?: return 2
                "--compiler-command" -> {
                    val raw = value(arg) ?: return 2
                    compilerCommand = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    if (compilerCommand.isEmpty()) {
                        err.println("--compiler-command must not be empty")
                        return 2
                    }
                }
                "--timeout-seconds" -> {
                    val raw = value(arg) ?: return 2
                    timeoutSeconds = raw.toLongOrNull()?.takeIf { it > 0 } ?: run {
                        err.println("--timeout-seconds must be a positive integer, was: $raw")
                        return 2
                    }
                }
                else -> {
                    err.println("Unknown argument: $arg")
                    err.print(USAGE)
                    return 2
                }
            }
            i++
        }

        val missing = listOfNotNull(
            if (artifacts == null) "--artifacts" else null,
            if (output == null) "--output" else null,
            if (packageName.isNullOrBlank()) "--package" else null,
        )
        if (missing.isNotEmpty()) {
            err.println("Missing required argument(s): ${missing.joinToString(", ")}")
            err.print(USAGE)
            return 2
        }
        if (!runCompiler && (workingDir != null || config != null || compilerCommand != null || timeoutSeconds != null)) {
            err.println("--working-dir/--config/--compiler-command/--timeout-seconds require --run-compiler")
            return 2
        }
        if (schema != null && !schema.isFile) {
            err.println("Schema file does not exist: ${schema.path}")
            return 2
        }
        for (file in clientSchemas) {
            if (!file.isFile) {
                err.println("Client schema file does not exist: ${file.path}")
                return 2
            }
        }
        for (file in resolverSources) {
            if (!file.exists()) {
                err.println("Resolver sources path does not exist: ${file.path}")
                return 2
            }
        }

        val runner = RelayCompilerRunner(
            compilerCommand = compilerCommand ?: RelayCompilerRunner.DEFAULT_COMMAND,
            timeoutSeconds = timeoutSeconds ?: RelayCompilerRunner.DEFAULT_TIMEOUT_SECONDS,
        )
        return try {
            val generated = if (runCompiler) {
                runner.compileAndGenerate(
                    workingDir = workingDir ?: File("."),
                    artifactDir = artifacts!!,
                    outputDir = output!!,
                    packageName = packageName!!,
                    configFile = config,
                    schemaFile = schema,
                    clientSchemaFiles = clientSchemas,
                    resolverSourceFiles = resolverSources,
                    scalarTypes = scalarTypes,
                    composeImmutable = composeImmutable,
                )
            } else {
                if (!artifacts!!.isDirectory) {
                    err.println("Artifacts directory does not exist: ${artifacts.path}")
                    return 2
                }
                runner.generateKotlinFromArtifacts(
                    artifactDir = artifacts,
                    outputDir = output!!,
                    packageName = packageName!!,
                    schemaFile = schema,
                    clientSchemaFiles = clientSchemas,
                    resolverSourceFiles = resolverSources,
                    scalarTypes = scalarTypes,
                    composeImmutable = composeImmutable,
                )
            }
            if (generated.isEmpty()) {
                err.println("No relay-compiler artifacts found in ${artifacts!!.path}")
                return 1
            }
            generated.forEach { out.println(it.path) }
            0
        } catch (e: Exception) {
            err.println(e.message ?: e.toString())
            1
        }
    }
}

public fun main(args: Array<String>) {
    exitProcess(RelayCompilerCli.run(args))
}
