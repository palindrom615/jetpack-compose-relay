package io.relaykotlin.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class RelayGradlePluginTest {

    @Test
    fun generatesKotlinFilesFromRelayCompilerArtifacts(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "sample-app"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }

            relay {
                packageName.set("com.sample.relay")
                // Artifacts are pre-generated in this test; the default
                // primary path invokes the official relay-compiler.
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )

        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserRow_user.graphql.js").writeText(
            """
            "use strict";
            var node = {
              "kind": "Fragment",
              "name": "UserRow_user",
              "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null }
              ]
            };
            module.exports = node;
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)

        val outFile = File(projectDir, "build/generated/source/relay/kotlin/com/sample/relay/UserRow_user.kt")
        assertTrue(outFile.exists(), "Expected generated Kotlin file at ${outFile.path}")
        val content = outFile.readText()
        assertTrue(content.contains("package com.sample.relay"))
        assertTrue(content.contains("interface UserRow_user_Key : FragmentRef<UserRow_user_Data>"))
        assertTrue(content.contains("object UserRow_user : RelayFragment<UserRow_user_Key, UserRow_user_Data>"))
    }

    @Test
    fun generatesSchemaAwareTypedKotlinWhenSchemaFileConfigured(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "typed-app"""")
        File(projectDir, "schema.graphql").writeText(
            """
            enum Status { ACTIVE INACTIVE }
            type User { id: ID! name: String! status: Status! }
            """.trimIndent(),
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }
            relay {
                packageName.set("com.typed.relay")
                schemaFile.set(layout.projectDirectory.file("schema.graphql"))
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.js").writeText(
            """
            "use strict";
            var node = {
              "kind": "Fragment",
              "name": "UserBadge_user",
              "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "status", "alias": null, "args": null, "storageKey": null }
              ]
            };
            module.exports = node;
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
        val schemaFileOut = File(projectDir, "build/generated/source/relay/kotlin/com/typed/relay/RelaySchemaTypes.kt")
        val fragFileOut = File(projectDir, "build/generated/source/relay/kotlin/com/typed/relay/UserBadge_user.kt")
        assertTrue(schemaFileOut.exists())
        assertTrue(schemaFileOut.readText().contains("enum class Status"))
        assertTrue(fragFileOut.readText().contains("val status: Status"))
    }

    @Test
    fun primaryPathInvokesConfiguredCompilerCommand(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "compiler-app"""")
        // Fake relay-compiler: proves the task invokes the configured command
        // (default is the pinned `npx --yes relay-compiler@21.0.1`) and then
        // generates Kotlin from the artifacts it emitted.
        val fakeCompiler = File(projectDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText(
            "#!/bin/sh\n" +
                "mkdir -p __generated__\n" +
                "cat > __generated__/UserRow_user.graphql.js <<'ARTIFACT'\n" +
                "\"use strict\";\n" +
                "var node = {\"kind\": \"Fragment\", \"name\": \"UserRow_user\", \"type\": \"User\"," +
                " \"argumentDefinitions\": [], \"metadata\": null, \"selections\": [" +
                "{\"kind\": \"ScalarField\", \"name\": \"id\", \"alias\": null, \"args\": null, \"storageKey\": null}]};\n" +
                "module.exports = node;\n" +
                "ARTIFACT\n",
        )
        fakeCompiler.setExecutable(true)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }
            relay {
                packageName.set("com.compiler.relay")
                // runRelayCompiler defaults to true (official compiler primary path)
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
        val outFile = File(projectDir, "build/generated/source/relay/kotlin/com/compiler/relay/UserRow_user.kt")
        assertTrue(outFile.exists(), "Expected generated Kotlin file at ${outFile.path}")
    }

    /**
     * Parity item 13 cache correctness: the compiler task's inputs are the
     * documents/config (not its own artifact output), so a second build is
     * UP-TO-DATE and a document change re-runs the compiler.
     */
    @Test
    fun compilerTaskIsUpToDateUntilDocumentChanges(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"cache-app\"")
        val fakeCompiler = File(projectDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText(
            "#!/bin/sh\n" +
                "mkdir -p __generated__ build\n" +
                "echo run >> build/compiler-runs.txt\n" +
                "cat > __generated__/UserRow_user.graphql.js <<'ARTIFACT'\n" +
                "\"use strict\";\n" +
                "var node = {\"kind\": \"Fragment\", \"name\": \"UserRow_user\", \"type\": \"User\"," +
                " \"argumentDefinitions\": [], \"metadata\": null, \"selections\": [" +
                "{\"kind\": \"ScalarField\", \"name\": \"id\", \"alias\": null, \"args\": null, \"storageKey\": null}]};\n" +
                "module.exports = node;\n" +
                "ARTIFACT\n",
        )
        fakeCompiler.setExecutable(true)
        File(projectDir, "relay.config.json").writeText(
            "{\"src\": \"./src\", \"schema\": \"./schema.graphql\", " +
                "\"artifactDirectory\": \"./__generated__\"}",
        )
        val document = File(projectDir, "src/App.js").apply { parentFile.mkdirs() }
        document.writeText("const q = graphql`fragment UserRow_user on User { id }`;\n")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }
            relay {
                packageName.set("com.cache.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )

        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()

        val first = build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":runRelayCompiler")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, first.task(":generateRelayKotlin")?.outcome)

        val second = build()
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":runRelayCompiler")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":generateRelayKotlin")?.outcome)
        assertEquals(
            1,
            File(projectDir, "build/compiler-runs.txt").readLines().size,
            "compiler must not re-run when inputs are unchanged",
        )

        document.appendText("// changed document\n")
        val third = build()
        assertEquals(
            TaskOutcome.SUCCESS,
            third.task(":runRelayCompiler")?.outcome,
            "document change must re-run the compiler (previously the task " +
                "input was the artifact output, so this stayed UP-TO-DATE)",
        )
        assertEquals(2, File(projectDir, "build/compiler-runs.txt").readLines().size)
    }

    @Test
    fun missingArtifactsWithCompilerDisabledFailsClearly(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"missing-app\"")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }
            relay {
                packageName.set("com.missing.relay")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .buildAndFail()
        assertTrue(
            result.output.contains("artifact directory not found") ||
                (result.output.contains("artifactDirectory") && result.output.contains("doesn't exist")),
            result.output,
        )
        assertFalse(File(projectDir, "build/generated").exists())
    }

    @Test
    fun compilerProducingNoArtifactsFailsClearly(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"empty-app\"")
        val fakeCompiler = File(projectDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText("#!/bin/sh\nexit 0\n")
        fakeCompiler.setExecutable(true)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }
            relay {
                packageName.set("com.empty.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .buildAndFail()
        assertTrue(
            result.output.contains("produced no .graphql.js"),
            result.output,
        )
    }
}
