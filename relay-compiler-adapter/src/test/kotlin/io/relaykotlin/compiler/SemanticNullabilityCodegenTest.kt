package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequiredAction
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
 * Loop6 L6-4/L6-5: SDL `@semanticNonNull` preservation, artifact
 * `@throwOnFieldError` metadata, semantic-nullability codegen under
 * `@throwOnFieldError` (and only there), field-level
 * `@throwOnFieldError` preservation, and `@required` action-aware
 * codegen. Fixture artifacts are real relay-compiler 21.0.1 output
 * (`FixturesSemantic.js`).
 */
class SemanticNullabilityCodegenTest {

    @Test
    fun sdlParserPreservesSemanticNonNullLevelsAndFieldThrowOnFieldError() {
        val schema = GraphQLSchemaParser.parse(
            """
            directive @semanticNonNull(levels: [Int] = [0]) on FIELD_DEFINITION
            interface Named { nickname: String @semanticNonNull }
            type User implements Named {
              id: ID!
              nickname: String
              labels: [String] @semanticNonNull(levels: [0, 1])
              friends: [User] @semanticNonNull(levels: [0])
              risky: String @throwOnFieldError
              plain: String @deprecated(reason: "x @semanticNonNull")
            }
            type Query { viewer: User }
            """.trimIndent(),
        )
        // Interface annotation is found through the implements fallback
        // even though User redeclares the field without it... except the
        // redeclaration clears User's own entry, so the interface entry
        // is what the fallback returns.
        assertEquals(setOf(0), schema.semanticNonNullLevels("User", "nickname"))
        assertEquals(setOf(0, 1), schema.semanticNonNullLevels("User", "labels"))
        assertEquals(setOf(0), schema.semanticNonNullLevels("User", "friends"))
        assertEquals(emptySet(), schema.semanticNonNullLevels("User", "plain"))
        assertTrue(schema.isThrowOnFieldErrorField("User", "risky"))
        assertTrue(!schema.isThrowOnFieldErrorField("User", "labels"))
    }

    @Test
    fun fixtureArtifactsCarryThrowOnFieldErrorMetadataAndRequiredActions() {
        val query = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesSemanticQuery.graphql.js"),
        ).request
        assertTrue(query.fragment.throwOnFieldError)
        val viewer = assertIs<ReaderSelection.LinkedField>(query.fragment.selections.single())
        val actions = viewer.selections.filterIsInstance<ReaderSelection.RequiredField>()
            .map { it.action }
        // DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD lowers to
        // plain THROW in the real artifact (verified 21.0.1).
        assertEquals(
            listOf(RequiredAction.LOG, RequiredAction.NONE, RequiredAction.THROW),
            actions,
        )

        val fragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesSemantic_user.graphql.js"),
        ).fragment
        assertTrue(fragment.throwOnFieldError)

        val plain = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesPlainSemanticQuery.graphql.js"),
        ).request
        assertTrue(!plain.fragment.throwOnFieldError)
    }

    @Test
    fun parserAcceptsDangerouslyThrowActionFromHandWrittenArtifacts() {
        val parsed = RelayArtifactParser.parse(
            """
            {
              "kind": "Fragment", "name": "Danger_user", "type": "User",
              "argumentDefinitions": [],
              "metadata": { "throwOnFieldError": true },
              "selections": [
                {
                  "kind": "RequiredField",
                  "action": "DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD",
                  "field": { "kind": "ScalarField", "name": "bio", "alias": null, "args": null, "storageKey": null }
                }
              ]
            }
            """.trimIndent(),
        )
        val fragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(parsed).fragment
        assertTrue(fragment.throwOnFieldError)
        val required = assertIs<ReaderSelection.RequiredField>(fragment.selections.single())
        assertEquals(
            RequiredAction.DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD,
            required.action,
        )
    }

    @Test
    fun semanticFieldsTypeNonNullOnlyUnderThrowOnFieldError() {
        val schema = RelayCompilerFixtures.schema()
        val semanticCode = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesSemanticQuery.graphql.js"),
            "com.example.semantic",
            schema,
        )
        // @semanticNonNull levels [0] / [0, 1] under @throwOnFieldError.
        assertTrue(semanticCode.contains("val nickname: String"), semanticCode)
        assertTrue(semanticCode.contains("val labels: List<String>"), semanticCode)
        // @required: non-null for LOG, NONE, and THROW alike.
        assertTrue(semanticCode.contains("val bio: String"), semanticCode)
        assertTrue(semanticCode.contains("val avatarUrl: String"), semanticCode)
        assertTrue(semanticCode.contains("val riskyBio: String"), semanticCode)
        // Reader fragment carries the flag for the runtime.
        assertTrue(semanticCode.contains("throwOnFieldError = true"), semanticCode)

        val fragmentCode = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesSemantic_user.graphql.js"),
            "com.example.semantic",
            schema,
        )
        // Linked @semanticNonNull field and nested semantic field.
        assertTrue(
            fragmentCode.contains("val semanticBestFriend: FixturesSemantic_user_Data_SemanticBestFriend"),
            fragmentCode,
        )
        assertTrue(!fragmentCode.contains("val semanticBestFriend: FixturesSemantic_user_Data_SemanticBestFriend?"), fragmentCode)
        assertTrue(fragmentCode.contains("val nickname: String"), fragmentCode)

        // Without @throwOnFieldError the annotation is ignored,
        // matching relay-compiler typegen.
        val plainCode = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesPlainSemanticQuery.graphql.js"),
            "com.example.semantic",
            schema,
        )
        assertTrue(plainCode.contains("val nickname: String?"), plainCode)
        assertTrue(plainCode.contains("val labels: List<String?>?"), plainCode)
        assertTrue(!plainCode.contains("throwOnFieldError = true"), plainCode)
    }

    @Test
    fun fieldLevelThrowOnFieldErrorIsPreservedOntoReaderSelection() {
        val schema = GraphQLSchemaParser.parse(
            """
            type User { id: ID! risky: String @throwOnFieldError friend: User @throwOnFieldError }
            type Query { viewer: User }
            """.trimIndent(),
        )
        val parsed = RelayArtifactParser.parse(
            """
            {
              "kind": "Fragment", "name": "Risky_user", "type": "User",
              "argumentDefinitions": [],
              "selections": [
                { "kind": "ScalarField", "name": "risky", "alias": null, "args": null, "storageKey": null },
                {
                  "kind": "LinkedField", "name": "friend", "alias": null, "args": null,
                  "storageKey": null, "plural": false, "concreteType": "User",
                  "selections": [
                    { "kind": "ScalarField", "name": "id", "alias": null, "args": null, "storageKey": null }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
        val code = KotlinCodeGenerator.generate(parsed, "com.example.risky", schema)
        assertEquals(2, code.split("throwOnFieldError = true").size - 1, code)
    }

    private fun compileAndLoad(code: String, className: String, tempDir: File): Any {
        val srcFile = File(tempDir, "Generated.kt").apply { writeText(code) }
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
        return loader.loadClass(className).getField("INSTANCE").get(null)
    }

    @Test
    fun generatedSemanticAndRequiredParseDataBehavior(@TempDir tempDir: File) {
        val schema = GraphQLSchemaParser.parse(
            """
            directive @semanticNonNull(levels: [Int] = [0]) on FIELD_DEFINITION
            type User {
              id: ID!
              nickname: String @semanticNonNull
              labels: [String] @semanticNonNull(levels: [0, 1])
              bio: String
              avatarUrl: String
              riskyBio: String
            }
            type Query { viewer: User }
            """.trimIndent(),
        )
        val parsed = RelayArtifactParser.parse(
            """
            {
              "kind": "Fragment", "name": "Semantic_user", "type": "User",
              "argumentDefinitions": [],
              "metadata": { "throwOnFieldError": true },
              "selections": [
                { "kind": "ScalarField", "name": "nickname", "alias": null, "args": null, "storageKey": null },
                { "kind": "ScalarField", "name": "labels", "alias": null, "args": null, "storageKey": null },
                {
                  "kind": "RequiredField", "action": "LOG",
                  "field": { "kind": "ScalarField", "name": "bio", "alias": null, "args": null, "storageKey": null }
                },
                {
                  "kind": "RequiredField", "action": "NONE",
                  "field": { "kind": "ScalarField", "name": "avatarUrl", "alias": null, "args": null, "storageKey": null }
                },
                {
                  "kind": "RequiredField", "action": "THROW",
                  "field": { "kind": "ScalarField", "name": "riskyBio", "alias": null, "args": null, "storageKey": null }
                }
              ]
            }
            """.trimIndent(),
        )
        val code = KotlinCodeGenerator.generate(parsed, "com.example.semantic", schema)
        assertTrue(code.contains("val nickname: String"), code)
        assertTrue(code.contains("val labels: List<String>"), code)
        assertTrue(code.contains("val bio: String"), code)
        assertTrue(code.contains("val avatarUrl: String"), code)
        assertTrue(code.contains("val riskyBio: String"), code)

        val fragmentObj = compileAndLoad(code, "com.example.semantic.Semantic_user", tempDir)
        val parseMethod = fragmentObj.javaClass.getMethod("parseData", Map::class.java)
        fun parse(raw: Map<String, Any?>): Any = parseMethod.invoke(fragmentObj, raw)
        fun Any.getter(name: String): Any? =
            javaClass.getMethod("get" + name.replaceFirstChar { it.uppercase() }).invoke(this)

        val base = mapOf<String, Any?>(
            "nickname" to "annie",
            "labels" to listOf("a", "b"),
            "bio" to "hi",
            "avatarUrl" to "https://example.com/a.png",
            "riskyBio" to "risky",
        )
        val ok = parse(base)
        assertEquals("annie", ok.getter("nickname"))
        assertEquals(listOf("a", "b"), ok.getter("labels"))

        // Semantic null (no field error) cannot be held by the
        // non-null property: parseData throws naming the field.
        val semanticEx = assertFailsWith<InvocationTargetException> {
            parse(base + ("nickname" to null))
        }
        assertIs<IllegalStateException>(semanticEx.cause)
        assertTrue(semanticEx.cause!!.message!!.contains("@semanticNonNull"), semanticEx.cause!!.message)
        assertFailsWith<InvocationTargetException> { parse(base + ("labels" to null)) }
        assertFailsWith<InvocationTargetException> {
            parse(base + ("labels" to listOf("a", null)))
        }

        // LOG/NONE raw null: IllegalStateException naming the action
        // (the reader nulls the parent on the store path).
        val logEx = assertFailsWith<InvocationTargetException> { parse(base + ("bio" to null)) }
        assertIs<IllegalStateException>(logEx.cause)
        assertTrue(logEx.cause!!.message!!.contains("action: LOG"), logEx.cause!!.message)
        val noneEx = assertFailsWith<InvocationTargetException> {
            parse(base + ("avatarUrl" to null))
        }
        assertIs<IllegalStateException>(noneEx.cause)
        assertTrue(noneEx.cause!!.message!!.contains("action: NONE"), noneEx.cause!!.message)

        // THROW raw null: RequiredFieldMissingException, like the reader.
        val throwEx = assertFailsWith<InvocationTargetException> {
            parse(base + ("riskyBio" to null))
        }
        val requiredEx = assertIs<RequiredFieldMissingException>(throwEx.cause)
        assertEquals("riskyBio", requiredEx.path)
        assertEquals("Semantic_user", requiredEx.owner)
    }
}
