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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Loop8 compiler-adapter/codegen regression tests: every audit finding
 * (codegen type loss, runner fail-open, duplicate/name collisions,
 * non-null fabrication, parser silent defaults, __typename/conditional
 * spreads, @inline type recovery, SDL/docblock silent drops, explicit
 * null variables, Compose @Immutable opt-in) has a test here that
 * failed against the pre-loop8 code.
 */
class Loop8CodegenHardeningTest {

    private val schema = GraphQLSchemaParser.parse(
        """
        interface Node { id: ID! }
        type User implements Node { id: ID! name: String! email: String }
        type Post implements Node { id: ID! title: String! }
        type Query {
          node(id: ID!): Node
          viewer: User
          postMatrix: [[Post!]!]!
          maybePostMatrix: [[Post]]
        }
        """.trimIndent(),
    )

    private fun scalar(name: String, alias: String? = null): String =
        """{"kind":"ScalarField","name":"$name","alias":${alias?.let { "\"$it\"" } ?: "null"},"args":null,"storageKey":null}"""

    private fun fragment(name: String, type: String, selections: String, extra: String = ""): String =
        """{"kind":"Fragment","name":"$name","type":"$type","argumentDefinitions":[],"metadata":null,"selections":[$selections]$extra}"""

    private fun generate(json: String, pkg: String = "com.loop8", schema: GraphQLSchema? = this.schema): String =
        KotlinCodeGenerator.generate(RelayArtifactParser.parse(json), pkg, schema)

    private fun compileGenerated(
        tempDir: File,
        sources: Map<String, String>,
    ): URLClassLoader {
        val srcDir = File(tempDir, "src-${sources.hashCode()}").apply { mkdirs() }
        val classesDir = File(tempDir, "classes-${sources.hashCode()}").apply { mkdirs() }
        val files = sources.map { (name, code) ->
            File(srcDir, name).apply { writeText(code) }
        }
        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = files.map { it.absolutePath }
            noStdlib = true
            jvmTarget = "21"
        }
        val messages = mutableListOf<String>()
        val collector = object : MessageCollector {
            override fun clear() = messages.clear()
            override fun hasErrors(): Boolean = messages.isNotEmpty()
            override fun report(
                severity: org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity,
                message: String,
                location: org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation?,
            ) {
                if (severity.isError) messages.add("$location $message")
            }
        }
        assertEquals(
            ExitCode.OK,
            K2JVMCompiler().exec(collector, Services.EMPTY, args),
            "generated code must compile: $messages",
        )
        return URLClassLoader(arrayOf(classesDir.toURI().toURL()), this::class.java.classLoader)
    }

    private fun parseData(loader: URLClassLoader, className: String, raw: Map<String, Any?>): Any {
        val obj = loader.loadClass(className).getField("INSTANCE").get(null)
        return obj.javaClass.getMethod("parseData", Map::class.java).invoke(obj, raw)
    }

    private fun prop(target: Any, getter: String): Any? =
        target.javaClass.getMethod(getter).invoke(target)

    // HIGH 8: InlineFragment under Condition/ClientExtension.
    @Test
    fun inlineFragmentUnderConditionAndClientExtensionSurvives(@TempDir tempDir: File) {
        val json = fragment(
            "NodeCard_node", "Node",
            """
            ${scalar("id")},
            {"kind":"Condition","condition":"show","passingValue":true,"selections":[
              {"kind":"InlineFragment","type":"User","selections":[${scalar("name")}]}
            ]},
            {"kind":"ClientExtension","selections":[
              {"kind":"InlineFragment","type":"Post","selections":[${scalar("title")}]}
            ]}
            """.trimIndent(),
        )
        val code = generate(json)
        assertTrue(code.contains("sealed interface NodeCard_node_Data"), code)
        assertTrue(code.contains("data class AsUser("), code)
        // Condition branch field is nullable (absent when @include off).
        assertTrue(code.contains("val name: String?"), code)
        assertTrue(code.contains("data class AsPost("), code)
        assertTrue(code.contains("val title: String"), code)

        val loader = compileGenerated(tempDir, mapOf("NodeCard_node.kt" to code))
        val user = parseData(
            loader, "com.loop8.NodeCard_node",
            mapOf("__typename" to "User", "id" to "u1", "name" to "Alice"),
        )
        assertEquals("Alice", prop(user, "getName"))
        val userHidden = parseData(
            loader, "com.loop8.NodeCard_node",
            mapOf("__typename" to "User", "id" to "u1"),
        )
        assertEquals(null, prop(userHidden, "getName"))
        val post = parseData(
            loader, "com.loop8.NodeCard_node",
            mapOf("__typename" to "Post", "id" to "p1", "title" to "Hello"),
        )
        assertEquals("Hello", prop(post, "getTitle"))
    }

    // HIGH 8: polymorphic Data fragment spreads (common + branch-only).
    @Test
    fun polymorphicSpreadsAreKeptCommonAndBranchOnly(@TempDir tempDir: File) {
        val child = generate(fragment("Child_node", "Node", scalar("id")))
        val postCard = generate(fragment("PostCard_post", "Post", scalar("title")))
        val node = generate(
            fragment(
                "NodeCard_node", "Node",
                """
                {"kind":"FragmentSpread","name":"Child_node","args":null},
                {"kind":"InlineFragment","type":"User","selections":[${scalar("name")}]},
                {"kind":"InlineFragment","type":"Post","selections":[
                  ${scalar("title")},
                  {"kind":"FragmentSpread","name":"PostCard_post","args":null}
                ]}
                """.trimIndent(),
            ),
        )
        // Common spread: sealed interface implements the child Key, so
        // every branch value can be passed to the child fragment.
        assertTrue(node.contains("sealed interface NodeCard_node_Data : Child_node_Key"), node)
        // Branch-only spread: AsPost carries it as a non-null ref
        // property (a class cannot implement two _Key interfaces, each
        // extending FragmentRef<ChildData> with a different type).
        assertTrue(node.contains("data class AsPost("), node)
        assertTrue(node.contains("val PostCard_post_ref: PostCard_post_Key"), node)
        assertTrue(node.contains("override val __id: DataID"), node)
        assertTrue(node.contains("override val __fragments: Map<String, Map<String, Any?>>"), node)

        val loader = compileGenerated(
            tempDir,
            mapOf(
                "Child_node.kt" to child,
                "PostCard_post.kt" to postCard,
                "NodeCard_node.kt" to node,
            ),
        )
        val raw = mapOf(
            "__typename" to "Post", "title" to "Hello", "__id" to "p1",
            "__fragments" to mapOf(
                "Child_node" to emptyMap<String, Any?>(),
                "PostCard_post" to emptyMap<String, Any?>(),
            ),
        )
        val post = parseData(loader, "com.loop8.NodeCard_node", raw)
        assertEquals("p1", prop(post, "get__id"))
        // The branch value really is usable as both fragment refs.
        val childKey = loader.loadClass("com.loop8.Child_node_Key")
        val postCardKey = loader.loadClass("com.loop8.PostCard_post_Key")
        assertTrue(childKey.isInstance(post))
        assertTrue(postCardKey.isInstance(prop(post, "getPostCard_post_ref")))
    }

    // HIGH 8: nested linked list [[Post!]!]! / [[Post]].
    @Test
    fun nestedLinkedListKeepsEveryLevel(@TempDir tempDir: File) {
        val linked = { name: String ->
            """{"kind":"LinkedField","name":"$name","alias":null,"args":null,"storageKey":null,
               "plural":true,"concreteType":"Post","selections":[${scalar("title")}]}"""
        }
        val json = fragment(
            "Matrix_query", "Query",
            "${linked("postMatrix")},${linked("maybePostMatrix")}",
        )
        val code = generate(json)
        assertTrue(code.contains("val postMatrix: List<List<Matrix_query_Data_PostMatrix>>"), code)
        assertTrue(
            code.contains("val maybePostMatrix: List<List<Matrix_query_Data_MaybePostMatrix?>?>?"),
            code,
        )
        assertFalse(code.contains("Unknown"), code)

        val loader = compileGenerated(tempDir, mapOf("Matrix_query.kt" to code))
        val parsed = parseData(
            loader, "com.loop8.Matrix_query",
            mapOf(
                "postMatrix" to listOf(listOf(mapOf("title" to "a")), emptyList<Any>()),
                "maybePostMatrix" to listOf(null, listOf(null, mapOf("title" to "b"))),
            ),
        )
        val matrix = prop(parsed, "getPostMatrix") as List<*>
        assertEquals("a", prop((matrix[0] as List<*>)[0]!!, "getTitle"))
        val maybe = prop(parsed, "getMaybePostMatrix") as List<*>
        assertEquals(null, maybe[0])
        assertEquals(null, (maybe[1] as List<*>)[0])

        // A null inner list in [[Post!]!]! is an error, not emptyList().
        val error = assertFailsWith<Exception> {
            parseData(
                loader, "com.loop8.Matrix_query",
                mapOf("postMatrix" to listOf(null), "maybePostMatrix" to null),
            )
        }
        assertTrue(error.cause?.message?.contains("postMatrix") == true, "$error")
    }

    // HIGH 8: SplitOperation argumentDefinitions.
    @Test
    fun splitOperationKeepsArgumentDefinitions() {
        val json = """
            {"kind":"SplitOperation","name":"PostDetail_defer",
             "argumentDefinitions":[
               {"kind":"LocalArgument","name":"count","defaultValue":10},
               {"kind":"LocalArgument","name":"term","defaultValue":null}
             ],
             "selections":[${scalar("id")}]}
        """.trimIndent()
        val code = generate(json)
        assertTrue(code.contains("argumentDefinitions = listOf("), code)
        assertTrue(code.contains("""NormalizationArgumentDefinition("count", 10)"""), code)
        assertTrue(code.contains("""NormalizationArgumentDefinition("term", null)"""), code)
    }

    // HIGH 9 (runner side): fail-open inputs and zero artifacts.
    @Test
    fun runnerFailsFastOnMissingInputsAndZeroArtifacts(@TempDir tempDir: File) {
        val artifactDir = File(tempDir, "artifacts").apply { mkdirs() }
        File(artifactDir, "Child_node.graphql.js")
            .writeText(fragment("Child_node", "Node", scalar("id")))
        val runner = RelayCompilerRunner()
        fun generateWith(
            schemaFile: File? = null,
            clientSchemaFiles: List<File> = emptyList(),
            resolverSourceFiles: List<File> = emptyList(),
            dir: File = artifactDir,
        ) = runner.generateKotlinFromArtifacts(
            artifactDir = dir,
            outputDir = File(tempDir, "out-${System.nanoTime()}"),
            packageName = "com.loop8.runner",
            schemaFile = schemaFile,
            clientSchemaFiles = clientSchemaFiles,
            resolverSourceFiles = resolverSourceFiles,
        )

        val missingSchema = assertFailsWith<RelayCompilerException> {
            generateWith(schemaFile = File(tempDir, "nope.graphql"))
        }
        assertTrue(missingSchema.message!!.contains("schema file does not exist"), missingSchema.message)
        assertFailsWith<RelayCompilerException> {
            generateWith(clientSchemaFiles = listOf(File(tempDir, "nope-client.graphql")))
        }
        assertFailsWith<RelayCompilerException> {
            generateWith(resolverSourceFiles = listOf(File(tempDir, "nope-resolvers")))
        }
        assertFailsWith<RelayCompilerException> {
            generateWith(dir = File(tempDir, "no-such-dir"))
        }

        // Zero artifacts fails even though a schema-types file could be
        // generated from the schema alone.
        val emptyDir = File(tempDir, "empty").apply { mkdirs() }
        val schemaFile = File(tempDir, "schema.graphql").apply {
            writeText("enum Status { ON OFF }\ntype Query { ok: Boolean }")
        }
        val zero = assertFailsWith<RelayCompilerException> {
            generateWith(schemaFile = schemaFile, dir = emptyDir)
        }
        assertTrue(zero.message!!.contains("No relay-compiler artifacts"), zero.message)
    }

    // MEDIUM: duplicate responseKey merge + nested class duplicate emit.
    @Test
    fun duplicateResponseKeyMergesStrongestAndDedupesNestedClass(@TempDir tempDir: File) {
        val viewer = { selections: String ->
            """{"kind":"LinkedField","name":"viewer","alias":null,"args":null,"storageKey":null,
               "plural":false,"concreteType":"User","selections":[$selections]}"""
        }
        val json = fragment(
            "Dup_query", "Query",
            """
            {"kind":"Condition","condition":"show","passingValue":true,"selections":[${scalar("viewer", "label")}]},
            ${viewer(scalar("name"))},
            {"kind":"Condition","condition":"show","passingValue":true,"selections":[${viewer(scalar("name"))}]}
            """.trimIndent(),
        )
        // label is not in schema (Any?) under condition; viewer linked
        // selected plainly and under condition with identical shape.
        val code = generate(json)
        assertEquals(1, Regex("data class Dup_query_Data_Viewer\\(").findAll(code).count(), code)
        assertEquals(1, Regex("val viewer:").findAll(code).count(), code)
        // Unconditional (stronger) form wins over condition-nullable.
        assertTrue(code.contains("val viewer: Dup_query_Data_Viewer?"), code)
        compileGenerated(tempDir, mapOf("Dup_query.kt" to code))

        // Same response key, incompatible types: codegen error, not
        // first-wins.
        val conflict = fragment(
            "Conflict_user", "User",
            "${scalar("name", "x")},${scalar("id", "x")}",
        )
        // name/id are both String here; use a schema where they differ.
        val conflictSchema = GraphQLSchemaParser.parse(
            "type User { name: String! age: Int! } type Query { viewer: User }",
        )
        val conflictJson = fragment(
            "Conflict_user", "User",
            "${scalar("name", "x")},${scalar("age", "x")}",
        )
        val error = assertFailsWith<IllegalStateException> {
            generate(conflictJson, schema = conflictSchema)
        }
        assertTrue(error.message!!.contains("Conflicting duplicate response key 'x'"), error.message)
        // (conflict val above only documents the same-type merge case)
        assertTrue(generate(conflict).contains("val x: String"))
    }

    // MEDIUM: name collisions (alias foo/Foo, register helper, enum
    // name/ordinal/entries, artifact basename, RelayPossibleTypes).
    @Test
    fun nameCollisionsAreDisambiguatedOrFailFast(@TempDir tempDir: File) {
        val aliasSchema = GraphQLSchemaParser.parse(
            """
            type User { name: String! }
            type Post { title: String! }
            type Query { foo: User, Foo: Post }
            """.trimIndent(),
        )
        val linked = { name: String, type: String, field: String ->
            """{"kind":"LinkedField","name":"$name","alias":null,"args":null,"storageKey":null,
               "plural":false,"concreteType":"$type","selections":[${scalar(field)}]}"""
        }
        val code = generate(
            fragment(
                "Alias_query", "Query",
                "${linked("foo", "User", "name")},${linked("Foo", "Post", "title")}",
            ),
            schema = aliasSchema,
        )
        assertTrue(code.contains("data class Alias_query_Data_Foo("), code)
        assertTrue(code.contains("data class Alias_query_Data_Foo_2("), code)
        compileGenerated(tempDir, mapOf("Alias_query.kt" to code))

        // Enum values name/ordinal/entries cannot be Kotlin entries.
        val enumSchema = GraphQLSchemaParser.parse(
            "enum Weird { name ordinal entries OK }\ntype Query { w: Weird }",
        )
        val schemaCode = KotlinCodeGenerator.generateSchemaTypes(enumSchema, "com.loop8.enums")
        assertTrue(schemaCode.contains("name_,"), schemaCode)
        assertTrue(schemaCode.contains("ordinal_,"), schemaCode)
        assertTrue(schemaCode.contains("entries_,"), schemaCode)
        assertTrue(schemaCode.contains("fun wireNameOf"), schemaCode)
        val loader = compileGenerated(tempDir, mapOf("SchemaTypes.kt" to schemaCode))
        val companion = loader.loadClass("com.loop8.enums.Weird")
            .getField("Companion").get(null)
        val safeValueOf = companion.javaClass.getMethod("safeValueOf", String::class.java)
        assertEquals("name_", safeValueOf.invoke(companion, "name").toString())
        assertEquals("OK", safeValueOf.invoke(companion, "OK").toString())

        // Artifact basename overwrite fails fast.
        val artifactDir = File(tempDir, "collide").apply { mkdirs() }
        File(artifactDir, "a").mkdirs()
        File(artifactDir, "b").mkdirs()
        File(artifactDir, "a/Same_node.graphql.js")
            .writeText(fragment("Same_node", "Node", scalar("id")))
        File(artifactDir, "b/Same_node.graphql.js")
            .writeText(fragment("Same_node", "Node", scalar("id")))
        val collision = assertFailsWith<RelayCompilerException> {
            RelayCompilerRunner().generateKotlinFromArtifacts(
                artifactDir, File(tempDir, "out-collide"), "com.loop8.collide",
            )
        }
        assertTrue(collision.message!!.contains("basename collision"), collision.message)

        // Schema type named RelayPossibleTypes collides with generated object.
        val possibleSchema = GraphQLSchemaParser.parse(
            """
            interface Node { id: ID! }
            type User implements Node { id: ID! }
            enum RelayPossibleTypes { A }
            type Query { node: Node }
            """.trimIndent(),
        )
        assertFailsWith<IllegalStateException> {
            KotlinCodeGenerator.generateSchemaTypes(possibleSchema, "com.loop8.possible")
        }
    }

    @Test
    fun registerHelperNameCollisionsAreUniquified() {
        // greeting on User+Post gets parent suffixes
        // (registerGreetingUserResolver), which collides with the
        // greetingUser field's helper of the same name.
        val resolverSchema = GraphQLSchemaParser.parse(
            """
            type User { greeting: String, greetingUser: String, bestFriend: Post }
            type Post { greeting: String }
            type Query { viewer: User }
            """.trimIndent(),
        ).withResolverFields(
            listOf(
                RelayResolverFieldDef("User", "greeting", GraphQLTypeRef.Named("String", false)),
                RelayResolverFieldDef("User", "greetingUser", GraphQLTypeRef.Named("String", false)),
                RelayResolverFieldDef("Post", "greeting", GraphQLTypeRef.Named("String", false)),
            ),
        )
        val resolver = { name: String ->
            """{"kind":"RelayResolver","name":"$name","alias":null,"fragment":null,"args":null,
               "resolverModule":"M.$name","path":null}"""
        }
        val code = generate(
            fragment(
                "Helpers_user", "User",
                """
                ${resolver("greeting")},${resolver("greetingUser")},
                {"kind":"LinkedField","name":"bestFriend","alias":null,"args":null,
                 "storageKey":null,"plural":false,"concreteType":"Post",
                 "selections":[${resolver("greeting")}]}
                """.trimIndent(),
            ),
            schema = resolverSchema,
        )
        val helpers = Regex("fun (register\\w+)\\(").findAll(code).map { it.groupValues[1] }.toList()
        assertEquals(3, helpers.size, code)
        assertEquals(helpers.distinct(), helpers, code)
    }

    // MEDIUM: non-null fabrication + @semanticNonNull schema-non-null.
    @Test
    fun nonNullNullThrowsInsteadOfFabricating(@TempDir tempDir: File) {
        val semanticSchema = GraphQLSchemaParser.parse(
            """
            directive @semanticNonNull(levels: [Int] = [0]) on FIELD_DEFINITION
            type User { name: String! nickname: String! @semanticNonNull age: Int! }
            type Query { viewer: User }
            """.trimIndent(),
        )
        val json = """
            {"kind":"Fragment","name":"Strict_user","type":"User","argumentDefinitions":[],
             "metadata":{"throwOnFieldError":true},
             "selections":[${scalar("name")},${scalar("nickname")},${scalar("age")}]}
        """.trimIndent()
        val code = generate(json, schema = semanticSchema)
        assertFalse(code.contains("""?: """"), code)
        assertFalse(code.contains("?: 0"), code)
        assertFalse(code.contains("?: emptyList()"), code)

        val loader = compileGenerated(tempDir, mapOf("Strict_user.kt" to code))
        val ok = parseData(
            loader, "com.loop8.Strict_user",
            mapOf("name" to "Alice", "nickname" to "Al", "age" to 3),
        )
        assertEquals("Al", prop(ok, "getNickname"))
        // Schema-non-null + @semanticNonNull: README promises a throw.
        val error = assertFailsWith<Exception> {
            parseData(
                loader, "com.loop8.Strict_user",
                mapOf("name" to "Alice", "nickname" to null, "age" to 3),
            )
        }
        assertTrue(error.cause?.message?.contains("nickname") == true, "$error")
        assertFailsWith<Exception> {
            parseData(
                loader, "com.loop8.Strict_user",
                mapOf("name" to null, "nickname" to "Al", "age" to 3),
            )
        }
    }

    // MEDIUM: parser silent defaults fail fast.
    @Test
    fun parserSilentDefaultsFailFast() {
        // Fragment type missing (was: silently Query).
        assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse(
                """{"kind":"Fragment","name":"X_frag","argumentDefinitions":[],"selections":[]}""",
            )
        }
        // RequiredField action missing (was: NONE).
        assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse(
                fragment(
                    "X_user", "User",
                    """{"kind":"RequiredField","field":${scalar("name")}}""",
                ),
            )
        }
        // CatchField to missing (was: RESULT).
        assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse(
                fragment(
                    "X_user", "User",
                    """{"kind":"CatchField","field":${scalar("name")}}""",
                ),
            )
        }
        // LinkedField plural missing (was: false).
        assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse(
                fragment(
                    "X_query", "Query",
                    """{"kind":"LinkedField","name":"viewer","alias":null,"args":null,
                       "storageKey":null,"concreteType":"User","selections":[${scalar("name")}]}""",
                ),
            )
        }
        // Request operationKind missing (was: query).
        assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse(
                """
                {"kind":"Request",
                 "params":{"name":"XQuery","id":null,"text":null,"cacheID":null,"metadata":{}},
                 "operation":{"kind":"Operation","name":"XQuery","argumentDefinitions":[],"selections":[]},
                 "fragment":{"kind":"Fragment","name":"XQuery","type":"Query",
                             "argumentDefinitions":[],"metadata":null,"selections":[]}}
                """.trimIndent(),
            )
        }
        // @alias conditional spread: explicit unsupported error, not a
        // silently fabricated ref.
        val aliased = assertFailsWith<IllegalStateException> {
            RelayArtifactParser.parse(
                fragment(
                    "X_user", "User",
                    """{"kind":"AliasedInlineFragmentSpread","name":"userRef",
                       "fragment":{"kind":"InlineFragment","type":"User","selections":[
                         {"kind":"FragmentSpread","name":"Child_user","args":null}]}}""",
                ),
            )
        }
        assertTrue(aliased.message!!.contains("@alias"), aliased.message)
    }

    // MEDIUM: plain __typename is String; conditional spread is a
    // nullable ref, never a fabricated unconditional Key.
    @Test
    fun typenameIsStringAndConditionalSpreadIsNullableRef(@TempDir tempDir: File) {
        val child = generate(fragment("Child_user", "User", scalar("name")))
        val json = fragment(
            "Card_user", "User",
            """
            ${scalar("__typename")},
            ${scalar("id")},
            {"kind":"Condition","condition":"show","passingValue":true,"selections":[
              {"kind":"FragmentSpread","name":"Child_user","args":null}
            ]}
            """.trimIndent(),
        )
        val code = generate(json)
        assertTrue(code.contains("val __typename: String,"), code)
        assertFalse(code.contains("val __typename: Any?"), code)
        assertTrue(code.contains("val Child_user_ref: Child_user_Key?"), code)
        // Parent must not itself implement the conditional child's Key.
        assertFalse(
            Regex("data class Card_user_Data\\([^)]*\\) : Child_user_Key").containsMatchIn(code),
            code,
        )

        val loader = compileGenerated(
            tempDir,
            mapOf("Child_user.kt" to child, "Card_user.kt" to code),
        )
        val absent = parseData(
            loader, "com.loop8.Card_user",
            mapOf("__typename" to "User", "id" to "u1"),
        )
        assertEquals("User", prop(absent, "get__typename"))
        assertEquals(null, prop(absent, "getChild_user_ref"))
        val present = parseData(
            loader, "com.loop8.Card_user",
            mapOf(
                "__typename" to "User", "id" to "u1", "__id" to "u1",
                "__fragments" to mapOf("Child_user" to emptyMap<String, Any?>()),
            ),
        )
        val ref = prop(present, "getChild_user_ref")!!
        assertEquals("u1", prop(ref, "get__id"))
    }

    // MEDIUM: @inline type is the common abstract type, not first spread.
    @Test
    fun inlineFragmentTypeIsCommonAbstractType(@TempDir tempDir: File) {
        val artifactDir = File(tempDir, "inline").apply { mkdirs() }
        val inlineSpread = """
            {"kind":"InlineDataFragmentSpread","name":"Inline_node","args":null,
             "argumentDefinitions":[],"selections":[${scalar("id")}]}
        """.trimIndent()
        val linked = { name: String, type: String ->
            """{"kind":"LinkedField","name":"$name","alias":null,"args":null,"storageKey":null,
               "plural":false,"concreteType":"$type","selections":[$inlineSpread]}"""
        }
        // Spread under User first, then Post: first-spread-wins would
        // type the @inline fragment as User.
        File(artifactDir, "InlineQuery.graphql.js").writeText(
            """
            {"kind":"Request",
             "params":{"name":"InlineQuery","operationKind":"query","id":null,
                       "text":"query InlineQuery { viewer { id } }","cacheID":null,"metadata":{}},
             "operation":{"kind":"Operation","name":"InlineQuery","argumentDefinitions":[],"selections":[]},
             "fragment":{"kind":"Fragment","name":"InlineQuery","type":"Query",
                         "argumentDefinitions":[],"metadata":null,
                         "selections":[${linked("viewer", "User")},
                                       {"kind":"LinkedField","name":"node","alias":null,"args":null,
                                        "storageKey":null,"plural":false,"concreteType":"Post",
                                        "selections":[$inlineSpread]}]}}
            """.trimIndent(),
        )
        File(artifactDir, "Inline_node.graphql.js")
            .writeText("""{"kind":"InlineDataFragment","name":"Inline_node"}""")
        val schemaFile = File(tempDir, "schema.graphql").apply {
            writeText(
                """
                interface Node { id: ID! }
                type User implements Node { id: ID! name: String! }
                type Post implements Node { id: ID! title: String! }
                type Query { viewer: User node: Node }
                """.trimIndent(),
            )
        }
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir, File(tempDir, "out-inline"), "com.loop8.inline",
            schemaFile = schemaFile,
        )
        val inlineCode = generated.first { it.name == "Inline_node.kt" }.readText()
        assertTrue(inlineCode.contains("""type = "Node""""), inlineCode)

        // Without a schema the common type cannot be proven: fail fast.
        assertFailsWith<RelayCompilerException> {
            RelayCompilerRunner().generateKotlinFromArtifacts(
                artifactDir, File(tempDir, "out-inline2"), "com.loop8.inline",
            )
        }
    }

    // MEDIUM: SDL extend-input default residue; docblock silent drops.
    @Test
    fun sdlExtendInputDefaultAndDocblockSilentDrops() {
        val schema = GraphQLSchemaParser.parse(
            """
            input Filter { limit: Int = 10, term: String }
            extend input Filter { limit: Int }
            type Query { ok: Boolean }
            """.trimIndent(),
        )
        assertEquals(null, schema.inputDefaults["Filter"]?.get("limit"))
        val code = KotlinCodeGenerator.generateSchemaTypes(schema, "com.loop8.sdl")
        assertTrue(code.contains("val limit: Int? = null"), code)
        assertFalse(code.contains("val limit: Int? = 10"), code)

        // Multiple @relayField in one docblock: all parsed.
        val defs = RelayResolverDocblocks.parse(
            """
            /**
             * @relayField User.greeting: String
             * @relayField User.score: Int
             * @rootFragment UserGreeting_user
             */
            function greeting() {}
            """.trimIndent(),
        )
        assertEquals(listOf("greeting", "score"), defs.map { it.fieldName })

        // Docblock-outside definition: error, not silent drop.
        assertFailsWith<IllegalStateException> {
            RelayResolverDocblocks.parse("// @relayField User.greeting: String\nfunction g() {}")
        }
        // Malformed @rootFragment.
        assertFailsWith<IllegalStateException> {
            RelayResolverDocblocks.parse(
                "/**\n * @relayField User.greeting: String\n * @rootFragment\n */\nfunction g() {}",
            )
        }
        // @weak without @relayType.
        assertFailsWith<IllegalStateException> {
            RelayResolverDocblocks.parseTypes("/**\n * @weak\n */\nfunction g() {}")
        }
        // Conflicting duplicate definitions.
        assertFailsWith<IllegalStateException> {
            GraphQLSchema().withResolverFields(
                listOf(
                    RelayResolverFieldDef("User", "greeting", GraphQLTypeRef.Named("String", false)),
                    RelayResolverFieldDef("User", "greeting", GraphQLTypeRef.Named("Int", false)),
                ),
            )
        }
    }

    // MEDIUM: explicit null is omitted from variables/input maps.
    @Test
    fun explicitNullIsOmittedFromVariables(@TempDir tempDir: File) {
        val varSchema = GraphQLSchemaParser.parse(
            """
            input Filter { limit: Int = 10, term: String }
            type Query { search(filter: Filter, term: String): String }
            """.trimIndent(),
        )
        val request = """
            {"kind":"Request",
             "params":{"name":"SearchQuery","operationKind":"query","id":null,
                       "text":"query SearchQuery(${'$'}filter: Filter, ${'$'}term: String) { search }",
                       "cacheID":null,"metadata":{}},
             "operation":{"kind":"Operation","name":"SearchQuery",
                          "argumentDefinitions":[
                            {"kind":"LocalArgument","name":"filter","defaultValue":null},
                            {"kind":"LocalArgument","name":"term","defaultValue":null}],
                          "selections":[]},
             "fragment":{"kind":"Fragment","name":"SearchQuery","type":"Query",
                         "argumentDefinitions":[],"metadata":null,"selections":[]}}
        """.trimIndent()
        val code = generate(request, schema = varSchema)
        val schemaCode = KotlinCodeGenerator.generateSchemaTypes(varSchema, "com.loop8")
        val loader = compileGenerated(
            tempDir,
            mapOf("SearchQuery.kt" to code, "RelaySchemaTypes.kt" to schemaCode),
        )
        val variablesClass = loader.loadClass("com.loop8.SearchQuery\$Variables")
        val variables = variablesClass.constructors.first { it.parameterCount == 2 }
            .newInstance(null, null)
        @Suppress("UNCHECKED_CAST")
        val wire = variablesClass.getMethod("toVariablesMap").invoke(variables) as Map<String, Any?>
        assertFalse(wire.containsKey("filter"), "$wire")
        assertFalse(wire.containsKey("term"), "$wire")

        val filterClass = loader.loadClass("com.loop8.Filter")
        val filter = filterClass.constructors.first { it.parameterCount == 2 }
            .newInstance(null, null)
        @Suppress("UNCHECKED_CAST")
        val filterWire = filterClass.getMethod("toVariablesMap").invoke(filter) as Map<String, Any?>
        assertFalse(filterWire.containsKey("limit"), "$filterWire")
        assertFalse(filterWire.containsKey("term"), "$filterWire")
    }

    // MEDIUM: @Immutable is opt-in (default off: no Compose dependency
    // forced on generated-code consumers).
    @Test
    fun composeImmutableIsOptIn(@TempDir tempDir: File) {
        val artifactDir = File(tempDir, "immutable").apply { mkdirs() }
        File(artifactDir, "Card_user.graphql.js")
            .writeText(fragment("Card_user", "User", scalar("name")))
        val outDir = File(tempDir, "out-immutable")
        val err = java.io.ByteArrayOutputStream()
        val exit = RelayCompilerCli.run(
            arrayOf(
                "--artifacts", artifactDir.absolutePath,
                "--output", outDir.absolutePath,
                "--package", "com.loop8.immutable",
                "--compose-immutable",
            ),
            out = java.io.PrintStream(java.io.ByteArrayOutputStream()),
            err = java.io.PrintStream(err),
        )
        assertEquals(0, exit, err.toString())
        val code = File(outDir, "com/loop8/immutable/Card_user.kt").readText()
        assertTrue(
            code.contains("@androidx.compose.runtime.Immutable data class Card_user_Data"),
            code,
        )
        // Default generation carries no Compose annotation.
        assertFalse(generate(fragment("Card_user", "User", scalar("name"))).contains("Immutable"))
    }

    // Real relay-compiler fixtures for the loop8 shapes.
    @Test
    fun loop8FixturesGenerateTypedCode() {
        val schema = GraphQLSchemaParser.parse(
            RelayCompilerFixtures.schemaFile.readText() + "\n" +
                RelayCompilerFixtures.clientSchemaFile.readText(),
        )
        val query = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesLoop8Query.graphql.js"),
            "com.loop8.fixtures", schema,
        )
        assertTrue(query.contains("List<List<"), query)
        assertTrue(query.contains("sealed interface"), query)
        assertTrue(query.contains("data class AsUser("), query)
        assertTrue(query.contains("val name: String?"), query)

        val user = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesLoop8User_user.graphql.js"),
            "com.loop8.fixtures", schema,
        )
        assertTrue(user.contains("val __typename: String"), user)

        val node = KotlinCodeGenerator.generate(
            RelayCompilerFixtures.parse("FixturesLoop8Node_node.graphql.js"),
            "com.loop8.fixtures", schema,
        )
        assertTrue(
            node.contains("sealed interface FixturesLoop8Node_node_Data : FixturesLoop8Child_node_Key"),
            node,
        )
    }
}
