package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.RelayResult
import io.relaykotlin.runtime.query.RequiredFieldMissingException
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Parity item 03: `@required` / `@catch` / `@client` / `@relay_resolver`
 * selections generate typed fields instead of being dropped.
 */
class TypedDirectiveCodegenTest {

    private val schema = GraphQLSchemaParser.parse(
        """
        type Avatar { url: String! }
        type User {
          id: ID!
          name: String
          nickname: String
          bio: String
          avatar: Avatar
        }
        type Query { user: User }
        """.trimIndent(),
    )

    private val fragmentJson = """
        {
          "kind": "Fragment",
          "name": "UserCard_user",
          "type": "User",
          "argumentDefinitions": [],
          "selections": [
            {
              "kind": "RequiredField", "action": "THROW", "path": "name",
              "field": { "kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null }
            },
            {
              "kind": "RequiredField", "action": "THROW", "path": "avatar",
              "field": {
                "kind": "LinkedField", "name": "avatar", "alias": null, "args": null,
                "storageKey": null, "plural": false, "concreteType": "Avatar",
                "selections": [
                  { "kind": "ScalarField", "name": "url", "alias": null, "args": null, "storageKey": null }
                ]
              }
            },
            {
              "kind": "CatchField", "to": "RESULT",
              "field": { "kind": "ScalarField", "name": "nickname", "alias": null, "args": null, "storageKey": null }
            },
            {
              "kind": "CatchField", "to": "RESULT",
              "field": {
                "kind": "RequiredField", "action": "THROW", "path": "bio",
                "field": { "kind": "ScalarField", "name": "bio", "alias": null, "args": null, "storageKey": null }
              }
            },
            {
              "kind": "CatchField", "to": "NULL",
              "field": { "kind": "ScalarField", "name": "bio", "alias": "bioOrNull", "args": null, "storageKey": null }
            },
            {
              "kind": "ClientExtension",
              "selections": [
                { "kind": "ScalarField", "name": "localNote", "alias": null, "args": null, "storageKey": null }
              ]
            },
            {
              "kind": "RelayResolver",
              "name": "fullName",
              "alias": null,
              "fragment": {
                "kind": "Fragment", "name": "UserCard_fullName", "type": "User",
                "argumentDefinitions": [],
                "selections": [
                  { "kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null }
                ]
              }
            }
          ]
        }
    """.trimIndent()

    private fun generate(): String =
        KotlinCodeGenerator.generate(RelayArtifactParser.parse(fragmentJson), "com.example.typed", schema)

    @Test
    fun generatesTypedFieldsForRequiredCatchClientAndResolver() {
        val code = generate()
        // @required: schema-nullable String and linked field become non-null.
        assertTrue(code.contains("val name: String"), code)
        assertTrue(code.contains("val avatar: UserCard_user_Data_Avatar"), code)
        assertTrue(!code.contains("val avatar: UserCard_user_Data_Avatar?"), code)
        // @catch(to: RESULT): RelayResult, non-null inside when @required.
        assertTrue(code.contains("val nickname: RelayResult<String?>"), code)
        assertTrue(code.contains("val bio: RelayResult<String>"), code)
        // @catch(to: NULL): plain nullable.
        assertTrue(code.contains("val bioOrNull: String?"), code)
        // @client and @relay_resolver fields exist (Any? without a type model).
        assertTrue(code.contains("val localNote: Any?"), code)
        assertTrue(code.contains("val fullName: Any?"), code)
        // Reader selections are preserved, including the resolver fragment.
        assertTrue(code.contains("ReaderSelection.RelayResolver"), code)
        assertTrue(code.contains("UserCard_fullName"), code)
        assertTrue(code.contains("ReaderSelection.ClientExtension"), code)
    }

    @Test
    fun generatedFragmentCompilesAndParsesDirectiveFields(@TempDir tempDir: File) {
        val srcFile = File(tempDir, "UserCard_user.kt").apply { writeText(generate()) }
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = listOf(srcFile.absolutePath)
            noStdlib = true
            jvmTarget = "21"
        }
        assertEquals(ExitCode.OK, K2JVMCompiler().exec(MessageCollector.NONE, Services.EMPTY, args))

        val loader = URLClassLoader(arrayOf(classesDir.toURI().toURL()), this::class.java.classLoader)
        val fragmentObj = loader.loadClass("com.example.typed.UserCard_user").getField("INSTANCE").get(null)
        val parseMethod = fragmentObj.javaClass.getMethod("parseData", Map::class.java)
        fun parse(raw: Map<String, Any?>): Any = parseMethod.invoke(fragmentObj, raw)
        fun Any.getter(name: String): Any? =
            javaClass.getMethod("get" + name.replaceFirstChar { it.uppercase() }).invoke(this)

        val base = mapOf<String, Any?>(
            "name" to "Alice",
            "avatar" to mapOf("url" to "https://example.com/a.png"),
            "localNote" to "pinned",
            "fullName" to "Alice Liddell",
        )

        // Plain raw values (e.g. mutation response) are wrapped in Ok.
        val plain = parse(base + mapOf("nickname" to "ally", "bio" to "hi", "bioOrNull" to "hi"))
        assertEquals("Alice", plain.getter("name"))
        assertEquals("https://example.com/a.png", plain.getter("avatar")!!.getter("url"))
        assertEquals(RelayResult.Ok("ally"), plain.getter("nickname"))
        assertEquals(RelayResult.Ok("hi"), plain.getter("bio"))
        assertEquals("hi", plain.getter("bioOrNull"))
        assertEquals("pinned", plain.getter("localNote"))
        assertEquals("Alice Liddell", plain.getter("fullName"))

        // Reader-produced RelayResult values pass through; Err stays Err.
        val readerShaped = parse(
            base + mapOf(
                "nickname" to RelayResult.Ok("ally"),
                "bio" to RelayResult.Err(listOf(RuntimeException("bio failed"))),
                "bioOrNull" to null,
            ),
        )
        assertEquals(RelayResult.Ok("ally"), readerShaped.getter("nickname"))
        val bioResult = assertIs<RelayResult.Err>(readerShaped.getter("bio"))
        assertEquals("bio failed", bioResult.errors.single().message)
        assertEquals(null, readerShaped.getter("bioOrNull"))

        // @catch(to: RESULT) over @required converts a null to Err on raw data.
        val caught = parse(base + mapOf("nickname" to null, "bio" to null, "bioOrNull" to null))
        assertEquals(RelayResult.Ok(null), caught.getter("nickname"))
        assertIs<RelayResult.Err>(caught.getter("bio"))

        // @required(action: THROW) null throws RequiredFieldMissingException
        // (loop6 L6-5) instead of silently producing a value.
        val ex = assertFailsWith<InvocationTargetException> {
            parse(base + mapOf("name" to null, "nickname" to "ally", "bio" to "hi", "bioOrNull" to "hi"))
        }
        val requiredEx = assertIs<RequiredFieldMissingException>(ex.cause)
        assertEquals("name", requiredEx.path)
        assertFailsWith<InvocationTargetException> {
            parse(base + mapOf("avatar" to null, "nickname" to "ally", "bio" to "hi", "bioOrNull" to "hi"))
        }
    }
}
