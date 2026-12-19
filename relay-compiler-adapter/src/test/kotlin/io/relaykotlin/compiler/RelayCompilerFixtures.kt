package io.relaykotlin.compiler

import java.io.File

/**
 * Locates the committed official relay-compiler fixtures
 * (`tools/relay-compiler-fixtures`, relay-compiler 21.0.1; see its README and
 * `regenerate.sh`). Resolution order: `-Drelay.fixtures.dir`, env
 * `RELAY_FIXTURES_DIR`, then walking up from the working directory (works
 * from the repo root, a module directory, and the kotlinc harness).
 */
object RelayCompilerFixtures {

    val dir: File by lazy {
        val explicit = System.getProperty("relay.fixtures.dir")
            ?: System.getenv("RELAY_FIXTURES_DIR")
        if (explicit != null) {
            return@lazy File(explicit).also {
                require(File(it, "__generated__").isDirectory) {
                    "relay fixtures dir $explicit has no __generated__ directory"
                }
            }
        }
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, "tools/relay-compiler-fixtures")
            if (File(candidate, "__generated__").isDirectory) return@lazy candidate
            current = current.parentFile
        }
        error(
            "Could not locate tools/relay-compiler-fixtures from ${System.getProperty("user.dir")}; " +
                "set -Drelay.fixtures.dir or RELAY_FIXTURES_DIR",
        )
    }

    val generatedDir: File get() = File(dir, "__generated__")
    val schemaFile: File get() = File(dir, "schema.graphql")
    val clientSchemaFile: File get() = File(dir, "clientSchema.graphql")
    val srcDir: File get() = File(dir, "src")

    fun artifactNames(): List<String> =
        generatedDir.listFiles { f -> f.name.endsWith(".graphql.js") }
            .orEmpty().map { it.name }.sorted()

    fun artifactText(name: String): String = File(generatedDir, name).readText()

    fun parse(name: String): ParsedRelayArtifact = RelayArtifactParser.parse(artifactText(name))

    fun schema(): GraphQLSchema = GraphQLSchemaParser.parse(schemaFile.readText())
}
