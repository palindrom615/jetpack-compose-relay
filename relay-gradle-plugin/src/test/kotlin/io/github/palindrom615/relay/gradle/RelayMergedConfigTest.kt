package io.github.palindrom615.relay.gradle

import org.gradle.api.GradleException
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop9 unit tests for the effective-config construction
 * ([RelayMergedConfig]), JSON round-trip ([JsonWriter]), and fork
 * compiler command resolution ([RelayCompilerProcess]). End-to-end
 * task behavior is covered by [RelayGradlePluginTest] TestKit tests.
 */
class RelayMergedConfigTest {

    @Test
    fun mergeOverridesLanguagePackageAndArtifactDirectory(@TempDir dir: File) {
        val configDir = File(dir, "app").apply { mkdirs() }
        val output = File(dir, "build/generated/source/relay/kotlin")
        val userConfig = JsonParser(
            """
            {
              "src": "./src",
              "schema": "./graphql/schema.graphql",
              "schemaExtensions": ["./graphql/client.graphql", "/abs/local.graphql"],
              "artifactDirectory": "./src/__generated__",
              "language": "javascript",
              "kotlinPackage": "com.old.generated",
              "customScalarTypes": {
                "DateTime": "kotlin.String",
                "Url": { "name": "com.example.Url", "path": "./types/Url" }
              },
              "kotlinComposeImmutable": true,
              "eagerEsModules": false,
              "featureFlags": { "someFlag": true, "limit": 3 }
            }
            """.trimIndent(),
        ).parse() as Map<*, *>

        val mergedText = RelayMergedConfig.mergeJsonConfig(
            userConfig, configDir, "com.example.generated", output,
        )
        val merged = JsonParser(mergedText).parse() as Map<*, *>

        assertEquals("kotlin", merged["language"])
        assertEquals("com.example.generated", merged["kotlinPackage"])
        assertEquals(output.absolutePath, merged["artifactDirectory"])
        // Known path fields rebased to absolute against the config dir.
        assertEquals(File(configDir, "src").canonicalPath, merged["src"])
        assertEquals(
            File(configDir, "graphql/schema.graphql").canonicalPath,
            merged["schema"],
        )
        assertEquals(
            listOf(
                File(configDir, "graphql/client.graphql").canonicalPath,
                "/abs/local.graphql",
            ),
            merged["schemaExtensions"],
        )
        // Everything else preserved verbatim.
        val scalars = merged["customScalarTypes"] as Map<*, *>
        assertEquals("kotlin.String", scalars["DateTime"])
        val url = scalars["Url"] as Map<*, *>
        assertEquals("com.example.Url", url["name"])
        assertEquals(File(configDir, "types/Url").canonicalPath, url["path"])
        assertEquals(true, merged["kotlinComposeImmutable"])
        assertEquals(false, merged["eagerEsModules"])
        val flags = merged["featureFlags"] as Map<*, *>
        assertEquals(true, flags["someFlag"])
        assertEquals(3.0, flags["limit"])
        // Integer values round-trip without a fraction.
        assertTrue(mergedText.contains("\"limit\": 3"), mergedText)
    }

    @Test
    fun synthesizeConfigFromDslSchema(@TempDir dir: File) {
        val text = RelayMergedConfig.synthesizeConfig(
            workingDirectory = dir,
            schemaFile = File(dir, "schema.graphql"),
            clientSchemaFiles = listOf(File(dir, "client.graphql")),
            packageName = "com.example.generated",
            outputDirectory = File(dir, "out"),
        )
        val config = JsonParser(text).parse() as Map<*, *>
        assertEquals(dir.absolutePath, config["src"])
        assertEquals(File(dir, "schema.graphql").absolutePath, config["schema"])
        assertEquals(
            listOf(File(dir, "client.graphql").absolutePath),
            config["schemaExtensions"],
        )
        assertEquals("kotlin", config["language"])
        assertEquals("com.example.generated", config["kotlinPackage"])
        assertEquals(File(dir, "out").absolutePath, config["artifactDirectory"])
    }

    @Test
    fun jsConfigValidationAcceptsKotlinConfig(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            module.exports = {
              src: './src',
              schema: './schema.graphql',
              artifactDirectory: './__generated__',
              language: 'kotlin',
              kotlinPackage: 'com.example.generated',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        val artifactDir = RelayMergedConfig.validateJsConfig(
            values, "com.example.generated",
        )
        assertEquals(File(dir, "__generated__").canonicalPath, artifactDir.path)
    }

    @Test
    fun jsConfigValidationFailsWithExactFix(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            module.exports = {
              src: './src',
              schema: './schema.graphql',
              language: 'javascript',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        val error = assertFailsWith<GradleException> {
            RelayMergedConfig.validateJsConfig(values, "com.example.generated")
        }
        val message = error.message!!
        assertTrue(message.contains("language is \"javascript\""), message)
        assertTrue(message.contains("kotlinPackage is unset/dynamic"), message)
        assertTrue(message.contains("artifactDirectory is unset"), message)
        // Exact lines to put in the JS config.
        assertTrue(message.contains("language: 'kotlin'"), message)
        assertTrue(
            message.contains("kotlinPackage: 'com.example.generated'"),
            message,
        )
        assertTrue(message.contains("relay.config.json"), message)
    }

    @Test
    fun compilerCommandResolutionPrecedence(@TempDir dir: File) {
        val binary = File(dir, "relay").apply {
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(true)
        }
        val envBinary = File(dir, "relay-env").apply {
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(true)
        }
        val command = listOf("npx", "--yes", "@palindrom615/relay-compiler@21.0.1-kotlin.1")
        // Property beats env beats command.
        assertEquals(
            listOf(binary.absolutePath),
            RelayCompilerProcess.resolveCommand(binary, envBinary.path, command),
        )
        assertEquals(
            listOf(envBinary.absolutePath),
            RelayCompilerProcess.resolveCommand(null, envBinary.path, command),
        )
        assertEquals(
            command,
            RelayCompilerProcess.resolveCommand(null, null, command),
        )
        assertEquals(
            command,
            RelayCompilerProcess.resolveCommand(null, "  ", command),
        )
    }

    @Test
    fun missingOrNonExecutableBinaryFailsClearly(@TempDir dir: File) {
        val missing = assertFailsWith<GradleException> {
            RelayCompilerProcess.resolveCommand(
                File(dir, "nope"), null, listOf("npx"),
            )
        }
        assertTrue(
            missing.message!!.contains("relay.compilerBinary"),
            missing.message,
        )
        assertTrue(
            missing.message!!.contains("RELAY_COMPILER_BINARY"),
            missing.message,
        )
        assertTrue(
            missing.message!!.contains("@palindrom615/relay-compiler"),
            missing.message,
        )

        val notExecutable = File(dir, "relay").apply { writeText("x") }
        notExecutable.setExecutable(false)
        val error = assertFailsWith<GradleException> {
            RelayCompilerProcess.resolveCommand(null, notExecutable.path, listOf("npx"))
        }
        assertTrue(error.message!!.contains("not executable"), error.message)
        assertTrue(
            error.message!!.contains("RELAY_COMPILER_BINARY"),
            error.message,
        )
    }

    @Test
    fun emptyCompilerCommandFailsClearly() {
        val error = assertFailsWith<GradleException> {
            RelayCompilerProcess.resolveCommand(null, null, emptyList())
        }
        assertTrue(
            error.message!!.contains("relay.compilerCommand is empty"),
            error.message,
        )
    }

    @Test
    fun mergeRebasesPersistConfigFileAndPreservesRemote(@TempDir dir: File) {
        val configDir = File(dir, "app").apply { mkdirs() }
        val output = File(dir, "build/out")
        val local = JsonParser(
            """
            { "src": "./src", "schema": "./schema.graphql",
              "persistConfig": { "file": "./persisted-queries.json",
                                 "algorithm": "SHA256",
                                 "include_query_text": true } }
            """.trimIndent(),
        ).parse() as Map<*, *>
        val mergedLocal = JsonParser(
            RelayMergedConfig.mergeJsonConfig(local, configDir, "com.example", output),
        ).parse() as Map<*, *>
        val persist = mergedLocal["persistConfig"] as Map<*, *>
        // The merged config lives under build/; a relative manifest path
        // would resolve against the compiler working directory instead
        // of the config directory.
        assertEquals(
            File(configDir, "persisted-queries.json").canonicalPath,
            persist["file"],
        )
        assertEquals("SHA256", persist["algorithm"])
        assertEquals(true, persist["include_query_text"])

        val remote = JsonParser(
            """
            { "src": "./src", "schema": "./schema.graphql",
              "persistConfig": { "url": "https://example.invalid/persist",
                                 "params": { "apiKey": "x" },
                                 "includeQueryText": true } }
            """.trimIndent(),
        ).parse() as Map<*, *>
        val mergedRemote = JsonParser(
            RelayMergedConfig.mergeJsonConfig(remote, configDir, "com.example", output),
        ).parse() as Map<*, *>
        val remotePersist = mergedRemote["persistConfig"] as Map<*, *>
        assertEquals("https://example.invalid/persist", remotePersist["url"])
        assertEquals(true, remotePersist["includeQueryText"])
    }
}
