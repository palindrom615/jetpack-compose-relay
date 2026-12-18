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
}
