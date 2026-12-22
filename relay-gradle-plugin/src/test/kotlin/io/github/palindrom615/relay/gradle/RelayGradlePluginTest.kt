package io.github.palindrom615.relay.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/**
 * Loop9 TestKit suite: the single `generateRelayKotlin` task runs
 * the Kotlin Relay compiler fork (fake compiler scripts stand in for
 * the fork binary / npx package) or syncs pre-generated
 * `.graphql.kt` artifacts. CI-only (Gradle cannot resolve
 * dependencies in the preflight harness); unit logic is covered by
 * [RelayTaskLogicTest] / [RelayMergedConfigTest] /
 * [RelayConfigParserTest].
 */
class RelayGradlePluginTest {

    /**
     * Fake fork compiler: reads `artifactDirectory` from the JSON
     * config path passed as $1 (the merged config), copies that
     * config to build/merged-config.json for assertions, counts
     * runs, and emits one `.graphql.kt` artifact.
     */
    private fun writeFakeCompiler(
        projectDir: File,
        name: String = "fake-relay-compiler.sh",
        artifactName: String = "UserRow_user",
    ): File {
        val fake = File(projectDir, name)
        fake.writeText(
            "#!/bin/sh\n" +
                "config=\"\$1\"\n" +
                "dir=\$(sed -n 's/.*\"artifactDirectory\": \"\\([^\"]*\\)\".*/\\1/p' \"\$config\" | head -1)\n" +
                "mkdir -p \"\$dir\" build\n" +
                "cp \"\$config\" build/merged-config.json\n" +
                "echo run >> build/compiler-runs.txt\n" +
                "cat > \"\$dir/$artifactName.graphql.kt\" <<'ARTIFACT'\n" +
                "package com.fake.generated\n" +
                "public object $artifactName\n" +
                "ARTIFACT\n",
        )
        fake.setExecutable(true)
        return fake
    }

    private fun writeJsonConfigProject(projectDir: File, pkg: String) {
        File(projectDir, "schema.graphql").writeText(
            "type Query { node: User }\ntype User { id: ID! }\n",
        )
        File(projectDir, "src/App.js").apply { parentFile.mkdirs() }
            .writeText("const q = graphql`fragment UserRow_user on User { id }`;\n")
        File(projectDir, "relay.config.json").writeText(
            """
            {
              "src": "./src",
              "schema": "./schema.graphql",
              "artifactDirectory": "./__generated__",
              "language": "javascript",
              "customScalarTypes": { "DateTime": "kotlin.String" },
              "kotlinComposeImmutable": true
            }
            """.trimIndent(),
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("$pkg")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )
    }

    private fun runner(projectDir: File, vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments(*args, "--stacktrace")

    @Test
    fun syncsPreGeneratedKotlinArtifacts(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "sample-app"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.sample.relay")
                // Artifacts are pre-generated in this test; the default
                // primary path invokes the Kotlin compiler fork.
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserRow_user.graphql.kt").writeText(
            "package com.sample.relay\n\npublic object UserRow_user\n",
        )
        File(generatedDir, "RelaySchemaTypes.kt").writeText(
            "package com.sample.relay\n\npublic object RelaySchemaTypes\n",
        )

        val result = runner(projectDir, "generateRelayKotlin").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
        val outDir = File(projectDir, "build/generated/source/relay/kotlin")
        val outFile = File(outDir, "UserRow_user.graphql.kt")
        assertTrue(outFile.exists(), "Expected synced Kotlin artifact at ${outFile.path}")
        assertTrue(outFile.readText().contains("package com.sample.relay"))
        assertTrue(File(outDir, "RelaySchemaTypes.kt").exists())
    }

    /**
     * Primary path: the configured compiler command is invoked with
     * a merged JSON config — user fields preserved
     * (customScalarTypes, kotlinComposeImmutable, src/schema rebased
     * to absolute), language/kotlinPackage/artifactDirectory
     * overridden to kotlin / relay.packageName / the task output
     * directory.
     */
    @Test
    fun primaryPathInvokesCompilerWithMergedConfig(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "compiler-app"""")
        writeFakeCompiler(projectDir)
        writeJsonConfigProject(projectDir, "com.compiler.relay")

        val result = runner(projectDir, "generateRelayKotlin").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
        val outFile = File(
            projectDir,
            "build/generated/source/relay/kotlin/UserRow_user.graphql.kt",
        )
        assertTrue(outFile.exists(), "Expected generated Kotlin artifact at ${outFile.path}")

        val merged = File(projectDir, "build/merged-config.json").readText()
        assertTrue(merged.contains("\"language\": \"kotlin\""), merged)
        assertTrue(
            merged.contains("\"kotlinPackage\": \"com.compiler.relay\""),
            merged,
        )
        assertTrue(
            merged.contains(
                "\"artifactDirectory\": \"" +
                    File(projectDir, "build/generated/source/relay/kotlin")
                        .absolutePath + "\"",
            ),
            merged,
        )
        // User config preserved; relative paths rebased to absolute.
        assertTrue(merged.contains("\"customScalarTypes\""), merged)
        assertTrue(merged.contains("\"DateTime\": \"kotlin.String\""), merged)
        assertTrue(merged.contains("\"kotlinComposeImmutable\": true"), merged)
        assertTrue(
            merged.contains(
                "\"schema\": \"" + File(projectDir, "schema.graphql")
                    .canonicalPath + "\"",
            ),
            merged,
        )
        assertTrue(
            merged.contains(
                "\"src\": \"" + File(projectDir, "src").canonicalPath + "\"",
            ),
            merged,
        )
    }

    /**
     * `relay.compilerBinary` (and the `RELAY_COMPILER_BINARY` env
     * fallback) bypass `compilerCommand` entirely — the escape hatch
     * for a locally built fork binary when the npm package is
     * unavailable.
     */
    @Test
    fun compilerBinaryAndEnvOverrideCommand(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "binary-app"""")
        writeFakeCompiler(projectDir, name = "fork-relay")
        writeJsonConfigProject(projectDir, "com.binary.relay")
        // Bogus command: only the binary override can succeed.
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.binary.relay")
                compilerCommand.set(listOf("./does-not-exist-compiler"))
                compilerBinary.set(layout.projectDirectory.file("fork-relay"))
            }
            """.trimIndent(),
        )
        val byProperty = runner(projectDir, "generateRelayKotlin").build()
        assertEquals(
            TaskOutcome.SUCCESS,
            byProperty.task(":generateRelayKotlin")?.outcome,
        )

        // Env fallback (property unset, command still bogus).
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.binary.relay")
                compilerCommand.set(listOf("./does-not-exist-compiler"))
            }
            """.trimIndent(),
        )
        File(projectDir, "src/App.js").appendText("// trigger rerun\n")
        val byEnv = runner(projectDir, "generateRelayKotlin")
            .withEnvironment(
                System.getenv() + mapOf(
                    "RELAY_COMPILER_BINARY" to
                        File(projectDir, "fork-relay").absolutePath,
                ),
            )
            .build()
        assertEquals(TaskOutcome.SUCCESS, byEnv.task(":generateRelayKotlin")?.outcome)
    }

    @Test
    fun missingCompilerBinaryFailsClearly(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "missing-binary-app"""")
        writeJsonConfigProject(projectDir, "com.missingbinary.relay")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.missingbinary.relay")
                compilerBinary.set(layout.projectDirectory.file("no-such-relay"))
            }
            """.trimIndent(),
        )
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(
            result.output.contains("compilerBinary"),
            result.output,
        )
        assertTrue(
            result.output.contains("no-such-relay"),
            result.output,
        )
    }

    /**
     * Cache correctness: the task's inputs are the documents/config
     * (not its own artifact output), so a second build is UP-TO-DATE
     * and a document change — JS or Kotlin `graphql(...)` source —
     * re-runs the compiler.
     */
    @Test
    fun compilerTaskIsUpToDateUntilDocumentChanges(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"cache-app\"")
        writeFakeCompiler(projectDir)
        writeJsonConfigProject(projectDir, "com.cache.relay")
        val kotlinDocument = File(projectDir, "src/App.kt")
        kotlinDocument.writeText(
            "val q = graphql(\"\"\"fragment UserRow_user on User { id }\"\"\")\n",
        )

        fun build() = runner(projectDir, "generateRelayKotlin").build()
        fun runs() = File(projectDir, "build/compiler-runs.txt").readLines().size

        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, build().task(":generateRelayKotlin")?.outcome)
        assertEquals(1, runs(), "compiler must not re-run when inputs are unchanged")

        File(projectDir, "src/App.js").appendText("// changed document\n")
        assertEquals(
            TaskOutcome.SUCCESS,
            build().task(":generateRelayKotlin")?.outcome,
            "JS document change must re-run the compiler",
        )
        assertEquals(2, runs())

        kotlinDocument.appendText("// changed kotlin document\n")
        assertEquals(
            TaskOutcome.SUCCESS,
            build().task(":generateRelayKotlin")?.outcome,
            "Kotlin document change must re-run the compiler " +
                "(compilerInputs includes .kt sources)",
        )
        assertEquals(3, runs())
    }

    @Test
    fun missingArtifactsWithCompilerDisabledFailsClearly(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"missing-app\"")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.missing.relay")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(
            result.output.contains("artifact directory not found") ||
                result.output.contains("no .graphql.kt artifacts"),
            result.output,
        )
        assertTrue(result.output.contains("runRelayCompiler"), result.output)
    }

    @Test
    fun compilerProducingNoArtifactsFailsClearly(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"empty-app\"")
        val fakeCompiler = File(projectDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText("#!/bin/sh\nexit 0\n")
        fakeCompiler.setExecutable(true)
        writeJsonConfigProject(projectDir, "com.empty.relay")
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(
            result.output.contains("produced no .graphql.kt"),
            result.output,
        )
    }

    @Test
    fun jsConfigWithoutKotlinOverridesFailsWithExactFix(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"js-fix-app\"")
        writeFakeCompiler(projectDir)
        File(projectDir, "schema.graphql").writeText("type Query { id: ID }\n")
        File(projectDir, "relay.config.js").writeText(
            "module.exports = {src: './src', schema: './schema.graphql', " +
                "artifactDirectory: './__generated__', language: 'javascript'};\n",
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.jsfix.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(result.output.contains("language: 'kotlin'"), result.output)
        assertTrue(
            result.output.contains("kotlinPackage: 'com.jsfix.relay'"),
            result.output,
        )
    }

    @Test
    fun noConfigAndNoSchemaFailsWithGuidance(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"noconfig-app\"")
        writeFakeCompiler(projectDir)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.noconfig.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
            }
            """.trimIndent(),
        )
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(
            result.output.contains("found no relay.config"),
            result.output,
        )
        assertTrue(
            result.output.contains("\"kotlinPackage\": \"com.noconfig.relay\""),
            result.output,
        )
    }

    /**
     * A deleted/renamed operation must not leave stale generated
     * Kotlin in the output directory, legacy adapter outputs are
     * cleaned too, and hand-written files sharing the output
     * directory stay.
     */
    @Test
    fun staleGeneratedFilesRemovedOnRename(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"stale-app\"")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.stale.relay")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        fun artifact(name: String) {
            val dir = File(projectDir, "__generated__").apply { mkdirs() }
            File(dir, "$name.graphql.kt").writeText(
                "package com.stale.relay\n\npublic object $name\n",
            )
        }
        fun build() = runner(projectDir, "generateRelayKotlin").build()

        artifact("OldRow_user")
        build()
        val outRoot = File(projectDir, "build/generated/source/relay/kotlin")
        val oldFile = File(outRoot, "OldRow_user.graphql.kt")
        assertTrue(oldFile.exists())
        val handWritten = File(outRoot, "HandWritten.kt")
        handWritten.writeText("package com.stale.relay\n\nobject HandWritten\n")
        val legacy = File(outRoot, "com/stale/relay/LegacyRow_user.kt").apply {
            parentFile.mkdirs()
            writeText(
                "// Generated by Relay-Kotlin from relay-compiler artifacts. " +
                    "Do not edit.\npackage com.stale.relay\n",
            )
        }

        // Rename the operation.
        File(projectDir, "__generated__/OldRow_user.graphql.kt").delete()
        artifact("NewRow_user")
        build()

        assertFalse(oldFile.exists(), "stale generated artifact must be removed")
        assertFalse(legacy.exists(), "legacy adapter output must be removed")
        assertTrue(File(outRoot, "NewRow_user.graphql.kt").exists())
        assertTrue(handWritten.exists(), "hand-written files must never be cleaned")
    }

    /**
     * compilerInputs convention covers relay.config.js, yarn.lock,
     * and documents outside src/; clientSchemaFiles (outside the
     * compiler working directory, so only the explicit task input
     * can catch it) re-runs the compiler; stale artifacts from
     * deleted operations are cleaned before the compiler runs. The
     * JS config declares the Kotlin overrides (validated, not
     * merged) and the compiler writes to its artifactDirectory,
     * which the task syncs into the output directory.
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
                "cat > __generated__/UserRow_user.graphql.kt <<'ARTIFACT'\n" +
                "package com.inputs.relay\n" +
                "public object UserRow_user\n" +
                "ARTIFACT\n",
        )
        fakeCompiler.setExecutable(true)
        File(jsDir, "schema.graphql").writeText("type Query { node: User }\ntype User { id: ID! }\n")
        File(jsDir, "relay.config.js").writeText(
            "module.exports = {src: './app', schema: './schema.graphql', " +
                "artifactDirectory: './__generated__', language: 'kotlin', " +
                "kotlinPackage: 'com.inputs.relay'};\n",
        )
        File(jsDir, "yarn.lock").writeText("# yarn lockfile v1\n")
        val document = File(jsDir, "app/App.js").apply { parentFile.mkdirs() }
        document.writeText("const q = graphql`fragment UserRow_user on User { id }`;\n")
        val clientSchema = File(projectDir, "clientSchema.graphql")
        clientSchema.writeText("extend type User { nickname: String }\n")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.inputs.relay")
                compilerCommand.set(listOf("./fake-relay-compiler.sh"))
                compilerWorkingDirectory.set(layout.projectDirectory.dir("js"))
                artifactDirectory.set(layout.projectDirectory.dir("js/__generated__"))
                clientSchemaFiles.from("clientSchema.graphql")
            }
            """.trimIndent(),
        )
        fun build() = runner(projectDir, "generateRelayKotlin").build()
        fun runs() = File(projectDir, "build/compiler-runs.txt").readLines().size

        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome)
        assertTrue(
            File(
                projectDir,
                "build/generated/source/relay/kotlin/UserRow_user.graphql.kt",
            ).exists(),
            "JS-config artifacts must be synced into the output directory",
        )
        assertEquals(TaskOutcome.UP_TO_DATE, build().task(":generateRelayKotlin")?.outcome)
        assertEquals(1, runs())

        // Each of these was previously untracked and left the
        // compiler UP-TO-DATE over stale artifacts.
        File(jsDir, "relay.config.js").appendText("// changed\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome, "relay.config.js")
        File(jsDir, "yarn.lock").appendText("# changed\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome, "yarn.lock")
        document.appendText("// changed document outside src/\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome, "non-src document")
        clientSchema.appendText("extend type User { motto: String }\n")
        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome, "clientSchema")

        // A stale artifact from a deleted operation is removed by
        // the next compiler run instead of being synced.
        val stale = File(jsDir, "__generated__/DeletedRow_user.graphql.kt")
        stale.writeText("package com.inputs.relay\n\npublic object DeletedRow_user\n")
        document.appendText("// trigger rerun\n")
        build()
        assertFalse(stale.exists(), "stale artifact must be cleaned before compiling")
        assertFalse(
            File(
                projectDir,
                "build/generated/source/relay/kotlin/DeletedRow_user.graphql.kt",
            ).exists(),
        )
    }

    /**
     * The task is configuration-cache compatible — no Project
     * access at execution time, conventions built from lazy file
     * trees/providers instead of lambdas capturing Project. The
     * second build must reuse the configuration cache.
     */
    @Test
    fun configurationCacheStoreAndReuse(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("rootProject.name = \"config-cache-app\"")
        writeFakeCompiler(projectDir)
        writeJsonConfigProject(projectDir, "com.configcache.relay")
        fun build() = runner(
            projectDir, "generateRelayKotlin", "--configuration-cache",
        ).build()

        val first = build()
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
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":generateRelayKotlin")?.outcome)
        assertTrue(
            File(
                projectDir,
                "build/generated/source/relay/kotlin/UserRow_user.graphql.kt",
            ).exists(),
        )
    }

    /**
     * Sync the committed fork-generated sample artifacts through
     * the plugin (runRelayCompiler=false) and assert the output
     * matches `sample-app/relay/__generated__` byte-for-byte. This
     * keeps the sample-app plugin end-to-end proof in TestKit
     * (Gradle 9 forbids a sibling subproject on the buildscript
     * classpath) while `SampleGeneratedDemo.kt` compiles/tests the
     * same artifacts wired into commonMain.
     */
    @Test
    fun pluginOutputMatchesCommittedSampleGeneratedSources(@TempDir projectDir: File) {
        val repoRoot = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "sample-app/relay/__generated__").isDirectory }
            ?: error("Could not locate sample-app/relay/__generated__ from ${System.getProperty("user.dir")}")
        val committed = File(repoRoot, "sample-app/relay/__generated__")
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "sample-relay-e2e"""")
        val artifactDir = File(projectDir, "__generated__").apply { mkdirs() }
        committed.listFiles { file -> file.isFile && file.name.endsWith(".kt") }!!
            .forEach { it.copyTo(File(artifactDir, it.name)) }
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("io.github.palindrom615.relay.sample.generated")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )

        val result = runner(projectDir, "generateRelayKotlin").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)

        val actualDir = File(projectDir, "build/generated/source/relay/kotlin")
        val expected = committed.listFiles { file -> file.isFile && file.name.endsWith(".kt") }!!
            .sortedBy { it.name }
        val actual = actualDir.listFiles { file -> file.isFile && file.name.endsWith(".kt") }!!
            .sortedBy { it.name }
        assertTrue(expected.isNotEmpty(), "Expected committed generated Kotlin artifacts")
        assertEquals(expected.map { it.name }, actual.map { it.name })
        expected.zip(actual).forEach { (expectedFile, actualFile) ->
            assertEquals(expectedFile.readText(), actualFile.readText(), expectedFile.name)
        }
    }

    /**
     * Loop6 L6-6: schema/artifactDirectory/schemaExtensions are
     * auto-read from relay.config.json; the Gradle DSL declares
     * none of them. With runRelayCompiler=false the artifacts are
     * synced from the config's artifactDirectory.
     */
    @Test
    fun autoReadsRelayConfigJson(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "config-app"""")
        File(projectDir, "graphql").mkdirs()
        File(projectDir, "graphql/schema.graphql").writeText(
            "enum Status { ACTIVE INACTIVE }\ntype User { id: ID! status: Status! }\n",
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
              "language": "kotlin",
              "kotlinPackage": "com.config.relay"
            }
            """.trimIndent(),
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.config.relay")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "graphql/__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.kt").writeText(
            "package com.config.relay\n\npublic object UserBadge_user\n",
        )

        val result = runner(projectDir, "generateRelayKotlin").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
        assertTrue(
            File(
                projectDir,
                "build/generated/source/relay/kotlin/UserBadge_user.graphql.kt",
            ).exists(),
            "artifacts must be synced from the config artifactDirectory",
        )
    }

    /**
     * Loop6 L6-6: explicit Gradle DSL overrides the auto-read
     * config, and readRelayConfig=false disables the conventions
     * (the config is still located for the compiler task, but with
     * runRelayCompiler=false its bogus paths are never used).
     */
    @Test
    fun explicitDslOverridesRelayConfigAndOptOutDisablesIt(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "override-app"""")
        // Config points at paths that do not exist; if auto-read won
        // over the explicit DSL (or ran despite the opt-out), the
        // sync would fail.
        File(projectDir, "relay.config.json").writeText(
            """{ "schema": "./missing/schema.graphql",
                 "artifactDirectory": "./missing/__generated__" }""",
        )
        File(projectDir, "schema.graphql").writeText(
            "enum Status { ACTIVE INACTIVE }\ntype User { id: ID! status: Status! }\n",
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.kt").writeText(
            "package com.override.relay\n\npublic object UserBadge_user\n",
        )
        fun writeBuild(extraRelayDsl: String) {
            File(projectDir, "build.gradle.kts").writeText(
                """
                plugins { id("io.github.palindrom615.relay") }
                relay {
                    packageName.set("com.override.relay")
                    runRelayCompiler.set(false)
                    $extraRelayDsl
                }
                """.trimIndent(),
            )
        }
        fun build() {
            val result = runner(projectDir, "generateRelayKotlin").build()
            assertEquals(TaskOutcome.SUCCESS, result.task(":generateRelayKotlin")?.outcome)
            assertTrue(
                File(
                    projectDir,
                    "build/generated/source/relay/kotlin/UserBadge_user.graphql.kt",
                ).exists(),
            )
        }

        writeBuild(
            """
            schemaFile.set(layout.projectDirectory.file("schema.graphql"))
            artifactDirectory.set(layout.projectDirectory.dir("__generated__"))
            """.trimIndent(),
        )
        build()

        // Opt-out: no explicit paths; defaults (__generated__, no
        // schema) apply and the bogus config conventions are
        // ignored. Touch the artifact so the task re-runs.
        File(generatedDir, "UserBadge_user.graphql.kt")
            .appendText("// changed\n")
        writeBuild("readRelayConfig.set(false)")
        build()
    }

    /**
     * Loop7 review: a JS relay config must not be executed during
     * configuration (`help`/`clean`/IDE sync) or by default at all —
     * node evaluation is explicit opt-in via
     * `relay.evaluateJsRelayConfig.set(true)`, and even then only
     * when the auto-read conventions resolve for a relay task. The
     * config below leaves a marker file as a side effect of being
     * executed and computes `schema` dynamically.
     */
    @Test
    fun jsRelayConfigEvaluatedOnlyOnExplicitOptIn(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "js-config-app"""")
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
              language: "kotlin",
              kotlinPackage: "com.jsconfig.relay",
            };
            """.trimIndent(),
        )
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserBadge_user.graphql.kt").writeText(
            "package com.jsconfig.relay\n\npublic object UserBadge_user\n",
        )
        fun writeBuild(extraRelayDsl: String) {
            File(projectDir, "build.gradle.kts").writeText(
                """
                plugins { id("io.github.palindrom615.relay") }
                relay {
                    packageName.set("com.jsconfig.relay")
                    $extraRelayDsl
                }
                """.trimIndent(),
            )
        }
        fun run(vararg args: String) = runner(projectDir, *args).build()
        val marker = File(projectDir, "evaluated.txt")

        // Configuration only, all defaults (runRelayCompiler=true):
        // the config must not execute.
        writeBuild("")
        run("help")
        assertFalse(marker.exists(), "relay.config.js executed during `help`")

        // Relay task without opt-in: literal extraction only,
        // dynamic schema skipped with a warning, config still not
        // executed, artifacts synced from the literal
        // artifactDirectory.
        writeBuild("runRelayCompiler.set(false)")
        val literalResult = run("generateRelayKotlin")
        assertEquals(
            TaskOutcome.SUCCESS,
            literalResult.task(":generateRelayKotlin")?.outcome,
        )
        assertFalse(marker.exists(), "relay.config.js executed without opt-in")
        assertTrue(literalResult.output.contains("evaluateJsRelayConfig"))

        // Explicit opt-in: evaluated when the relay task resolves
        // the conventions, dynamic schema resolves. Skips where
        // node is absent (evaluation would fall back to literals).
        val nodeAvailable = try {
            ProcessBuilder("node", "--version").redirectErrorStream(true).start()
                .waitFor() == 0
        } catch (e: Exception) {
            false
        }
        if (!nodeAvailable) return
        File(generatedDir, "UserBadge_user.graphql.kt").appendText("// changed\n")
        writeBuild(
            """
            runRelayCompiler.set(false)
            evaluateJsRelayConfig.set(true)
            """.trimIndent(),
        )
        val evaluatedResult = run("generateRelayKotlin")
        assertEquals(
            TaskOutcome.SUCCESS,
            evaluatedResult.task(":generateRelayKotlin")?.outcome,
        )
        assertTrue(marker.exists(), "relay.config.js not executed after opt-in")
    }

    // ---- loop8 regressions ---------------------------------------------

    private fun writeMinimalArtifact(projectDir: File) {
        val generatedDir = File(projectDir, "__generated__").apply { mkdirs() }
        File(generatedDir, "UserRow_user.graphql.kt").writeText(
            "package com.fake.generated\n\npublic object UserRow_user\n",
        )
    }

    @Test
    fun missingConfiguredSchemaFailsFast(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "schema-app"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("com.schema.relay")
                schemaFile.set(layout.projectDirectory.file("typo-schema.graphql"))
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        writeMinimalArtifact(projectDir)
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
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
            plugins { id("io.github.palindrom615.relay") }
            relay {
                packageName.set("../outside")
                runRelayCompiler.set(false)
            }
            """.trimIndent(),
        )
        writeMinimalArtifact(projectDir)
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(
            result.output.contains("not a valid Kotlin package name"),
            result.output,
        )
        assertFalse(File(projectDir, "outside").exists())
    }

    @Test
    fun compilerFailurePreservesPreviousArtifacts(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "preserve-app"""")
        // Previous artifacts in the task output directory.
        val outDir = File(projectDir, "build/generated/source/relay/kotlin")
            .apply { mkdirs() }
        val committed = File(outDir, "UserRow_user.graphql.kt")
        committed.writeText("package com.preserve.relay\n\npublic object UserRow_user\n")
        val committedText = committed.readText()
        // Fake compiler that writes a partial artifact into the
        // merged artifactDirectory and then fails.
        val fakeCompiler = File(projectDir, "fake-relay-compiler.sh")
        fakeCompiler.writeText(
            "#!/bin/sh\n" +
                "dir=\$(sed -n 's/.*\"artifactDirectory\": \"\\([^\"]*\\)\".*/\\1/p' \"\$1\" | head -1)\n" +
                "mkdir -p \"\$dir\"\n" +
                "echo partial > \"\$dir/Partial_query.graphql.kt\"\n" +
                "echo 'relay-compiler exploded' >&2\n" +
                "exit 1\n",
        )
        fakeCompiler.setExecutable(true)
        writeJsonConfigProject(projectDir, "com.preserve.relay")
        val result = runner(projectDir, "generateRelayKotlin").buildAndFail()
        assertTrue(result.output.contains("relay-compiler exploded"), result.output)
        assertTrue(
            result.output.contains("RELAY_COMPILER_BINARY"),
            result.output,
        )
        // Previous artifacts restored exactly; partial output removed.
        assertEquals(committedText, committed.readText())
        assertFalse(File(outDir, "Partial_query.graphql.kt").exists())
    }

    /**
     * Persisted-query manifest input tracking: with a local
     * persistConfig the manifest is created as `{}` before the
     * compiler runs, and editing it re-runs the compiler; without
     * one the task must not fail input fingerprinting (the manifest
     * property has no value — every other test in this class covers
     * that). Regression: the manifest was added to the
     * compilerInputs file collection as a RegularFileProperty,
     * which made Gradle throw MissingValueException whenever no
     * manifest was configured.
     */
    @Test
    fun persistedManifestIsCreatedAndTrackedAsInput(@TempDir projectDir: File) {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "persist-app"""")
        writeFakeCompiler(projectDir)
        writeJsonConfigProject(projectDir, "com.persist.relay")
        File(projectDir, "relay.config.json").writeText(
            """
            {
              "src": "./src",
              "schema": "./schema.graphql",
              "artifactDirectory": "./__generated__",
              "language": "javascript",
              "persistConfig": { "file": "./persisted-queries.json" }
            }
            """.trimIndent(),
        )
        val manifest = File(projectDir, "persisted-queries.json")
        fun build() = runner(projectDir, "generateRelayKotlin").build()

        assertEquals(TaskOutcome.SUCCESS, build().task(":generateRelayKotlin")?.outcome)
        assertTrue(manifest.isFile, "manifest must be created before the compiler runs")
        assertEquals("{}", manifest.readText().trim())
        // The manifest appeared during the first run, so one more
        // run re-fingerprints it; after that the task is UP-TO-DATE
        // while the manifest is unchanged.
        build()
        assertEquals(TaskOutcome.UP_TO_DATE, build().task(":generateRelayKotlin")?.outcome)

        manifest.writeText("""{"abc123": "query Foo { id }"}""")
        assertEquals(
            TaskOutcome.SUCCESS,
            build().task(":generateRelayKotlin")?.outcome,
            "editing the manifest must re-run the compiler",
        )
    }

    /**
     * Source-set wiring (loop8): the plugin has no compile
     * dependency on the Kotlin Gradle plugin, so wiring is
     * reflective. A fake `org.jetbrains.kotlin.jvm` plugin
     * (buildSrc) stands in for KGP: it registers a `kotlin`
     * extension whose `main` source set has a `kotlin`
     * SourceDirectorySet, exactly the reflective surface the
     * plugin uses. Verifies both the happy path (output directory
     * wired) and the failure path (missing source set warns
     * instead of being silently swallowed).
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
                id 'io.github.palindrom615.relay'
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

        val wired = runner(projectDir, "printSrcDirs").build()
        assertTrue(
            wired.output.contains("generated/source/relay/kotlin"),
            wired.output,
        )
        assertFalse(
            wired.output.contains("could not add the generated sources"),
            wired.output,
        )

        val broken = runner(projectDir, "help", "-PfakeNoMain").build()
        assertTrue(
            broken.output.contains("could not add the generated sources"),
            broken.output,
        )
    }
}
