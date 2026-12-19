package io.relaykotlin.compiler

import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Parity item 05 (compiler side): schema `implements`/`union` possible-types
 * derivation, AST emission of possible types, and sealed-hierarchy codegen
 * where abstract inline fragments match any possible type.
 */
class AbstractInlineFragmentCodegenTest {

    private val sdl = """
        interface Node { id: ID! }
        interface NamedNode implements Node { id: ID! name: String }
        type User implements Node { id: ID! name: String }
        type Post implements Node { id: ID! title: String }
        type Org implements NamedNode & Node { id: ID! name: String }
        union SearchResult = User | Post
    """.trimIndent()

    @Test
    fun schemaParserDerivesPossibleTypesFromImplementsAndUnion() {
        val schema = GraphQLSchemaParser.parse(sdl)
        assertEquals(setOf("User", "Post", "Org"), schema.possibleTypes["Node"])
        assertEquals(setOf("Org"), schema.possibleTypes["NamedNode"])
        assertEquals(setOf("User", "Post"), schema.possibleTypes["SearchResult"])
        assertTrue(schema.isAbstract("Node"))
        assertTrue(!schema.isAbstract("User"))
    }

    @Test
    fun codegenEmitsPossibleTypesAndAbstractSealedBranch(@TempDir tempDir: File) {
        val schema = GraphQLSchemaParser.parse(sdl)
        val artifact = """
            {
              "kind": "Fragment",
              "name": "Node_item",
              "type": "Node",
              "argumentDefinitions": [],
              "metadata": null,
              "selections": [
                {
                  "kind": "InlineFragment",
                  "type": "User",
                  "selections": [
                    { "kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null }
                  ]
                },
                {
                  "abstractKey": "__isNode",
                  "kind": "InlineFragment",
                  "type": "Node",
                  "selections": [
                    { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null }
                  ]
                }
              ]
            }
        """.trimIndent()

        val code = KotlinCodeGenerator.generate(
            RelayArtifactParser.parse(artifact),
            "com.abstract.relay",
            schema,
        )
        // Schema-derived possible types land on the emitted AST.
        assertTrue(
            code.contains("possibleTypes = setOf(\"Org\", \"Post\", \"User\")"),
            "generated AST must carry schema possible types:\n$code",
        )
        // Abstract branch matches any possible type; concrete branch first.
        assertTrue(code.contains("raw[\"__typename\"] in setOf(\"Org\", \"Post\", \"User\")"))
        assertTrue(
            code.indexOf("AsUser") < code.indexOf("in setOf"),
            "concrete branch must be tried before the abstract branch:\n$code",
        )
        // Abstract subclass takes __typename as a constructor parameter.
        assertTrue(code.contains("data class AsNode(override val __typename: String,"))

        val schemaCode = KotlinCodeGenerator.generateSchemaTypes(schema, "com.abstract.relay")
        assertTrue(schemaCode.contains("object RelayPossibleTypes"))
        assertTrue(schemaCode.contains("\"Node\" to setOf(\"Org\", \"Post\", \"User\")"))
        assertTrue(schemaCode.contains("PossibleTypesRegistry.registerAll(map)"))

        // Generated code compiles and parseData dispatches correctly.
        val srcDir = File(tempDir, "src").apply { mkdirs() }
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val fragFile = File(srcDir, "Node_item.kt").apply { writeText(code) }
        val schemaFile = File(srcDir, "SchemaTypes.kt").apply { writeText(schemaCode) }
        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = listOf(fragFile.absolutePath, schemaFile.absolutePath)
            noStdlib = true
            jvmTarget = "21"
        }
        assertEquals(ExitCode.OK, K2JVMCompiler().exec(MessageCollector.NONE, Services.EMPTY, args))

        val loader = URLClassLoader(arrayOf(classesDir.toURI().toURL()), this::class.java.classLoader)
        val fragObj = loader.loadClass("com.abstract.relay.Node_item").getField("INSTANCE").get(null)
        val parse = fragObj.javaClass.getMethod("parseData", Map::class.java)

        val user = parse.invoke(fragObj, mapOf("__typename" to "User", "name" to "Alice", "id" to "u1"))
        assertEquals("com.abstract.relay.Node_item_Data\$AsUser", user.javaClass.name)

        val post = parse.invoke(fragObj, mapOf("__typename" to "Post", "id" to "p1"))
        assertEquals("com.abstract.relay.Node_item_Data\$AsNode", post.javaClass.name)
        assertEquals("Post", post.javaClass.getMethod("get__typename").invoke(post))

        val unknown = parse.invoke(fragObj, mapOf("__typename" to "Comment", "id" to "c1"))
        assertEquals("com.abstract.relay.Node_item_Data\$Unknown", unknown.javaClass.name)
    }
}
