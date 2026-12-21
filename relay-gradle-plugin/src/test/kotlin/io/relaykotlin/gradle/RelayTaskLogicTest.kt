package io.relaykotlin.gradle

import io.relaykotlin.compiler.KotlinCodeGenerator
import org.gradle.api.GradleException
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Loop8 regression tests for the plugin task logic extracted from the
 * Gradle tasks (fail-fast inputs, package/scalar validation, symlink
 * stale-cleanup guards, compiler artifact staging). These run as
 * plain unit tests; the end-to-end task behavior is covered by
 * [RelayGradlePluginTest] TestKit tests.
 */
class RelayTaskLogicTest {

    // ---- fail-fast missing inputs -------------------------------------

    @Test
    fun missingSchemaFileFailsFast(@TempDir dir: File) {
        val e = assertFailsWith<GradleException> {
            RelayInputValidation.requireExistingInputs(
                File(dir, "nope.graphql"), emptyList(), emptyList(),
            )
        }
        assertTrue(e.message!!.contains("relay.schemaFile"), e.message)
        assertTrue(e.message!!.contains("nope.graphql"), e.message)
    }

    @Test
    fun missingClientSchemaAndResolverInputsFailFast(@TempDir dir: File) {
        val e1 = assertFailsWith<GradleException> {
            RelayInputValidation.requireExistingInputs(
                null, listOf(File(dir, "client.graphql")), emptyList(),
            )
        }
        assertTrue(e1.message!!.contains("relay.clientSchemaFiles"), e1.message)
        val e2 = assertFailsWith<GradleException> {
            RelayInputValidation.requireExistingInputs(
                null, emptyList(), listOf(File(dir, "resolvers")),
            )
        }
        assertTrue(e2.message!!.contains("relay.resolverSourceFiles"), e2.message)
    }

    @Test
    fun existingInputsPassIncludingResolverDirectory(@TempDir dir: File) {
        val schema = File(dir, "schema.graphql").apply { writeText("type Query { id: ID }") }
        val client = File(dir, "client.graphql").apply { writeText("scalar DateTime") }
        val resolvers = File(dir, "resolvers").apply { mkdirs() }
        RelayInputValidation.requireExistingInputs(schema, listOf(client), listOf(resolvers))
        RelayInputValidation.requireExistingInputs(null, emptyList(), emptyList())
    }

    // ---- packageName / scalarTypes validation -------------------------

    @Test
    fun validPackageNamesPass() {
        RelayInputValidation.requireValidPackageName("com.example.graphql.generated")
        RelayInputValidation.requireValidPackageName("generated")
        RelayInputValidation.requireValidPackageName("com.example.my_app2")
    }

    @Test
    fun packageNameTraversalAndInjectionRejected() {
        for (bad in listOf(
            "../outside", "com.example/../outside", "com..example",
            ".com.example", "com.example.", "", "com.example-gen",
            "com.example\nimport evil", "com.object.generated",
            "com.1example", "com.example;evil",
        )) {
            assertFailsWith<GradleException>("expected rejection: $bad") {
                RelayInputValidation.requireValidPackageName(bad)
            }
        }
    }

    @Test
    fun scalarTypesShapeValidated() {
        RelayInputValidation.requireValidScalarTypes(
            mapOf("DateTime" to "java.time.Instant"),
        )
        assertFailsWith<GradleException> {
            RelayInputValidation.requireValidScalarTypes(mapOf("Date Time" to "java.time.Instant"))
        }
        assertFailsWith<GradleException> {
            RelayInputValidation.requireValidScalarTypes(mapOf("DateTime" to "Instant"))
        }
        assertFailsWith<GradleException> {
            RelayInputValidation.requireValidScalarTypes(
                mapOf("DateTime" to "java.time.Instant; evil()"),
            )
        }
    }

    // ---- stale-output symlink guards ----------------------------------

    @Test
    fun staleCandidatesDoNotFollowSymlinksOutsideOutput(@TempDir dir: File) {
        val outDir = File(dir, "out").apply { mkdirs() }
        val outside = File(dir, "outside").apply { mkdirs() }
        val outsideFile = File(outside, "Victim.kt").apply {
            writeText(KotlinCodeGenerator.GENERATED_HEADER + "\npackage victim\n")
        }
        // Symlinked file and symlinked directory inside the output tree,
        // both pointing outside, plus a manifest entry naming the
        // outside file through the symlinked directory.
        Files.createSymbolicLink(
            File(outDir, "Linked.kt").toPath(), outsideFile.toPath(),
        )
        Files.createSymbolicLink(
            File(outDir, "linked-dir").toPath(), outside.toPath(),
        )
        File(outDir, ".relay-generated-files.txt").writeText(
            "linked-dir/Victim.kt\n../outside/Victim.kt\n",
        )
        // A genuine stale generated file inside the output tree.
        val stale = File(outDir, "com/example/Old.kt").apply {
            parentFile.mkdirs()
            writeText(KotlinCodeGenerator.GENERATED_HEADER + "\npackage com.example\n")
        }

        val candidates = RelayStaleOutputs.candidates(outDir)
        assertEquals(setOf(stale.canonicalFile), candidates)
        assertFalse(RelayStaleOutputs.isDeletable(outsideFile, outDir))
        assertFalse(RelayStaleOutputs.isDeletable(File(outDir, "Linked.kt"), outDir))
        assertTrue(RelayStaleOutputs.isDeletable(stale, outDir))
        assertTrue(outsideFile.exists())
    }

    // ---- compiler artifact staging ------------------------------------

    @Test
    fun stagingRestoresPreviousArtifactsOnFailure(@TempDir dir: File) {
        val artifacts = File(dir, "__generated__").apply { mkdirs() }
        val committed = File(artifacts, "UserRow_user.graphql.js").apply {
            writeText("committed")
        }
        val nested = File(artifacts, "sub/Feed_query.graphql.json").apply {
            parentFile.mkdirs()
            writeText("nested")
        }
        val handWritten = File(artifacts, "README.md").apply { writeText("keep") }

        val staged = RelayArtifactStaging.stage(artifacts, dir)
        assertTrue(staged != null)
        assertFalse(committed.exists(), "staged away before compiler runs")
        assertTrue(handWritten.exists(), "non-artifact files are never staged")

        // Compiler produces a partial artifact, then fails.
        File(artifacts, "Partial_query.graphql.js").writeText("partial")
        staged.restore(artifacts)

        assertEquals("committed", committed.readText())
        assertEquals("nested", nested.readText())
        assertFalse(File(artifacts, "Partial_query.graphql.js").exists())
        assertTrue(handWritten.exists())
        // Backup directory is cleaned up after restore.
        assertTrue(
            dir.listFiles()!!.none { it.name.startsWith(".relay-kotlin-artifacts-backup-") },
        )
    }

    @Test
    fun stagingDiscardKeepsNewArtifactsAndDropsBackup(@TempDir dir: File) {
        val artifacts = File(dir, "__generated__").apply { mkdirs() }
        File(artifacts, "Old_query.graphql.js").writeText("old")
        val staged = RelayArtifactStaging.stage(artifacts, dir)
        assertTrue(staged != null)
        // Compiler succeeds with a renamed operation only.
        File(artifacts, "New_query.graphql.js").writeText("new")
        staged.discard()
        assertFalse(File(artifacts, "Old_query.graphql.js").exists())
        assertEquals("new", File(artifacts, "New_query.graphql.js").readText())
        assertTrue(
            dir.listFiles()!!.none { it.name.startsWith(".relay-kotlin-artifacts-backup-") },
        )
    }

    @Test
    fun stagingRefusesArtifactDirContainingWorkingDir(@TempDir dir: File) {
        val artifacts = File(dir, "project").apply { mkdirs() }
        File(artifacts, "UserRow_user.graphql.js").writeText("x")
        val working = File(artifacts, "app").apply { mkdirs() }
        assertFailsWith<GradleException> {
            RelayArtifactStaging.stage(artifacts, working)
        }
        assertTrue(File(artifacts, "UserRow_user.graphql.js").exists())
    }

    @Test
    fun stagingWithNoArtifactsIsNoOp(@TempDir dir: File) {
        val artifacts = File(dir, "__generated__").apply { mkdirs() }
        assertEquals(null, RelayArtifactStaging.stage(artifacts, dir))
        assertEquals(
            null,
            RelayArtifactStaging.stage(File(dir, "missing"), dir),
        )
    }

    // ---- loop8: bytecode target + API leak ----------------------------

    @Test
    fun pluginAndAdapterClassesTargetJvm17() {
        // The plugin runs in the Gradle daemon; a JVM 21 target made it
        // unloadable on a JDK 17 daemon (UnsupportedClassVersionError).
        // Class-file major version 61 == Java 17.
        for (resource in listOf(
            "/io/relaykotlin/gradle/GenerateRelayKotlinTask.class",
            "/io/relaykotlin/gradle/RelayGradlePlugin.class",
            "/io/relaykotlin/compiler/RelayCompilerRunner.class",
        )) {
            val bytes = javaClass.getResourceAsStream(resource)!!.readBytes()
            val major = ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
            assertEquals(61, major, "$resource must target JVM 17")
        }
    }

    @Test
    fun manifestNameConstantDoesNotLeakIntoPublicApi() {
        // A companion-object const is hoisted to a public static final
        // field on the task class; the manifest name is an
        // implementation detail and must not be public API.
        assertTrue(
            GenerateRelayKotlinTask::class.java.fields.none {
                it.name == "MANIFEST_NAME"
            },
        )
    }
}
