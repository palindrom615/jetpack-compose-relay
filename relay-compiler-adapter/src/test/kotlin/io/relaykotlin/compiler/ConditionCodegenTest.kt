package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ReaderSelection
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Parity item 02: reader `Condition` (`@include` / `@skip`) survives artifact
 * parsing and code generation, with a nullable typed field.
 */
class ConditionCodegenTest {

    private val fragmentJson = """
        {
          "kind": "Fragment",
          "name": "UserCard_user",
          "type": "User",
          "argumentDefinitions": [
            { "kind": "LocalArgument", "name": "showEmail", "defaultValue": false }
          ],
          "selections": [
            { "kind": "ScalarField", "name": "name", "alias": null, "args": null, "storageKey": null },
            {
              "kind": "Condition",
              "condition": "showEmail",
              "passingValue": true,
              "selections": [
                { "kind": "ScalarField", "name": "email", "alias": null, "args": null, "storageKey": null }
              ]
            }
          ]
        }
    """.trimIndent()

    private val schema = GraphQLSchemaParser.parse(
        """
        type User { name: String! email: String! }
        type Query { user: User }
        """.trimIndent(),
    )

    @Test
    fun parsesReaderConditionAndGeneratesNullableTypedField() {
        val parsed = RelayArtifactParser.parse(fragmentJson)
        val fragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(parsed).fragment
        val condition = assertIs<ReaderSelection.Condition>(fragment.selections[1])
        assertEquals("showEmail", condition.condition)
        assertEquals(true, condition.passingValue)
        assertEquals(1, condition.selections.size)

        val code = KotlinCodeGenerator.generate(parsed, "com.example.cond", schema)
        assertTrue(code.contains("ReaderSelection.Condition(condition = \"showEmail\""), code)
        // email is String! in the schema but may be absent when @include is off.
        assertTrue(code.contains("val email: String?"), code)
        assertTrue(code.contains("val name: String"), code)
    }

    @Test
    fun generatedConditionFragmentCompilesAndParsesAbsentAndPresentValues(@TempDir tempDir: File) {
        val parsed = RelayArtifactParser.parse(fragmentJson)
        val code = KotlinCodeGenerator.generate(parsed, "com.example.cond", schema)
        val srcFile = File(tempDir, "UserCard_user.kt").apply { writeText(code) }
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
        val fragmentObj = loader.loadClass("com.example.cond.UserCard_user").getField("INSTANCE").get(null)
        val parseMethod = fragmentObj.javaClass.getMethod("parseData", Map::class.java)

        val withoutEmail = parseMethod.invoke(fragmentObj, mapOf("name" to "Alice"))
        assertEquals(null, withoutEmail.javaClass.getMethod("getEmail").invoke(withoutEmail))

        val withEmail = parseMethod.invoke(
            fragmentObj,
            mapOf("name" to "Alice", "email" to "alice@example.com"),
        )
        assertEquals("alice@example.com", withEmail.javaClass.getMethod("getEmail").invoke(withEmail))
    }
}
