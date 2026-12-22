package io.github.palindrom615.relay.gradle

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
              "language": "kotlin",
              "kotlinPackage": "com.example.generated",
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
        assertEquals("kotlin", values.language)
        assertEquals("com.example.generated", values.kotlinPackage)
        assertEquals(false, values.multiProject)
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
    fun invalidJsonFailsFast(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText("{ not json")
        val error = assertFailsWith<GradleException> { RelayConfigParser.parse(config) }
        assertTrue(error.message!!.contains("could not parse"), error.message)
        assertTrue(error.message!!.contains("kotlinPackage"), error.message)
    }

    @Test
    fun multiProjectJsonConfigIsSkippedWithWarning(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText(
            """{ "root": "./", "projects": { "app": { "schema": "./schema.graphql" } } }""",
        )
        val values = RelayConfigParser.parse(config)
        assertNull(values.schemaPath)
        assertTrue(values.multiProject)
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
              language: 'kotlin',
              kotlinPackage: 'com.example.generated',
              eagerEsModules: false,
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(File(dir, "graphql/schema.graphql").canonicalPath, values.schemaPath)
        assertEquals(File(dir, "src/__generated__").canonicalPath, values.artifactDirectoryPath)
        assertEquals(2, values.schemaExtensionPaths.size)
        assertEquals("kotlin", values.language)
        assertEquals("com.example.generated", values.kotlinPackage)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun dynamicJsValuesAreSkippedWithWarningWhenNotEvaluated(@TempDir dir: File) {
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

    /** Node-evaluation tests skip (pass vacuously) where node is absent. */
    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").redirectErrorStream(true).start()
            .waitFor() == 0
    } catch (e: Exception) {
        false
    }

    @Test
    fun evaluatesDynamicCjsConfigWithNode(@TempDir dir: File) {
        if (!nodeAvailable()) return
        val config = File(dir, "relay.config.cjs")
        config.writeText(
            """
            const path = require('path');
            const base = { src: './src', language: 'kotlin', kotlinPackage: 'com.example.generated' };
            const schemaIn = (name) => path.join(__dirname, 'graphql', name);
            const sharedExtensions = ['./graphql/client.graphql'];
            module.exports = {
              ...base,
              schema: schemaIn('schema.graphql'),
              artifactDirectory: `${'$'}{__dirname}/src/__generated__`,
              schemaExtensions: [...sharedExtensions, './graphql/local.graphql'],
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config, evaluateJs = true)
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
        assertEquals("kotlin", values.language)
        assertEquals("com.example.generated", values.kotlinPackage)
        assertEquals(false, values.multiProject)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun evaluatesDynamicEsmConfigWithNode(@TempDir dir: File) {
        if (!nodeAvailable()) return
        val config = File(dir, "relay.config.mjs")
        config.writeText(
            """
            const root = './app';
            export default {
              src: root,
              schema: `${'$'}{root}/schema.graphql`,
              artifactDirectory: [root, '__generated__'].join('/'),
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config, evaluateJs = true)
        assertEquals(File(dir, "app/schema.graphql").canonicalPath, values.schemaPath)
        assertEquals(File(dir, "app/__generated__").canonicalPath, values.artifactDirectoryPath)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun evaluatesFunctionExportConfigWithNode(@TempDir dir: File) {
        if (!nodeAvailable()) return
        val config = File(dir, "relay.config.js")
        config.writeText(
            "module.exports = () => ({ schema: './schema.graphql', " +
                "artifactDirectory: './__generated__' });",
        )
        val values = RelayConfigParser.parse(config, evaluateJs = true)
        assertEquals(File(dir, "schema.graphql").canonicalPath, values.schemaPath)
        assertEquals(File(dir, "__generated__").canonicalPath, values.artifactDirectoryPath)
    }

    @Test
    fun evaluatedMultiProjectConfigIsSkippedWithWarning(@TempDir dir: File) {
        if (!nodeAvailable()) return
        val config = File(dir, "relay.config.cjs")
        config.writeText(
            """
            const key = 'proj' + 'ects';
            module.exports = {
              [key]: { app: { schema: './schema.graphql' } },
              schema: './top.graphql',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config, evaluateJs = true)
        assertNull(values.schemaPath)
        assertTrue(values.warnings.single().contains("multi-project"), values.warnings.toString())
    }

    @Test
    fun fallsBackToLiteralsWhenNodeIsMissing(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            "module.exports = { schema: './schema.graphql', " +
                "artifactDirectory: someVariable };",
        )
        val values = RelayConfigParser.parse(
            config, evaluateJs = true, nodeExecutable = "relay-kotlin-no-such-node-binary",
        )
        assertEquals(File(dir, "schema.graphql").canonicalPath, values.schemaPath)
        assertNull(values.artifactDirectoryPath)
        assertTrue(
            values.warnings.first().contains("could not evaluate"),
            values.warnings.toString(),
        )
        assertTrue(
            values.warnings.first().contains("falling back to literal extraction"),
            values.warnings.toString(),
        )
    }

    @Test
    fun fallsBackToLiteralsWhenConfigThrows(@TempDir dir: File) {
        if (!nodeAvailable()) return
        val config = File(dir, "relay.config.cjs")
        config.writeText(
            """
            const config = { schema: './schema.graphql' };
            throw new Error('boom from config');
            module.exports = config;
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config, evaluateJs = true)
        assertEquals(File(dir, "schema.graphql").canonicalPath, values.schemaPath)
        assertTrue(
            values.warnings.first().contains("could not evaluate") &&
                values.warnings.first().contains("boom from config"),
            values.warnings.toString(),
        )
    }

    @Test
    fun fallsBackToLiteralsOnEvaluationTimeout(@TempDir dir: File) {
        if (!nodeAvailable()) return
        val config = File(dir, "relay.config.cjs")
        config.writeText(
            """
            const config = { schema: './schema.graphql' };
            while (true) {}
            module.exports = config;
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(
            config, evaluateJs = true, evaluateTimeoutMs = 500,
        )
        assertEquals(File(dir, "schema.graphql").canonicalPath, values.schemaPath)
        assertTrue(
            values.warnings.first().contains("timed out after 500ms"),
            values.warnings.toString(),
        )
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

    // ---- loop8: JS literal extraction hardening ------------------------

    @Test
    fun jsLiteralExtractionIgnoresCommentsAndStrings(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            // schema: './commented-out.graphql',
            /* artifactDirectory: './commented-out-generated', */
            module.exports = {
              note: "schema: './inside-a-string.graphql'",
              schema: './real.graphql',
              artifactDirectory: './real-generated',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(File(dir, "real.graphql").canonicalPath, values.schemaPath)
        assertEquals(
            File(dir, "real-generated").canonicalPath,
            values.artifactDirectoryPath,
        )
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun jsSpreadAndShorthandWarnInsteadOfSilentSkip(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            const base = require('./base.config');
            const schema = './schema.graphql';
            module.exports = {
              ...base,
              schema,
              artifactDirectory: './__generated__',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        // Shorthand value is not guessed; the explicit literal still is.
        assertNull(values.schemaPath)
        assertEquals(
            File(dir, "__generated__").canonicalPath,
            values.artifactDirectoryPath,
        )
        assertTrue(
            values.warnings.any { it.contains("spread") },
            values.warnings.toString(),
        )
        assertTrue(
            values.warnings.any { it.contains("\"schema\"") },
            values.warnings.toString(),
        )
    }

    @Test
    fun jsComputedKeyAndDuplicateKeyWarn(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            module.exports = {
              ['schema']: './computed.graphql',
              artifactDirectory: './first-generated',
              artifactDirectory: './second-generated',
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertNull(values.schemaPath)
        // Duplicate keys resolve last-wins, as JavaScript does.
        assertEquals(
            File(dir, "second-generated").canonicalPath,
            values.artifactDirectoryPath,
        )
        assertTrue(
            values.warnings.any { it.contains("\"schema\"") },
            values.warnings.toString(),
        )
        assertTrue(
            values.warnings.any { it.contains("declared 2 times") },
            values.warnings.toString(),
        )
    }

    @Test
    fun jsProjectsInCommentDoesNotTriggerMultiProjectSkip(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            // projects: { app: { schema: './app.graphql' } }
            module.exports = { schema: './schema.graphql' };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(File(dir, "schema.graphql").canonicalPath, values.schemaPath)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    // ---- persistConfig (persisted query manifest) ----------------------

    @Test
    fun parsesLocalPersistConfigFromJson(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText(
            """
            {
              "schema": "./schema.graphql",
              "persistConfig": {
                "file": "./persisted-queries.json",
                "algorithm": "SHA256",
                "include_query_text": true
              }
            }
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(
            File(dir, "persisted-queries.json").canonicalPath,
            values.persistManifestPath,
        )
        assertEquals(true, values.persistIncludeQueryText)
        assertNull(values.persistRemoteUrl)
        assertTrue(values.warnings.isEmpty(), values.warnings.toString())
    }

    @Test
    fun parsesRemotePersistConfigFromJson(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText(
            """
            {
              "schema": "./schema.graphql",
              "persistConfig": {
                "url": "https://example.invalid/persist",
                "params": { "apiKey": "x" },
                "includeQueryText": false
              }
            }
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertNull(values.persistManifestPath)
        assertEquals("https://example.invalid/persist", values.persistRemoteUrl)
        assertEquals(false, values.persistIncludeQueryText)
    }

    @Test
    fun invalidPersistConfigWarnsInsteadOfGuessing(@TempDir dir: File) {
        val config = File(dir, "relay.config.json")
        config.writeText(
            """{ "schema": "./s.graphql", "persistConfig": { "algorithm": "SHA256" } }""",
        )
        val values = RelayConfigParser.parse(config)
        assertNull(values.persistManifestPath)
        assertNull(values.persistRemoteUrl)
        assertTrue(
            values.warnings.any { it.contains("persistConfig") },
            values.warnings.toString(),
        )
    }

    @Test
    fun extractsLocalPersistConfigFromJsLiterals(@TempDir dir: File) {
        val config = File(dir, "relay.config.js")
        config.writeText(
            """
            module.exports = {
              schema: './schema.graphql',
              persistConfig: { file: './persisted-queries.json', algorithm: 'MD5' },
            };
            """.trimIndent(),
        )
        val values = RelayConfigParser.parse(config)
        assertEquals(
            File(dir, "persisted-queries.json").canonicalPath,
            values.persistManifestPath,
        )
    }
}
