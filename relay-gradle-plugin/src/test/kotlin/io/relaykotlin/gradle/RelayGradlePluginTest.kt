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
}
