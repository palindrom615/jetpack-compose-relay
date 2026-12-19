package io.relaykotlin.compiler

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [RelayCompilerRunner] process handling, tested with a fake executable
 * script (deterministic, no Node needed), plus one real run of the pinned
 * official relay-compiler from `tools/relay-compiler-fixtures` when its
 * `node_modules` is installed.
 */
class RelayCompilerRunnerTest {

    private fun fakeCompiler(dir: File, script: String): File {
        val file = File(dir, "fake-relay-compiler.sh")
        file.writeText("#!/bin/sh\n$script\n")
        file.setExecutable(true)
        return file
    }

    @Test
    fun defaultCommandPinsOfficialCompilerVersion() {
        assertEquals("21.0.1", RelayCompilerRunner.RELAY_COMPILER_VERSION)
        assertEquals(
            listOf("npx", "--yes", "relay-compiler@21.0.1"),
            RelayCompilerRunner.DEFAULT_COMMAND,
        )
    }

    @Test
    fun successfulRunCapturesOutputAndPassesConfig(@TempDir tempDir: File) {
        val fake = fakeCompiler(
            tempDir,
            """echo "fake compiler args: $@"; echo "compiled documents: 1" >&2; exit 0""",
        )
        val config = File(tempDir, "relay.config.json").apply { writeText("{}") }
        val result = RelayCompilerRunner(listOf(fake.absolutePath))
            .runCompiler(tempDir, config)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("fake compiler args: ${config.absolutePath}"))
        assertTrue(result.output.contains("compiled documents: 1"))
    }

    @Test
    fun nonZeroExitSurfacesCodeAndOutput(@TempDir tempDir: File) {
        val fake = fakeCompiler(
            tempDir,
            """echo "[ERROR] Unknown field 'titel' on type 'Post'"; exit 1""",
        )
        val error = assertFailsWith<RelayCompilerException> {
            RelayCompilerRunner(listOf(fake.absolutePath)).runCompiler(tempDir)
        }
        assertTrue(error.message!!.contains("exited with code 1"))
        assertTrue(error.message!!.contains("Unknown field 'titel'"))
    }

    @Test
    fun timeoutKillsProcessAndSurfacesOutput(@TempDir tempDir: File) {
        val fake = fakeCompiler(tempDir, """echo "compiling..."; sleep 30""")
        val error = assertFailsWith<RelayCompilerException> {
            RelayCompilerRunner(listOf(fake.absolutePath), timeoutSeconds = 1)
                .runCompiler(tempDir)
        }
        assertTrue(error.message!!.contains("timed out after 1s"))
        assertTrue(error.message!!.contains("compiling..."))
    }

    @Test
    fun missingWorkingDirConfigAndBinaryFailClearly(@TempDir tempDir: File) {
        val runner = RelayCompilerRunner(listOf("relay-compiler-does-not-exist-xyz"))
        val noDir = assertFailsWith<RelayCompilerException> {
            runner.runCompiler(File(tempDir, "nope"))
        }
        assertTrue(noDir.message!!.contains("working directory does not exist"))

        val noConfig = assertFailsWith<RelayCompilerException> {
            runner.runCompiler(tempDir, File(tempDir, "relay.config.json"))
        }
        assertTrue(noConfig.message!!.contains("config file does not exist"))

        val noBinary = assertFailsWith<RelayCompilerException> {
            runner.runCompiler(tempDir)
        }
        assertTrue(noBinary.message!!.contains("Failed to start relay-compiler"))
    }

    @Test
    fun compileAndGenerateRunsCompilerThenCodegen(@TempDir tempDir: File) {
        val artifactDir = File(tempDir, "__generated__").apply { mkdirs() }
        // Fake compiler "emits" an artifact by copying a committed real one.
        val source = File(RelayCompilerFixtures.generatedDir, "FixturesPostCard_post.graphql.js")
        val fake = fakeCompiler(
            tempDir,
            """cp "${source.absolutePath}" "${artifactDir.absolutePath}/FixturesPostCard_post.graphql.js"""",
        )
        val outDir = File(tempDir, "out")
        val generated = RelayCompilerRunner(listOf(fake.absolutePath)).compileAndGenerate(
            workingDir = tempDir,
            artifactDir = artifactDir,
            outputDir = outDir,
            packageName = "com.example.generated",
            schemaFile = RelayCompilerFixtures.schemaFile,
        )
        assertTrue(generated.any { it.name == "FixturesPostCard_post.kt" })
        assertTrue(generated.any { it.name == "RelaySchemaTypes.kt" })
        val code = generated.first { it.name == "FixturesPostCard_post.kt" }.readText()
        assertTrue(code.contains("object FixturesPostCard_post"))
    }

    /**
     * Real official compiler, when installed (`npm ci` in
     * tools/relay-compiler-fixtures). Regenerates into a temp copy of the
     * fixture project and requires byte-identical artifacts to the committed
     * ones — proving provenance end to end through the runner.
     */
    @Test
    fun realPinnedCompilerReproducesCommittedArtifacts(@TempDir tempDir: File) {
        val fixtures = RelayCompilerFixtures.dir
        val binary = File(fixtures, "node_modules/.bin/relay-compiler")
        assumeTrue(binary.exists(), "relay-compiler not installed; run tools/relay-compiler-fixtures/regenerate.sh")

        val project = File(tempDir, "project").apply { mkdirs() }
        File(fixtures, "schema.graphql").copyTo(File(project, "schema.graphql"))
        File(fixtures, "clientSchema.graphql").copyTo(File(project, "clientSchema.graphql"))
        File(fixtures, "relay.config.json").copyTo(File(project, "relay.config.json"))
        File(fixtures, "src").copyRecursively(File(project, "src"))
        File(project, "__generated__").mkdirs()

        val result = RelayCompilerRunner(listOf(binary.absolutePath), timeoutSeconds = 120)
            .runCompiler(project, File(project, "relay.config.json"))
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("Compilation completed"), result.output)

        for (name in RelayCompilerFixtures.artifactNames()) {
            assertEquals(
                RelayCompilerFixtures.artifactText(name),
                File(project, "__generated__/$name").readText(),
                "regenerated $name must be byte-identical to the committed artifact",
            )
        }
    }
}
