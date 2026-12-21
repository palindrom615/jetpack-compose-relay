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
        File(projectDir, "schema.graphql").writeText("type Query { node: User }\ntype User { id: ID! }\n")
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

    /**
     * Loop5 L5-2: a deleted/renamed operation and a packageName change
     * must not leave stale generated Kotlin behind (previously only the
     * current package directory was cleaned, so old-package files kept
     * compiling), while hand-written files in the output directory stay.
     */
    @Test
    fun staleGeneratedFilesRemovedOnRenameAndPackageChange(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"stale-app\"")
        fun buildFile(pkg: String) = File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("$pkg")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        fun artifact(name: String) {
            val dir = File(projectDir, "__generated__").apply { mkdirs() }
            File(dir, "$name.graphql.js").writeText(
                """
                "use strict";
                var node = {"kind": "Fragment", "name": "$name", "type": "User",
                  "argumentDefinitions": [], "selections": [
                  {"kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null}]};
                module.exports = node;
                """.trimIndent(),
            )
        }
        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()

        buildFile("com.old.relay")
        artifact("OldRow_user")
        build()
        val outRoot = File(projectDir, "build/generated/source/relay/kotlin")
        val oldFile = File(outRoot, "com/old/relay/OldRow_user.kt")
        assertTrue(oldFile.exists())
        assertTrue(
            oldFile.readText().startsWith("// Generated by Relay-Kotlin"),
            "generated files carry the header used for stale detection",
        )
        val handWritten = File(outRoot, "com/old/relay/HandWritten.kt")
        handWritten.writeText("package com.old.relay\n\nobject HandWritten\n")

        // Rename the operation and change the package.
        File(projectDir, "__generated__/OldRow_user.graphql.js").delete()
        artifact("NewRow_user")
        buildFile("com.new.relay")
        build()

        assertFalse(oldFile.exists(), "stale old-package generated file must be removed")
        assertTrue(File(outRoot, "com/new/relay/NewRow_user.kt").exists())
        assertTrue(handWritten.exists(), "hand-written files must never be cleaned")
    }

    /**
     * Loop5 L5-2: compilerInputs convention covers relay.config.js,
     * yarn.lock, and documents outside src/; clientSchemaFiles (outside
     * the compiler working directory, so only the explicit task input
     * can catch it) re-runs the compiler; stale artifacts from deleted
     * operations are cleaned before the compiler runs.
     */
    @Test
    fun compilerInputsCoverageClientSchemaAndStaleArtifacts(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"inputs-app\"")
        val jsDir = File(projectDir, "js").apply { mkdirs() }
        val fakeCompiler = File(jsDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText(
            "#!/bin/sh\n" +
                "mkdir -p __generated__ ../build\n" +
                "echo run >> ../build/compiler-runs.txt\n" +
                "cat > __generated__/UserRow_user.graphql.js <<'ARTIFACT'\n" +
                "\"use strict\";\n" +
                "var node = {\"kind\": \"Fragment\", \"name\": \"UserRow_user\", \"type\": \"User\"," +
                " \"argumentDefinitions\": [], \"metadata\": null, \"selections\": [" +
                "{\"kind\": \"ScalarField\", \"name\": \"id\", \"alias\": null, \"args\": null, \"storageKey\": null}]};\n" +
                "module.exports = node;\n" +
                "ARTIFACT\n",
        )
        fakeCompiler.setExecutable(true)
        File(jsDir, "schema.graphql").writeText("type Query { node: User }\ntype User { id: ID! }\n")
        File(jsDir, "relay.config.js").writeText(
            "module.exports = {src: './app', schema: './schema.graphql', " +
                "artifactDirectory: './__generated__'};\n",
        )
        File(jsDir, "yarn.lock").writeText("# yarn lockfile v1\n")
        val document = File(jsDir, "app/App.js").apply { parentFile.mkdirs() }
        document.writeText("const q = graphql`fragment UserRow_user on User { id }`;\n")
        val clientSchema = File(projectDir, "clientSchema.graphql")
        clientSchema.writeText("extend type User { nickname: String }\n")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.inputs.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
                compilerWorkingDirectory.set(layout.projectDirectory.dir("js"))
                artifactDirectory.set(layout.projectDirectory.dir("js/__generated__"))
                clientSchemaFiles.from("clientSchema.graphql")
            }
            """.trimIndent(),
        )
        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()
        fun runs() = File(projectDir, "build/compiler-runs.txt").readLines().size

        assertEquals(TaskOutcome.SUCCESS, build().task(":runRelayCompiler")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, build().task(":runRelayCompiler")?.outcome)
        assertEquals(1, runs())

        // Each of these was previously untracked and left the compiler
        // UP-TO-DATE over stale artifacts.
        File(jsDir, "relay.config.js").appendText("// changed\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":runRelayCompiler")?.outcome, "relay.config.js")
        File(jsDir, "yarn.lock").appendText("# changed\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":runRelayCompiler")?.outcome, "yarn.lock")
        document.appendText("// changed document outside src/\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":runRelayCompiler")?.outcome, "non-src document")
        clientSchema.appendText("extend type User { motto: String }\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":runRelayCompiler")?.outcome, "clientSchema")

        // A stale artifact from a deleted operation is removed by the
        // next compiler run instead of regenerating Kotlin for it.
        val stale = File(jsDir, "__generated__/DeletedRow_user.graphql.js")
        stale.writeText(File(jsDir, "__generated__/UserRow_user.graphql.js").readText()
            .replace("UserRow_user", "DeletedRow_user"))
        document.appendText("// trigger rerun\n")
        build()
        assertFalse(stale.exists(), "stale artifact must be cleaned before compiling")
        assertFalse(
            File(projectDir, "build/generated/source/relay/kotlin/com/inputs/relay/DeletedRow_user.kt").exists(),
        )
    }

    /**
     * Loop5 L5-7: `relay.scalarTypes` threads through the generate task
     * (as a declared @Input, so changing the mapping re-runs codegen)
     * into KotlinCodeGenerator.
     */
    @Test
    fun scalarTypesExtensionMapsCustomScalars(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"scalar-app\"")
        File(projectDir, "schema.graphql").writeText(
            """
            scalar DateTime
            type Event { id: ID! startsAt: DateTime! }
            """.trimIndent(),
        )
        fun buildFile(mapping: String) = File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.scalar.relay")
                schemaFile.set(layout.projectDirectory.file("schema.graphql"))
                runRelayCompiler.set(false)
                scalarTypes.put("DateTime", "$mapping")
            }
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "EventRow_event.graphql.js").writeText(
            """
            "use strict";
            var node = {"kind": "Fragment", "name": "EventRow_event", "type": "Event",
              "argumentDefinitions": [], "selections": [
              {"kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null},
              {"kind": "ScalarField", "name": "startsAt", "alias": null, "args": null, "storageKey": null}]};
            module.exports = node;
            """.trimIndent(),
        )
        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()
        val outFile = File(
            projectDir,
            "build/generated/source/relay/kotlin/com/scalar/relay/EventRow_event.kt",
        )

        buildFile("java.time.Instant")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome)
        assertTrue(outFile.readText().contains("val startsAt: java.time.Instant"), outFile.readText())
        assertEquals(TaskOutcome.UP_TO_DATE, build().task(":generateRelayKotlin")?.outcome)

        buildFile("kotlinx.datetime.Instant")
        assertEquals(
            TaskOutcome.SUCCESS,
            build().task(":generateRelayKotlin")?.outcome,
            "changing scalarTypes must re-run codegen (declared @Input)",
        )
        assertTrue(outFile.readText().contains("val startsAt: kotlinx.datetime.Instant"))
    }

    /**
     * Loop8 integration: `relay.composeImmutable` (default false) threads
     * through the generate task (as a declared @Input, so toggling it
     * re-runs codegen) into `RelayCompilerRunner`'s `composeImmutable`
     * parameter. Opt-in only: the annotation would otherwise force an
     * `androidx.compose.runtime` dependency on every consumer of the
     * generated sources.
     */
    @Test
    fun composeImmutableExtensionAnnotatesGeneratedDataClasses(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"immutable-app\"")
        fun buildFile(extraRelayDsl: String) = File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.immutable.relay")
                runRelayCompiler.set(false)
                $extraRelayDsl
            }
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserRow_user.graphql.js").writeText(
            """
            "use strict";
            var node = {"kind": "Fragment", "name": "UserRow_user", "type": "User",
              "argumentDefinitions": [], "selections": [
              {"kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null},
              {"kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null}]};
            module.exports = node;
            """.trimIndent(),
        )
        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()
        val outFile = File(
            projectDir,
            "build/generated/source/relay/kotlin/com/immutable/relay/UserRow_user.kt",
        )

        // Default (unset): no Compose annotation on generated data.
        buildFile("")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome)
        assertFalse(outFile.readText().contains("Immutable"), outFile.readText())
        assertEquals(TaskOutcome.UP_TO_DATE, build().task(":generateRelayKotlin")?.outcome)

        // Opt-in: generated data classes carry @Immutable, and toggling
        // the property re-runs codegen (declared @Input).
        buildFile("composeImmutable.set(true)")
        assertEquals(
            TaskOutcome.SUCCESS,
            build().task(":generateRelayKotlin")?.outcome,
            "enabling composeImmutable must re-run codegen (declared @Input)",
        )
        assertTrue(
            outFile.readText().contains(
                "@androidx.compose.runtime.Immutable data class UserRow_user_Data",
            ),
            outFile.readText(),
        )

        // Explicitly disabling removes the annotation again.
        buildFile("composeImmutable.set(false)")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome)
        assertFalse(outFile.readText().contains("Immutable"), outFile.readText())
    }

    /**
     * Loop5 L5-9: both plugin tasks are configuration-cache compatible —
     * no Project access at execution time (compiler working directory is
     * a convention, not a `project.projectDir` fallback), the onlyIf
     * condition is a serializable Spec, and the compilerInputs
     * convention is built from lazy file trees/providers instead of a
     * `project.provider {}` lambda capturing Project/extension. The
     * second build must reuse the configuration cache.
     */
    @Test
    fun configurationCacheStoreAndReuse(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"config-cache-app\"")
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
        File(projectDir, "schema.graphql").writeText("type Query { node: User }\ntype User { id: ID! }\n")
        File(projectDir, "relay.config.json").writeText(
            "{\"src\": \"./src\", \"schema\": \"./schema.graphql\", " +
                "\"artifactDirectory\": \"./__generated__\"}",
        )
        val document = File(projectDir, "src/App.js").apply { parentFile.mkdirs() }
        document.writeText("const q = graphql`fragment UserRow_user on User { id }`;\n")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.configcache.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
                scalarTypes.put("DateTime", "java.time.Instant")
            }
            """.trimIndent(),
        )
        fun build() = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments(
                "generateRelayKotlin", "--configuration-cache", "--stacktrace",
            )
            .build()

        val first = build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":runRelayCompiler")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, first.task(":generateRelayKotlin")?.outcome)
        assertTrue(
            first.output.contains("Configuration cache entry stored"),
            first.output,
        )

        val second = build()
        assertTrue(
            second.output.contains("Reusing configuration cache"),
            second.output,
        )
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":runRelayCompiler")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":generateRelayKotlin")?.outcome)
        assertTrue(
            File(
                projectDir,
                "build/generated/source/relay/kotlin/com/configcache/relay/UserRow_user.kt",
            ).exists(),
        )
    }

    /**
     * Loop5 L5-9: regenerate the real sample-app artifacts through the
     * plugin (same package + scalarTypes configuration as the committed
     * sources) and assert the output matches the committed generated
     * Kotlin under `sample-app/src/commonMain/kotlin/.../generated`
     * byte-for-byte. This keeps the sample-app plugin end-to-end proof in
     * TestKit (Gradle 9 forbids a sibling subproject on the buildscript
     * classpath) while `SampleGeneratedDemo.kt` compiles/tests the result.
     */
    @Test
    fun pluginOutputMatchesCommittedSampleGeneratedSources(@TempDir projectDir: File) {
        val repoRoot = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "sample-app/relay/__generated__").isDirectory }
            ?: error("Could not locate sample-app/relay/__generated__ from ${System.getProperty("user.dir")}")
        val sampleArtifacts = File(repoRoot, "sample-app/relay/__generated__")
        val committedGenerated = File(
            repoRoot,
            "sample-app/src/commonMain/kotlin/io/relaykotlin/sample/generated",
        )
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "sample-relay-e2e"""")
        val artifactDir = File(projectDir, "__generated__").apply { mkdirs() }
        sampleArtifacts.listFiles { file -> file.isFile && file.name.endsWith(".graphql.js") }!!
            .forEach { it.copyTo(File(artifactDir, it.name)) }
        File(projectDir, "schema.graphql").writeText(File(repoRoot, "sample-app/relay/schema.graphql").readText())
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("io.relaykotlin.sample.generated")
                schemaFile.set(layout.projectDirectory.file("schema.graphql"))
                runRelayCompiler.set(false)
                scalarTypes.put("DateTime", "kotlin.String")
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin", "--stacktrace")
            .build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)

        val actualGenerated = File(
            projectDir,
            "build/generated/source/relay/kotlin/io/relaykotlin/sample/generated",
        )
        val expected = committedGenerated.listFiles { file -> file.isFile && file.name.endsWith(".kt") }!!
            .sortedBy { it.name }
        val actual = actualGenerated.listFiles { file -> file.isFile && file.name.endsWith(".kt") }!!
            .sortedBy { it.name }
        assertTrue(expected.isNotEmpty(), "Expected committed generated Kotlin sources")
        assertEquals(expected.map { it.name }, actual.map { it.name })
        expected.zip(actual).forEach { (expectedFile, actualFile) ->
            assertEquals(expectedFile.readText(), actualFile.readText(), expectedFile.name)
        }
    }

    /**
     * Loop6 L6-6: schema/artifactDirectory/schemaExtensions are auto-read
     * from relay.config.json; the Gradle DSL declares none of them.
     */
    @Test
    fun autoReadsRelayConfigJson(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"config-app\"")
        File(projectDir, "graphql").mkdirs()
        File(projectDir, "graphql/schema.graphql").writeText(
            "enum Status { ACTIVE INACTIVE }\n" +
                "type User { id: ID! status: Status! }\n",
        )
        File(projectDir, "graphql/client.graphql").writeText(
            "extend type User { nickname: String }\n",
        )
        File(projectDir, "relay.config.json").writeText(
            """
            {
              "src": "./src",
              "schema": "./graphql/schema.graphql",
              "artifactDirectory": "./graphql/__generated__",
              "schemaExtensions": ["./graphql/client.graphql"],
              "language": "javascript"
            }
            """.trimIndent(),
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("io.relaykotlin")
            }
            relay {
                packageName.set("com.config.relay")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "graphql/__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.js").writeText(
            """
            "use strict";
            var node = {
              "kind": "Fragment",
              "name": "UserBadge_user",
              "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "status", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "nickname", "alias": null, "args": null, "storageKey": null }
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
        val outDir = File(projectDir, "build/generated/source/relay/kotlin/com/config/relay")
        // Schema came from the config: Status is typed, not Any.
        assertTrue(File(outDir, "UserBadge_user.kt").readText().contains("val status: Status"))
        // Client schema came from schemaExtensions: nickname is typed.
        assertTrue(File(outDir, "UserBadge_user.kt").readText().contains("val nickname: String?"))
    }

    /**
     * Loop6 L6-6: explicit Gradle DSL overrides the auto-read config,
     * and readRelayConfig=false disables auto-read entirely.
     */
    @Test
    fun explicitDslOverridesRelayConfigAndOptOutDisablesIt(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"override-app\"")
        // Config points at a schema that does not exist; if auto-read won
        // over the explicit DSL (or ran despite the opt-out), codegen
        // would fail or lose the Status typing.
        File(projectDir, "relay.config.json").writeText(
            """{ "schema": "./missing/schema.graphql",
                 "artifactDirectory": "./missing/__generated__" }""",
        )
        File(projectDir, "schema.graphql").writeText(
            "enum Status { ACTIVE INACTIVE }\ntype User { id: ID! status: Status! }\n",
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.js").writeText(
            """
            "use strict";
            var node = {
              "kind": "Fragment", "name": "UserBadge_user", "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "status", "alias": null, "args": null, "storageKey": null }
              ]
            };
            module.exports = node;
            """.trimIndent(),
        )
        fun writeBuild(extraRelayDsl: String) {
            File(projectDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("io.relaykotlin")
                }
                relay {
                    packageName.set("com.override.relay")
                    runRelayCompiler.set(false)
                    $extraRelayDsl
                }
                """.trimIndent(),
            )
        }
        fun build(): String {
            val result = GradleRunner.create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .withArguments("generateRelayKotlin", "--stacktrace")
                .build()
            assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
            return File(
                projectDir,
                "build/generated/source/relay/kotlin/com/override/relay/UserBadge_user.kt",
            ).readText()
        }

        writeBuild(
            """
            schemaFile.set(layout.projectDirectory.file("schema.graphql"))
            artifactDirectory.set(layout.projectDirectory.dir("__generated__"))
            """.trimIndent(),
        )
        assertTrue(build().contains("val status: Status"))

        // Opt-out: no explicit paths; defaults (__generated__, no schema)
        // apply and the bogus config is ignored, so status falls back to
        // untyped instead of failing on the missing config schema.
        writeBuild("readRelayConfig.set(false)")
        assertFalse(build().contains("val status: Status"))
    }

    /**
     * Loop7 review: a JS relay config must not be executed during
     * configuration (`help`/`clean`/IDE sync) or by default at all —
     * node evaluation is explicit opt-in via
     * `relay.evaluateJsRelayConfig.set(true)`, and even then only when
     * the auto-read conventions resolve for a relay task. The config
     * below leaves a marker file as a side effect of being executed
     * and computes `schema` dynamically, so execution is observable
     * and literal extraction cannot resolve the schema path.
     */
    @Test
    fun jsRelayConfigEvaluatedOnlyOnExplicitOptIn(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"js-config-app\"")
        File(projectDir, "schema.graphql").writeText(
            "enum Status { ACTIVE INACTIVE }\ntype User { id: ID! status: Status! }\n",
        )
        File(projectDir, "relay.config.js").writeText(
            """
            require("fs").writeFileSync(
              require("path").join(__dirname, "evaluated.txt"), "evaluated");
            module.exports = {
              schema: require("path").join(__dirname, "schema.graphql"),
              artifactDirectory: "./__generated__",
            };
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.js").writeText(
            """
            "use strict";
            var node = {
              "kind": "Fragment", "name": "UserBadge_user", "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "status", "alias": null, "args": null, "storageKey": null }
              ]
            };
            module.exports = node;
            """.trimIndent(),
        )
        fun writeBuild(extraRelayDsl: String) {
            File(projectDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("io.relaykotlin")
                }
                relay {
                    packageName.set("com.jsconfig.relay")
                    $extraRelayDsl
                }
                """.trimIndent(),
            )
        }
        fun run(vararg args: String) = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments(*args, "--stacktrace")
            .build()
        val marker = File(projectDir, "evaluated.txt")
        val generated = File(
            projectDir,
            "build/generated/source/relay/kotlin/com/jsconfig/relay/UserBadge_user.kt",
        )

        // Configuration only, all defaults (runRelayCompiler=true):
        // the config must not execute.
        writeBuild("")
        run("help")
        assertFalse(marker.exists(), "relay.config.js executed during `help`")

        // Relay task without opt-in: literal extraction only, dynamic
        // schema skipped with a warning, config still not executed.
        writeBuild("runRelayCompiler.set(false)")
        val literalResult = run("generateRelayKotlin")
        assertEquals(TaskOutcome.SUCCESS, literalResult.task(":generateRelayKotlin")?.outcome)
        assertFalse(marker.exists(), "relay.config.js executed without opt-in")
        assertFalse(generated.readText().contains("val status: Status"))
        assertTrue(literalResult.output.contains("evaluateJsRelayConfig"))

        // Explicit opt-in: evaluated when the relay task resolves the
        // conventions, dynamic schema resolves. Skips where node is
        // absent (evaluation would fall back to literal extraction).
        val nodeAvailable = try {
            ProcessBuilder("node", "--version").redirectErrorStream(true).start()
                .waitFor() == 0
        } catch (e: Exception) {
            false
        }
        if (!nodeAvailable) return
        writeBuild(
            """
            runRelayCompiler.set(false)
            evaluateJsRelayConfig.set(true)
            """.trimIndent(),
        )
        val evaluatedResult = run("generateRelayKotlin")
        assertEquals(TaskOutcome.SUCCESS, evaluatedResult.task(":generateRelayKotlin")?.outcome)
        assertTrue(marker.exists(), "relay.config.js not executed after opt-in")
        assertTrue(generated.readText().contains("val status: Status"))
    }

    // ---- loop8 regressions ---------------------------------------------

    private fun writeMinimalArtifact(projectDir: File) {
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
                { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null }
              ]
            };
            module.exports = node;
            """.trimIndent(),
        )
    }

    @Test
    fun missingConfiguredSchemaFailsFast(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "schema-app"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.schema.relay")
                schemaFile.set(layout.projectDirectory.file("typo-schema.graphql"))
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        writeMinimalArtifact(projectDir)
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin")
            .buildAndFail()
        assertTrue(
            result.output.contains("relay.schemaFile does not exist") ||
                (result.output.contains("Input file does not exist") &&
                    result.output.contains("schemaFile")),
            result.output,
        )
        assertTrue(result.output.contains("typo-schema.graphql"), result.output)
    }

    @Test
    fun invalidPackageNameFailsFast(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "pkg-app"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("../outside")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        writeMinimalArtifact(projectDir)
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin")
            .buildAndFail()
        assertTrue(
            result.output.contains("not a valid Kotlin package name"),
            result.output,
        )
        assertFalse(File(projectDir, "outside").exists())
    }

    @Test
    fun compilerFailurePreservesCommittedArtifacts(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "preserve-app"""")
        writeMinimalArtifact(projectDir)
        val committed = File(projectDir, "__generated__/UserRow_user.graphql.js")
        val committedText = committed.readText()
        // Fake compiler that writes a partial artifact and then fails.
        val fakeCompiler = File(projectDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText(
            "#!/bin/sh\n" +
                "mkdir -p __generated__\n" +
                "echo partial > __generated__/Partial_query.graphql.js\n" +
                "echo 'relay-compiler exploded' >&2\n" +
                "exit 1\n",
        )
        fakeCompiler.setExecutable(true)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.preserve.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin")
            .buildAndFail()
        assertTrue(result.output.contains("relay-compiler exploded"), result.output)
        // Previous artifacts restored exactly; partial output removed.
        assertEquals(committedText, committed.readText())
        assertFalse(File(projectDir, "__generated__/Partial_query.graphql.js").exists())
    }

    @Test
    fun scalarTypesTypoWarns(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "scalar-app"""")
        File(projectDir, "schema.graphql").writeText(
            "scalar DateTime\ntype User { id: ID! createdAt: DateTime }\n",
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.relaykotlin") }
            relay {
                packageName.set("com.scalar.relay")
                schemaFile.set(layout.projectDirectory.file("schema.graphql"))
                scalarTypes.put("DateTiem", "java.time.Instant")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        writeMinimalArtifact(projectDir)
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("generateRelayKotlin")
            .build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
        assertTrue(result.output.contains("DateTiem"), result.output)
        assertTrue(result.output.contains("Check for a typo"), result.output)
    }

    /**
     * Source-set wiring (loop8): the plugin has no compile dependency
     * on the Kotlin Gradle plugin, so wiring is reflective. A fake
     * `org.jetbrains.kotlin.jvm` plugin (buildSrc) stands in for KGP:
     * it registers a `kotlin` extension whose `main` source set has a
     * `kotlin` SourceDirectorySet, exactly the reflective surface the
     * plugin uses. Verifies both the happy path (generated dir wired)
     * and the failure path (missing source set warns instead of being
     * silently swallowed).
     */
    @Test
    fun kotlinSourceSetWiringAndFailureWarning(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "wiring-app"""")
        val buildSrc = File(projectDir, "buildSrc").apply { mkdirs() }
        File(buildSrc, "build.gradle").writeText(
            """
            plugins { id 'groovy' }
            dependencies { implementation gradleApi() }
            """.trimIndent(),
        )
        val groovyDir = File(buildSrc, "src/main/groovy/fake").apply { mkdirs() }
        File(groovyDir, "FakeKotlinPlugin.groovy").writeText(
            """
            package fake
            import org.gradle.api.NamedDomainObjectContainer
            import org.gradle.api.Plugin
            import org.gradle.api.Project
            import org.gradle.api.file.SourceDirectorySet

            class FakeSourceSet {
                String name
                SourceDirectorySet kotlin
                FakeSourceSet(String name, SourceDirectorySet kotlin) {
                    this.name = name
                    this.kotlin = kotlin
                }
            }

            class FakeKotlinExtension {
                NamedDomainObjectContainer<FakeSourceSet> sourceSets
                FakeKotlinExtension(NamedDomainObjectContainer<FakeSourceSet> sourceSets) {
                    this.sourceSets = sourceSets
                }
            }

            class FakeKotlinPlugin implements Plugin<Project> {
                void apply(Project project) {
                    def container = project.container(FakeSourceSet) { String name ->
                        new FakeSourceSet(name, project.objects.sourceDirectorySet(name, name))
                    }
                    if (!project.hasProperty('fakeNoMain')) {
                        container.create('main')
                    }
                    project.extensions.add('kotlin', new FakeKotlinExtension(container))
                }
            }
            """.trimIndent(),
        )
        val descriptorDir = File(
            buildSrc, "src/main/resources/META-INF/gradle-plugins",
        ).apply { mkdirs() }
        File(descriptorDir, "org.jetbrains.kotlin.jvm.properties").writeText(
            "implementation-class=fake.FakeKotlinPlugin\n",
        )
        File(projectDir, "build.gradle").writeText(
            """
            plugins {
                id 'io.relaykotlin'
                id 'org.jetbrains.kotlin.jvm'
            }
            relay {
                packageName.set('com.wiring.relay')
                runRelayCompiler.set(false)
            }
            tasks.register('printSrcDirs') {
                doLast {
                    println 'SRCDIRS=' + project.extensions.getByName('kotlin')
                        .sourceSets.getByName('main').kotlin.srcDirs
                }
            }
            """.trimIndent(),
        )
        writeMinimalArtifact(projectDir)

        val wired = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("printSrcDirs")
            .build()
        assertTrue(
            wired.output.contains("generated/source/relay/kotlin"),
            wired.output,
        )
        assertFalse(
            wired.output.contains("could not add the generated sources"),
            wired.output,
        )

        val broken = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("help", "-PfakeNoMain")
            .build()
        assertTrue(
            broken.output.contains("could not add the generated sources"),
            broken.output,
        )
    }
}
