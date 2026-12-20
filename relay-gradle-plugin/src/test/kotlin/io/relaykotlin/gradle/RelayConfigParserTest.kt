package io.relaykotlin.gradle

import org.gradle.api.GradleException
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop6 L6-6: relay.config auto-read parsing. Pure unit tests (no
 * TestKit) so they also run under the manual kotlinc harness.
 */
class RelayConfigParserTest {

    @Test
    fun parsesJsonConfigFully(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText(
            """
            {
              "src": "./src",
              "schema": "./graphql/schema.graphql",
              "artifactDirectory": "./src/__generated__",
              "schemaExtensions": ["./graphql/client.graphql", "./graphql/local.graphql"],
              "language": "typescript",
              "eagerEsModules": true,
              "customScalarTypes": { "DateTime": "string" },
              "exclude": ["**/node_modules/**"]
            }
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(File(dir, "graphql/schema.graphql").canonicalPath, values.schemaPath)
        assertEquals(File(dir, "src/__generated__").canonicalPath, values.artifactDirectoryPath)
        assertEquals(
            listOf(
                File(dir, "graphql/client.graphql").canonicalPath,
                File(dir, "graphql/local.graphql").canonicalPath,
            ),
            values.schemaExtensionPaths,
        )
        assertEquals(File(dir, "src").canonicalPath, values.srcPath)
        assertEquals("typescript", values.language)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun parsesPackageJsonRelayKey(@TempDir dir: File) {
        val config = File(dir, "package.json")
        config.writeText(
            """{ "name": "app", "relay": { "schema": "./schema.graphql",
               "artifactDirectory": "./__generated__" } }""",
        )
        val values = RelayConfigParser.parse(config)
        assertTrue(values.fromPackageJson)
        assertEquals(File(dir, "schema.graphql").canonicalPath, values.schemaPath)
        assertEquals(File(dir, "__generated__").canonicalPath, values.artifactDirectoryPath)
    }

    @Test
    fun invalidJsonFailsFastWithOptOutGuidance(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText("{ not json")
        val error = assertFailsWith<GradleException> { RelayConfigParser.parse(config) }
        assertTrue(error.message!!.contains("readRelayConfig"), error.message)
    }

    @Test
    fun multiProjectJsonConfigIsSkippedWithWarning(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText(
            """{ "root": "./", "projects": { "app": { "schema": "./schema.graphql" } } }""",
        )
        val values = RelayConfigParser.parse(config)
        assertNull(values.schemaPath)
        assertTrue(values.warnings.single().contains("multi-project"), values.warnings.toString())
    }

    @Test
    fun extractsJsStringAndArrayLiterals(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            /** @type {import('relay-compiler').Config} */
            module.exports = {
              src: './src',
              schema: "./graphql/schema.graphql",
              artifactDirectory: `./src/__generated__`,
              schemaExtensions: [
                './graphql/client.graphql',
                "./graphql/local.graphql",
              ],
              language: 'javascript',
              eagerEsModules: false,
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(File(dir, "graphql/schema.graphql").canonicalPath, values.schemaPath)
        assertEquals(File(dir, "src/__generated__").canonicalPath, values.artifactDirectoryPath)
        assertEquals(2, values.schemaExtensionPaths.size)
        assertEquals("javascript", values.language)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun dynamicJsValuesAreSkippedWithWarningNotExecuted(@TempDir dir: File) {
        val config = File(dir, "relay.config.cjs")
        config.writeText(
            """
            const path = require('path');
            module.exports = {
              schema: path.join(__dirname, 'schema.graphql'),
              artifactDirectory: `${'$'}{__dirname}/__generated__`,
              schemaExtensions: [...sharedExtensions, './client.graphql'],
              language: 'javascript',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertNull(values.schemaPath)
        assertNull(values.artifactDirectoryPath)
        assertTrue(values.schemaExtensionPaths.isEmpty())
        assertEquals("javascript", values.language)
        assertEquals(3, values.warnings.size, values.warnings.toString())
        assertTrue(values.warnings.all { it.contains("Gradle DSL") }, values.warnings.toString())
    }

    @Test
    fun discoverySearchesUpwardWithJsonPrecedence(@TempDir dir: File) {
        val nested = File(dir, "apps/mobile").apply { mkdirs() }
        File(dir, "relay.config.js").writeText("module.exports = {};")
        File(dir, "relay.config.json").writeText("{}")
        File(dir, "package.json").writeText("""{ "relay": {} }""")
        assertEquals(
            File(dir, "relay.config.json").canonicalPath,
            RelayConfigParser.discover(nested)?.canonicalPath,
        )
    }

    @Test
    fun discoveryFallsBackToPackageJsonRelayKey(@TempDir dir: File) {
        File(dir, "package.json").writeText("""{ "name": "app" }""")
        assertNull(RelayConfigParser.discover(dir))
        File(dir, "package.json").writeText("""{ "relay": { "schema": "./s.graphql" } }""")
        assertEquals(
            File(dir, "package.json").canonicalPath,
            RelayConfigParser.discover(dir)?.canonicalPath,
        )
    }

    @Test
    fun jsonParserHandlesEscapesAndNesting() {
        val parsed = JsonParser(
            """{"a": "x\n\u0041", "b": [1, -2.5e3, true, null], "c": {"d": []}}""",
        ).parse() as Map<*, *>
        assertEquals("x\nA", parsed["a"])
        assertEquals(listOf(1.0, -2500.0, true, null), parsed["b"])
        assertEquals(emptyList<Any?>(), (parsed["c"] as Map<*, *>)["d"])
    }
}
