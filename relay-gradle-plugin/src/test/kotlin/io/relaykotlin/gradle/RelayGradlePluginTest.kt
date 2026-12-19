package io.relaykotlin.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
}
