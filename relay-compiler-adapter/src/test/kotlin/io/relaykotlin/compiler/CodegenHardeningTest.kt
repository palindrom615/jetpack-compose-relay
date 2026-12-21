package io.relaykotlin.compiler

import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Parity item 11: compiler/codegen hardening against the real
 * relay-compiler 21.0.1 hardening fixtures (keyword fields/aliases/enum
 * values/input fields, nullable vs non-null enums, custom scalars,
 * list/singular nullability, object/list/enum/string variable defaults
 * containing `$` and quotes, literal field arguments).
 */
class CodegenHardeningTest {

    private fun compileGenerated(tempDir: File, files: List<File>): URLClassLoader {
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val messages = mutableListOf<String>()
        val collector = object : MessageCollector {
            override fun clear() = messages.clear()
            override fun hasErrors(): Boolean = messages.isNotEmpty()
            override fun report(
                severity: CompilerMessageSeverity,
                message: String,
                location: org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation?,
            ) {
                if (severity.isError) messages.add("${location?.path}:${location?.line} $message")
            }
        }
        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = files.map { it.absolutePath }
            noStdlib = true
            jvmTarget = "21"
        }
        assertEquals(
            ExitCode.OK,
            K2JVMCompiler().exec(collector, Services.EMPTY, args),
            "Generated hardening Kotlin must compile:\n" + messages.joinToString("\n"),
        )
        return URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)
    }

    @Test
    fun hardeningArtifactsGenerateCompilableTypedCodeWithVariables(@TempDir tempDir: File) {
        val artifactDir = File(tempDir, "__generated__").apply { mkdirs() }
        for (name in listOf("FixturesHardeningQuery.graphql.js", "FixturesHardening_hardening.graphql.js")) {
            File(artifactDir, name).writeText(RelayCompilerFixtures.artifactText(name))
        }
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = artifactDir,
            outputDir = File(tempDir, "src"),
            packageName = "com.hardening.generated",
            schemaFile = RelayCompilerFixtures.schemaFile,
        )
        val queryCode = generated.first { it.name == "FixturesHardeningQuery.kt" }.readText()
        val fragmentCode = generated.first { it.name == "FixturesHardening_hardening.kt" }.readText()

        // Typed variables: types from the compiler-printed operation text,
        // defaults from argumentDefinitions, enum/input/list conversion.
        assertTrue(queryCode.contains("data class Variables("), queryCode)
        // Loop6 L6-2: Variables implements the phantom-bound interface.
        assertTrue(
            queryCode.contains(": RelayVariables<FixturesHardeningQuery>"),
            queryCode,
        )
        assertTrue(
            queryCode.contains("override fun toVariablesMap()"),
            queryCode,
        )
        assertTrue(queryCode.contains("val filter: HardeningFilter? = HardeningFilter("), queryCode)
        assertTrue(queryCode.contains("`object` = \"a\\u0024b\\\"c\""), queryCode)
        assertTrue(queryCode.contains("status = PostStatus.PUBLISHED"), queryCode)
        assertTrue(queryCode.contains("nested = PostFilter("), queryCode)
        assertTrue(queryCode.contains("val ids: List<String>? = listOf(\"a\", \"b\")"), queryCode)
        assertTrue(queryCode.contains("val status: PostStatus? = PostStatus.ARCHIVED"), queryCode)
        assertTrue(queryCode.contains("val maybeStatus: PostStatus? = null"), queryCode)
        assertTrue(queryCode.contains("val requiredTerm: String)"), queryCode)
        assertTrue(queryCode.contains("status?.takeUnless"), queryCode)

        // Keyword fields/aliases, nullable enum, custom scalar, nullability.
        assertTrue(fragmentCode.contains("val `object`: String"), fragmentCode)
        assertTrue(fragmentCode.contains("val `when`: Int?"), fragmentCode)
        assertTrue(fragmentCode.contains("val `class`: String"), fragmentCode)
        assertTrue(fragmentCode.contains("val status: PostStatus?"), fragmentCode)
        assertTrue(
            fragmentCode.contains("(raw[\"status\"] as? String)?.let { PostStatus.safeValueOf(it) }"),
            fragmentCode,
        )
        assertTrue(fragmentCode.contains("val homepage: Any,"), fragmentCode)
        assertTrue(fragmentCode.contains("val mirror: Any?"), fragmentCode)
        assertTrue(fragmentCode.contains("val scores: List<Int>"), fragmentCode)
        assertTrue(fragmentCode.contains("val maybeScores: List<Int?>?"), fragmentCode)
        assertTrue(fragmentCode.contains("val statuses: List<PostStatus>"), fragmentCode)
        assertTrue(fragmentCode.contains("val maybeStatuses: List<PostStatus?>?"), fragmentCode)
        assertTrue(fragmentCode.contains("val children: List<FixturesHardening_hardening_Data_Children>"), fragmentCode)
        assertTrue(
            fragmentCode.contains("val maybeChildren: List<FixturesHardening_hardening_Data_MaybeChildren?>?"),
            fragmentCode,
        )

        val loader = compileGenerated(tempDir, generated)

        // Variables defaults + wire conversion, reflectively.
        val variablesClass = loader.loadClass("com.hardening.generated.FixturesHardeningQuery\$Variables")
        val variables = variablesClass.constructors
            .first { it.parameterCount == 7 }
            .newInstance(null, null, null, null, null, null, "required")
        @Suppress("UNCHECKED_CAST")
        val wire = variablesClass.getMethod("toVariablesMap").invoke(variables) as Map<String, Any?>
        assertTrue(
            variables is io.relaykotlin.runtime.query.RelayVariables<*>,
            "generated Variables must implement RelayVariables",
        )
        assertEquals("required", wire["requiredTerm"])
        assertTrue("filter" !in wire, "null variables are omitted, not explicit null: $wire")

        // Default-constructed Variables via the synthetic defaults constructor
        // is not reflectively stable; instead verify defaults through a
        // second instance built from the generated default values' wire form
        // by invoking the primary constructor with the documented defaults
        // replaced by explicit values.
        val filterClass = loader.loadClass("com.hardening.generated.HardeningFilter")
        val postStatus = loader.loadClass("com.hardening.generated.PostStatus")
        val published = postStatus.getField("PUBLISHED").get(null)
        val filter = filterClass.constructors.first { it.parameterCount == 5 }
            .newInstance("o", 3, published, listOf("x"), null)
        val variables2 = variablesClass.constructors.first { it.parameterCount == 7 }
            .newInstance(filter, listOf("a"), published, null, "t", 7, "r")
        @Suppress("UNCHECKED_CAST")
        val wire2 = variablesClass.getMethod("toVariablesMap").invoke(variables2) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val wireFilter = wire2["filter"] as Map<String, Any?>
        assertEquals("o", wireFilter["object"])
        assertEquals(3, wireFilter["when"])
        assertEquals("PUBLISHED", wireFilter["status"])
        assertEquals(listOf("x"), wireFilter["tags"])
        assertEquals("PUBLISHED", wire2["status"])
        assertTrue("maybeStatus" !in wire2, "null variables are omitted: $wire2")

        // parseData: nullable enum stays null, keyword enum value parses,
        // non-null custom scalar passes through, list nullability holds.
        val fragmentObj = loader.loadClass("com.hardening.generated.FixturesHardening_hardening")
            .getField("INSTANCE").get(null)
        val parse = fragmentObj.javaClass.getMethod("parseData", Map::class.java)
        val parsed = parse.invoke(
            fragmentObj,
            mapOf(
                "id" to "h1",
                "object" to "obj",
                "when" to null,
                "data" to true,
                "val" to null,
                "class" to "obj",
                "status" to null,
                "requiredStatus" to "DRAFT",
                "keywordStatus" to "object",
                "homepage" to "https://example.com",
                "mirror" to null,
                "scores" to listOf(1, 2),
                "maybeScores" to listOf(1, null),
                "statuses" to listOf("PUBLISHED"),
                "maybeStatuses" to listOf(null, "ARCHIVED"),
                "child" to mapOf("id" to "h2", "object" to "kid"),
                "maybeChild" to null,
                "children" to listOf(mapOf("id" to "h3")),
                "maybeChildren" to listOf(null),
            ),
        )
        fun prop(name: String): Any? =
            parsed.javaClass.getMethod("get" + name.replaceFirstChar { it.uppercase() }).invoke(parsed)
        assertEquals("obj", prop("object"))
        assertEquals(null, prop("when"))
        assertEquals(null, prop("status"))
        assertEquals("DRAFT", prop("requiredStatus").toString())
        assertEquals("object", prop("keywordStatus").toString())
        assertEquals("https://example.com", prop("homepage"))
        assertEquals(listOf(1, 2), prop("scores"))
        assertEquals(listOf(1, null), prop("maybeScores"))
        assertEquals(listOf(null, "ARCHIVED"), (prop("maybeStatuses") as List<*>).map { it?.toString() })
        assertEquals(listOf(null), prop("maybeChildren"))

        // Non-null linked field arriving null is an error, not a null Child.
        assertFailsWith<Exception> {
            parse.invoke(
                fragmentObj,
                mapOf(
                    "id" to "h1", "object" to "o", "data" to true, "class" to "o",
                    "requiredStatus" to "DRAFT", "homepage" to "u",
                    "scores" to emptyList<Int>(), "statuses" to emptyList<String>(),
                    "child" to null, "children" to emptyList<Any>(),
                ),
            )
        }
    }

    @Test
    fun literalEscapingAndLongLiteralsSurviveCodegen() {
        // Hand-written artifact JSON (not a compiler fixture): exercises the
        // literal emitter directly with control characters, $, quotes, and
        // a >32-bit integer literal that must stay a Long.
        val artifactJson = """
            {
              "kind": "Request",
              "params": {
                "name": "EscapingQuery",
                "operationKind": "query",
                "id": null,
                "text": "query EscapingQuery { echo }"
              },
              "operation": {
                "kind": "Operation",
                "name": "EscapingQuery",
                "argumentDefinitions": [],
                "selections": [
                  {
                    "kind": "ScalarField",
                    "name": "echo",
                    "alias": null,
                    "args": [
                      { "kind": "Literal", "name": "text", "value": "a${'$'}b\"c\\d\u0001e\u001ff" },
                      { "kind": "Literal", "name": "big", "value": 5000000000 },
                      { "kind": "Literal", "name": "nested", "value": { "list": [1, null, { "k": "v${'$'}" }] } }
                    ],
                    "storageKey": null
                  }
                ]
              },
              "fragment": {
                "kind": "Fragment",
                "name": "EscapingQuery",
                "type": "Query",
                "argumentDefinitions": [],
                "selections": [
                  { "kind": "ScalarField", "name": "echo", "alias": null, "args": null, "storageKey": null }
                ]
              }
            }
        """.trimIndent()
        val code = KotlinCodeGenerator.generate(
            RelayArtifactParser.parse(artifactJson),
            "com.escaping.generated",
        )
        assertTrue(code.contains("5000000000L"), code)
        assertTrue(code.contains("\\u0024"), code)
        assertTrue(code.contains("\\u0001"), code)
        assertTrue(code.contains("\\u001f"), code)
        assertTrue(!code.contains("\u0001"), code)
    }

    @Test
    fun cliGeneratesFromArtifactsAndReportsUsageErrors(@TempDir tempDir: File) {
        val artifactDir = File(tempDir, "__generated__").apply { mkdirs() }
        File(artifactDir, "FixturesHardening_hardening.graphql.js")
            .writeText(RelayCompilerFixtures.artifactText("FixturesHardening_hardening.graphql.js"))
        val outDir = File(tempDir, "out")
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()

        val ok = RelayCompilerCli.run(
            arrayOf(
                "--artifacts", artifactDir.path,
                "--output", outDir.path,
                "--package", "com.cli.generated",
                "--schema", RelayCompilerFixtures.schemaFile.path,
            ),
            PrintStream(out),
            PrintStream(err),
        )
        assertEquals(0, ok, err.toString())
        assertTrue(
            File(outDir, "com/cli/generated/FixturesHardening_hardening.kt").isFile,
            out.toString(),
        )
        assertTrue(File(outDir, "com/cli/generated/RelaySchemaTypes.kt").isFile)

        assertEquals(
            2,
            RelayCompilerCli.run(arrayOf("--artifacts", artifactDir.path), PrintStream(out), PrintStream(err)),
        )
        assertEquals(
            2,
            RelayCompilerCli.run(arrayOf("--nope"), PrintStream(out), PrintStream(err)),
        )
        assertEquals(
            0,
            RelayCompilerCli.run(arrayOf("--help"), PrintStream(out), PrintStream(err)),
        )
        assertEquals(
            2,
            RelayCompilerCli.run(
                arrayOf(
                    "--artifacts", File(tempDir, "missing").path,
                    "--output", outDir.path,
                    "--package", "com.cli.generated",
                ),
                PrintStream(out),
                PrintStream(err),
            ),
        )
    }
}
