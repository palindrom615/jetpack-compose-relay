package io.relaykotlin.compiler

import java.io.File
import java.util.concurrent.TimeUnit

/** The official relay-compiler failed, timed out, or could not be started. */
public class RelayCompilerException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

public data class RelayCompilerResult(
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
public class RelayCompilerRunner(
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
    public fun runCompiler(workingDir: File, configFile: File? = null): RelayCompilerResult {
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
    public fun compileAndGenerate(
        workingDir: File,
        artifactDir: File,
        outputDir: File,
        packageName: String,
        configFile: File? = null,
        schemaFile: File? = null,
        clientSchemaFiles: List<File> = emptyList(),
        resolverSourceFiles: List<File> = emptyList(),
        scalarTypes: Map<String, String> = emptyMap(),
        /** See [KotlinCodeGenerator.generate]'s `composeImmutable`. */
        composeImmutable: Boolean = false,
    ): List<File> {
        runCompiler(workingDir, configFile)
        return generateKotlinFromArtifacts(
            artifactDir, outputDir, packageName, schemaFile,
            clientSchemaFiles, resolverSourceFiles, scalarTypes, composeImmutable,
        )
    }

    /**
     * Generates Kotlin from already-emitted relay-compiler artifacts
     * (`.graphql.js` / `.graphql.ts` / `.graphql.json`) in [artifactDir].
     * Use when artifacts are committed or produced by an external step;
     * otherwise prefer [compileAndGenerate].
     */
    public fun generateKotlinFromArtifacts(
        artifactDir: File,
        outputDir: File,
        packageName: String,
        schemaFile: File? = null,
        /**
         * Client schema extension SDL files (the same files passed to
         * relay-compiler via `schemaExtensions`): merged with the server
         * schema so client-extension fields are typed in generated Kotlin.
         */
        clientSchemaFiles: List<File> = emptyList(),
        /**
         * JS/TS source files (or directories scanned recursively) carrying
         * `@relayField` Relay Resolver docblocks: their return types are
         * merged into the schema so resolver fields are typed.
         */
        resolverSourceFiles: List<File> = emptyList(),
        /**
         * Custom scalar type mapping (loop5 L5-7): GraphQL scalar name ->
         * fully-qualified Kotlin type (e.g. `"DateTime" to
         * "java.time.Instant"`). See [KotlinCodeGenerator.generate].
         */
        scalarTypes: Map<String, String> = emptyMap(),
        /** See [KotlinCodeGenerator.generate]'s `composeImmutable`. */
        composeImmutable: Boolean = false,
    ): List<File> {
        // Fail fast on missing inputs (loop8): a typo'd schema/client
        // schema/resolver path used to be silently ignored, degrading
        // every field to Any? with a successful build. Likewise zero
        // artifacts used to succeed whenever a schema-types file was
        // generated. All validation happens before any file is written.
        if (!artifactDir.isDirectory) {
            throw RelayCompilerException(
                "relay-compiler artifact directory does not exist: ${artifactDir.path}",
            )
        }
        if (schemaFile != null && !schemaFile.isFile) {
            throw RelayCompilerException(
                "GraphQL schema file does not exist: ${schemaFile.path} " +
                    "(pass schemaFile = null to generate without a schema)",
            )
        }
        for (file in clientSchemaFiles) {
            if (!file.isFile) {
                throw RelayCompilerException(
                    "Client schema file does not exist: ${file.path}",
                )
            }
        }
        for (file in resolverSourceFiles) {
            if (!file.exists()) {
                throw RelayCompilerException(
                    "Relay Resolver source path does not exist: ${file.path}",
                )
            }
        }
        val artifactFiles = artifactDir.walkTopDown()
            .filter { it.isFile && ARTIFACT_SUFFIXES.any { suffix -> it.name.endsWith(suffix) } }
            .sortedBy { it.path }
            .toList()
        if (artifactFiles.isEmpty()) {
            throw RelayCompilerException(
                "No relay-compiler artifacts (.graphql.js/.graphql.ts/.graphql.json) " +
                    "found in ${artifactDir.path}; run relay-compiler first or check " +
                    "the artifact directory",
            )
        }
        // Artifact basename collisions (loop8): two artifacts with the
        // same basename in different directories would overwrite each
        // other's generated .kt file silently.
        fun outName(file: File): String =
            ARTIFACT_SUFFIXES.fold(file.name) { name, suffix -> name.removeSuffix(suffix) } + ".kt"
        val byOutName = artifactFiles.groupBy { outName(it) }
        val collisions = byOutName.filterValues { it.size > 1 }
        if (collisions.isNotEmpty()) {
            throw RelayCompilerException(
                "Artifact basename collision: " + collisions.entries.joinToString("; ") { (out, files) ->
                    "$out would be generated from ${files.joinToString(", ") { it.path }}"
                } + "; rename one of the operations/fragments",
            )
        }
        if ("RelaySchemaTypes.kt" in byOutName) {
            throw RelayCompilerException(
                "Artifact ${byOutName.getValue("RelaySchemaTypes.kt").first().path} would " +
                    "overwrite the generated RelaySchemaTypes.kt; rename that operation/fragment",
            )
        }

        val generated = mutableListOf<File>()
        val packageDir = File(outputDir, packageName.replace('.', File.separatorChar))
        if (!packageDir.mkdirs() && !packageDir.isDirectory) {
            throw RelayCompilerException(
                "Could not create generated-sources directory: ${packageDir.path}",
            )
        }

        val sdl = listOfNotNull(schemaFile) + clientSchemaFiles
        var schema = if (sdl.isEmpty()) {
            null
        } else {
            GraphQLSchemaParser.parse(sdl.joinToString("\n") { it.readText() })
        }
        fun resolverSources(): List<File> = resolverSourceFiles.flatMap { file ->
            if (file.isDirectory) {
                file.walkTopDown().filter {
                    it.isFile && (it.name.endsWith(".js") || it.name.endsWith(".ts") ||
                        it.name.endsWith(".tsx") || it.name.endsWith(".jsx"))
                }.sortedBy { it.path }.toList()
            } else {
                listOf(file)
            }
        }
        val sources = resolverSources()
        val resolverDefs = sources.flatMap { RelayResolverDocblocks.parse(it.readText()) }
        val resolverTypeDefs = sources.flatMap { RelayResolverDocblocks.parseTypes(it.readText()) }
        if (resolverDefs.isNotEmpty() || resolverTypeDefs.isNotEmpty()) {
            schema = (schema ?: GraphQLSchema())
                .withResolverFields(resolverDefs, resolverTypeDefs)
        }

        val artifacts = artifactFiles.map { file ->
            try {
                RelayArtifactParser.parse(file.readText())
            } catch (e: Exception) {
                throw RelayCompilerException(
                    "Failed to parse relay-compiler artifact ${file.path}: ${e.message}",
                    e,
                )
            }
        }
        // Duplicate definition names across the set would redeclare the
        // same generated object in one package.
        val definitionNames = artifacts.map { artifact ->
            when (artifact) {
                is ParsedRelayArtifact.RequestArtifact -> artifact.request.params.name
                is ParsedRelayArtifact.FragmentArtifact -> artifact.fragment.name
                is ParsedRelayArtifact.SplitOperationArtifact -> artifact.operation.name
                is ParsedRelayArtifact.InlineDataFragmentArtifact -> artifact.name
            }
        }
        val duplicateNames = definitionNames.groupingBy { it }.eachCount()
            .filterValues { it > 1 }.keys
        if (duplicateNames.isNotEmpty()) {
            throw RelayCompilerException(
                "Duplicate Relay definition name(s) in artifact set: " +
                    duplicateNames.sorted().joinToString(", ") +
                    "; each operation/fragment must be defined once",
            )
        }
        val inlineFragments = synthesizeInlineFragments(artifacts, schema)
        // Fragment definitions across the set (loop7): ResolverData
        // selection-limiting resolves spreads inside client-edge
        // sub-selections through this map.
        val fragmentDefinitions = buildMap {
            for (artifact in artifacts) {
                when (artifact) {
                    is ParsedRelayArtifact.FragmentArtifact ->
                        put(artifact.fragment.name, artifact.fragment)
                    is ParsedRelayArtifact.RequestArtifact ->
                        put(artifact.request.fragment.name, artifact.request.fragment)
                    else -> Unit
                }
            }
            putAll(inlineFragments)
        }

        if (schema != null && (schema.enums.isNotEmpty() || schema.inputs.isNotEmpty() || schema.possibleTypes.isNotEmpty())) {
            val schemaTypesFile = File(packageDir, "RelaySchemaTypes.kt")
            schemaTypesFile.writeText(
                KotlinCodeGenerator.generateSchemaTypes(schema, packageName, scalarTypes, composeImmutable),
            )
            generated.add(schemaTypesFile)
        }

        artifactFiles.zip(artifacts).forEach { (file, artifact) ->
            val kotlinCode = KotlinCodeGenerator.generate(
                artifact, packageName, schema, inlineFragments, scalarTypes,
                fragmentDefinitions = fragmentDefinitions,
                composeImmutable = composeImmutable,
            )
            val outFile = File(packageDir, outName(file))
            outFile.writeText(kotlinCode)
            generated.add(outFile)
        }

        return generated
    }

    /**
     * `@inline` fragment artifacts carry only a name; their selections and
     * type are recovered from `InlineDataFragmentSpread`s in the artifacts
     * that spread them. The compiler emits identical selections at every
     * spread site, but spread-site parent types can differ (the fragment
     * is defined on an interface/union and spread under different
     * concrete types): the definition type is then the common abstract
     * type from the schema, not whichever spread came first (loop8).
     * Inconsistent selections, or parent types with no common abstract
     * type (or no schema to prove one), fail fast.
     */
    private fun synthesizeInlineFragments(
        artifacts: List<ParsedRelayArtifact>,
        schema: GraphQLSchema?,
    ): Map<String, io.relaykotlin.runtime.query.ReaderFragment> {
        data class SpreadSite(
            val parentType: String,
            val spread: io.relaykotlin.runtime.query.ReaderSelection.InlineDataFragmentSpread,
        )
        val sites = mutableMapOf<String, MutableList<SpreadSite>>()
        fun baseType(ref: GraphQLTypeRef?): String? = when (ref) {
            is GraphQLTypeRef.Named -> ref.name
            is GraphQLTypeRef.ListType -> baseType(ref.element)
            null -> null
        }
        fun walk(
            selections: List<io.relaykotlin.runtime.query.ReaderSelection>,
            parentType: String,
        ) {
            for (sel in selections) {
                when (sel) {
                    is io.relaykotlin.runtime.query.ReaderSelection.InlineDataFragmentSpread -> {
                        sites.getOrPut(sel.name) { mutableListOf() }
                            .add(SpreadSite(parentType, sel))
                        walk(sel.selections, parentType)
                    }
                    is io.relaykotlin.runtime.query.ReaderSelection.LinkedField -> {
                        val child = sel.concreteType
                            ?: baseType(schema?.resolveFieldType(parentType, sel.name))
                            ?: parentType
                        walk(sel.selections, child)
                    }
                    is io.relaykotlin.runtime.query.ReaderSelection.InlineFragment ->
                        walk(sel.selections, sel.type)
                    is io.relaykotlin.runtime.query.ReaderSelection.ClientEdgeToClientObject ->
                        walk(
                            sel.linkedField.selections,
                            sel.concreteType ?: sel.linkedField.concreteType
                                ?: baseType(schema?.resolveFieldType(parentType, sel.backingField.name))
                                ?: parentType,
                        )
                    is io.relaykotlin.runtime.query.ReaderSelection.ClientEdgeToServerObject ->
                        walk(
                            sel.linkedField.selections,
                            sel.linkedField.concreteType
                                ?: baseType(schema?.resolveFieldType(parentType, sel.backingField.name))
                                ?: parentType,
                        )
                    is io.relaykotlin.runtime.query.ReaderSelection.Condition ->
                        walk(sel.selections, parentType)
                    is io.relaykotlin.runtime.query.ReaderSelection.ClientExtension ->
                        walk(sel.selections, parentType)
                    is io.relaykotlin.runtime.query.ReaderSelection.RequiredField ->
                        walk(listOf(sel.field), parentType)
                    is io.relaykotlin.runtime.query.ReaderSelection.CatchField ->
                        walk(listOf(sel.field), parentType)
                    else -> Unit
                }
            }
        }
        for (artifact in artifacts) {
            when (artifact) {
                is ParsedRelayArtifact.RequestArtifact ->
                    walk(artifact.request.fragment.selections, artifact.request.fragment.type)
                is ParsedRelayArtifact.FragmentArtifact ->
                    walk(artifact.fragment.selections, artifact.fragment.type)
                else -> Unit
            }
        }
        return sites.mapValues { (name, spreadSites) ->
            val first = spreadSites.first()
            for (site in spreadSites.drop(1)) {
                if (site.spread.selections != first.spread.selections ||
                    site.spread.argumentDefinitions != first.spread.argumentDefinitions
                ) {
                    throw RelayCompilerException(
                        "@inline fragment '$name' is spread with inconsistent selections/" +
                            "argument definitions; regenerate artifacts with relay-compiler",
                    )
                }
            }
            val parentTypes = spreadSites.map { it.parentType }.distinct()
            val type = if (parentTypes.size == 1) {
                parentTypes.first()
            } else {
                // Common abstract type: smallest possible-types set that
                // covers every spread-site parent type (a parent type
                // covers itself).
                val candidates = schema?.possibleTypes.orEmpty().entries
                    .filter { (abstractType, concretes) ->
                        parentTypes.all { it == abstractType || it in concretes }
                    }
                    .sortedBy { it.value.size }
                candidates.firstOrNull()?.key ?: throw RelayCompilerException(
                    "@inline fragment '$name' is spread under different types " +
                        "${parentTypes.sorted()} with no common abstract type" +
                        (if (schema == null) " (no schema was provided to prove one)" else "") +
                        "; pass the schema so the @inline definition type can be recovered",
                )
            }
            io.relaykotlin.runtime.query.ReaderFragment(
                name = name,
                type = type,
                argumentDefinitions = first.spread.argumentDefinitions,
                selections = first.spread.selections,
            )
        }
    }

    public companion object {
        /** Official relay-compiler version matching the React Relay v21.0.1 baseline. */
        public const val RELAY_COMPILER_VERSION: String = "21.0.1"

        /** Version-pinned default invocation via npx. */
        public val DEFAULT_COMMAND: List<String> =
            listOf("npx", "--yes", "relay-compiler@$RELAY_COMPILER_VERSION")

        public const val DEFAULT_TIMEOUT_SECONDS: Long = 300

        private val ARTIFACT_SUFFIXES = listOf(".graphql.js", ".graphql.ts", ".graphql.json")
    }
}
