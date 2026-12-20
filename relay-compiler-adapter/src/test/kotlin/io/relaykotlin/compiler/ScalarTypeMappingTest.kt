package io.relaykotlin.compiler

import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop5 L5-7: custom scalar type mapping (`scalarTypes`). Mapped scalars
 * type fields/variables/input fields (lists included) instead of `Any`,
 * decode String wire values for well-known types, pass already-typed
 * values through (ScalarCodec/resolver), encode variables via
 * `toString()`, and unmapped scalars keep the `Any` default. Generated
 * code is compile-checked with K2JVMCompiler and executed reflectively.
 */
class ScalarTypeMappingTest {

    private val sdl = """
        scalar DateTime
        scalar Money
        scalar Json
        input EventFilter { since: DateTime limit: Int = 10 }
        type Event {
          id: ID!
          startsAt: DateTime!
          endsAt: DateTime
          history: [DateTime!]!
          price: Money
          meta: Json
        }
        type Query { events(filter: EventFilter, since: DateTime): [Event!]! }
    """.trimIndent()

    private fun scalarField(name: String) =
        """{ "kind": "ScalarField", "name": "$name", "alias": null, "args": null, "storageKey": null }"""

    private val fragmentJs = """
        "use strict";
        var node = {
          "kind": "Fragment", "name": "EventRow_event", "type": "Event",
          "argumentDefinitions": [],
          "selections": [
            ${scalarField("id")}, ${scalarField("startsAt")}, ${scalarField("endsAt")},
            ${scalarField("history")}, ${scalarField("price")}, ${scalarField("meta")}
          ]
        };
        module.exports = node;
    """.trimIndent()

    private val queryJs = """
        "use strict";
        var node = {
          "kind": "Request",
          "params": { "name": "EventsQuery", "operationKind": "query", "id": null,
            "text": "query EventsQuery(\u0024since: DateTime = \"2026-01-01T00:00:00Z\", \u0024filter: EventFilter) { events(filter: \u0024filter, since: \u0024since) { id startsAt } }" },
          "operation": {
            "kind": "Operation", "name": "EventsQuery",
            "argumentDefinitions": [
              { "kind": "LocalArgument", "name": "since", "defaultValue": "2026-01-01T00:00:00Z" },
              { "kind": "LocalArgument", "name": "filter", "defaultValue": null }
            ],
            "selections": [
              { "kind": "LinkedField", "name": "events", "alias": null, "args": null,
                "storageKey": null, "plural": true, "concreteType": "Event",
                "selections": [ ${scalarField("id")}, ${scalarField("startsAt")} ] }
            ]
          },
          "fragment": {
            "kind": "Fragment", "name": "EventsQuery", "type": "Query",
            "argumentDefinitions": [],
            "selections": [
              { "kind": "LinkedField", "name": "events", "alias": null, "args": null,
                "storageKey": null, "plural": true, "concreteType": "Event",
                "selections": [ ${scalarField("id")}, ${scalarField("startsAt")} ] }
            ]
          }
        };
        module.exports = node;
    """.trimIndent()

    private fun writeProject(tempDir: File): Triple<File, File, File> {
        val artifactDir = File(tempDir, "__generated__").apply { mkdirs() }
        File(artifactDir, "EventRow_event.graphql.js").writeText(fragmentJs)
        File(artifactDir, "EventsQuery.graphql.js").writeText(queryJs)
        val schemaFile = File(tempDir, "schema.graphql").apply { writeText(sdl) }
        val srcDir = File(tempDir, "src").apply { mkdirs() }
        return Triple(artifactDir, schemaFile, srcDir)
    }

    @Test
    fun mappedScalarsTypeFieldsVariablesAndInputsAndCompile(@TempDir tempDir: File) {
        val (artifactDir, schemaFile, srcDir) = writeProject(tempDir)
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = artifactDir,
            outputDir = srcDir,
            packageName = "com.scalar.relay",
            schemaFile = schemaFile,
            scalarTypes = mapOf(
                "DateTime" to "java.time.Instant",
                "Money" to "com.example.Money",
            ),
        )
        val byName = generated.associateBy { it.name }
        val fragment = byName.getValue("EventRow_event.kt").readText()
        assertTrue(fragment.contains("val startsAt: java.time.Instant"), fragment)
        assertTrue(fragment.contains("val endsAt: java.time.Instant?"), fragment)
        assertTrue(fragment.contains("val history: List<java.time.Instant>"), fragment)
        assertTrue(fragment.contains("val price: com.example.Money?"), fragment)
        // Unmapped custom scalar keeps the Any default.
        assertTrue(fragment.contains("val meta: Any?"), fragment)
        val query = byName.getValue("EventsQuery.kt").readText()
        assertTrue(
            query.contains(
                "val since: java.time.Instant? = java.time.Instant.parse(\"2026-01-01T00:00:00Z\")",
            ),
            query,
        )
        val schemaTypes = byName.getValue("RelaySchemaTypes.kt").readText()
        assertTrue(schemaTypes.contains("val since: java.time.Instant? = null"), schemaTypes)

        // Compile generated code together with the custom mapped type.
        val moneyFile = File(tempDir, "Money.kt").apply {
            writeText(
                "package com.example\n\n" +
                    "data class Money(val cents: Long) {\n" +
                    "    override fun toString(): String = cents.toString()\n" +
                    "}\n",
            )
        }
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = (generated + moneyFile).map { it.absolutePath }
            noStdlib = true
            jvmTarget = "21"
        }
        assertEquals(
            ExitCode.OK,
            K2JVMCompiler().exec(MessageCollector.NONE, Services.EMPTY, args),
            "scalar-mapped generated Kotlin must compile",
        )

        val loader = URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)
        val moneyClass = loader.loadClass("com.example.Money")
        val money = moneyClass.getConstructor(Long::class.javaPrimitiveType).newInstance(1299L)

        // parseData: String wire decodes, already-typed passes through,
        // lists decode elementwise, unmapped stays raw.
        val fragmentObjClass = loader.loadClass("com.scalar.relay.EventRow_event")
        val fragmentObj = fragmentObjClass.getField("INSTANCE").get(null)
        val parseData = fragmentObjClass.getMethod("parseData", Map::class.java)
        val data = parseData.invoke(
            fragmentObj,
            mapOf(
                "id" to "e1",
                "startsAt" to "2026-12-20T10:15:30Z",
                "endsAt" to Instant.parse("2026-12-20T12:00:00Z"),
                "history" to listOf("2026-12-19T00:00:00Z", "2026-12-20T00:00:00Z"),
                "price" to money,
                "meta" to mapOf("k" to "v"),
            ),
        )
        fun field(name: String): Any? =
            data.javaClass.getMethod("get" + name.replaceFirstChar { it.uppercase() }).invoke(data)
        assertEquals(Instant.parse("2026-12-20T10:15:30Z"), field("startsAt"))
        assertEquals(Instant.parse("2026-12-20T12:00:00Z"), field("endsAt"))
        assertEquals(
            listOf(Instant.parse("2026-12-19T00:00:00Z"), Instant.parse("2026-12-20T00:00:00Z")),
            field("history"),
        )
        assertEquals(money, field("price"))
        assertEquals(mapOf("k" to "v"), field("meta"))

        // Cast-only mapped type with a raw wire value fails with guidance
        // instead of silently nulling the typed field.
        val failure = assertFailsWith<Exception> {
            parseData.invoke(
                fragmentObj,
                mapOf(
                    "id" to "e1",
                    "startsAt" to "2026-12-20T10:15:30Z",
                    "history" to emptyList<String>(),
                    "price" to "1299",
                ),
            )
        }
        assertTrue(
            generateSequence(failure as Throwable) { it.cause }
                .any { it.message?.contains("ScalarCodec") == true },
            "expected ScalarCodec guidance, was: $failure",
        )

        // Variables + input encode to wire strings; default decodes.
        val filterClass = loader.loadClass("com.scalar.relay.EventFilter")
        val filter = filterClass
            .getConstructor(Instant::class.java, Integer::class.java)
            .newInstance(Instant.parse("2026-06-01T00:00:00Z"), 10)
        val variablesClass = loader.loadClass("com.scalar.relay.EventsQuery\$Variables")
        val variables = variablesClass
            .getConstructor(Instant::class.java, filterClass)
            .newInstance(Instant.parse("2026-07-01T00:00:00Z"), filter)
        @Suppress("UNCHECKED_CAST")
        val wire = variablesClass.getMethod("toVariablesMap").invoke(variables) as Map<String, Any?>
        assertEquals("2026-07-01T00:00:00Z", wire["since"])
        assertEquals(
            mapOf("since" to "2026-06-01T00:00:00Z", "limit" to 10),
            wire["filter"],
        )
        // Default-constructed Variables carries the decoded default.
        val defaultVariables = variablesClass
            .getConstructor(Instant::class.java, filterClass)
            .newInstance(Instant.parse("2026-01-01T00:00:00Z"), null)
        assertEquals(
            Instant.parse("2026-01-01T00:00:00Z"),
            variablesClass.getMethod("getSince").invoke(defaultVariables),
        )
    }

    @Test
    fun unmappedScalarsStayAnyAndInvalidMappingsFailFast(@TempDir tempDir: File) {
        val (artifactDir, schemaFile, srcDir) = writeProject(tempDir)
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = artifactDir,
            outputDir = srcDir,
            packageName = "com.scalar.relay",
            schemaFile = schemaFile,
        )
        val fragment = generated.first { it.name == "EventRow_event.kt" }.readText()
        assertTrue(fragment.contains("val startsAt: Any"), fragment)
        assertTrue(fragment.contains("val endsAt: Any?"), fragment)

        val schema = GraphQLSchemaParser.parse(sdl)
        val artifact = RelayArtifactParser.parse(fragmentJs)
        assertFailsWith<IllegalArgumentException> {
            KotlinCodeGenerator.generate(
                artifact, "com.scalar.relay", schema,
                scalarTypes = mapOf("String" to "java.time.Instant"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            KotlinCodeGenerator.generate(
                artifact, "com.scalar.relay", schema,
                scalarTypes = mapOf("DateTime" to "Instant"),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            KotlinCodeGenerator.generate(
                artifact, "com.scalar.relay", schema,
                scalarTypes = mapOf("DateTime" to "java.time.Instant?"),
            )
        }
    }

    @Test
    fun cliScalarTypeOptionThreadsToCodegen(@TempDir tempDir: File) {
        val (artifactDir, schemaFile, srcDir) = writeProject(tempDir)
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = RelayCompilerCli.run(
            arrayOf(
                "--artifacts", artifactDir.path,
                "--output", srcDir.path,
                "--package", "com.scalar.relay",
                "--schema", schemaFile.path,
                "--scalar-type", "DateTime=java.time.Instant",
            ),
            PrintStream(out),
            PrintStream(err),
        )
        assertEquals(0, code, err.toString())
        val fragment = File(srcDir, "com/scalar/relay/EventRow_event.kt").readText()
        assertTrue(fragment.contains("val startsAt: java.time.Instant"), fragment)

        val badCode = RelayCompilerCli.run(
            arrayOf(
                "--artifacts", artifactDir.path,
                "--output", srcDir.path,
                "--package", "com.scalar.relay",
                "--scalar-type", "DateTime",
            ),
            PrintStream(ByteArrayOutputStream()),
            PrintStream(ByteArrayOutputStream()),
        )
        assertEquals(2, badCode)
    }
}
