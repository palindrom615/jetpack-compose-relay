package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.ResolverNormalizationInfo
import io.relaykotlin.runtime.query.RequestParameters
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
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
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Typed Relay Resolver object returns (loop3 L3-4, loop4 L4-3):
 * per-artifact namespaced ResolverData classes, recursive nested
 * object/list typing and `parseData` conversion, interface/union and
 * required-argument field handling. Generated code is compiled with
 * kotlinc ([K2JVMCompiler], same harness as [CodegenHardeningTest]) and
 * exercised reflectively.
 */
class TypedResolverReturnTest {

    private fun compileGenerated(tempDir: File, sources: Map<String, String>): URLClassLoader {
        val srcDir = File(tempDir, "src").apply { mkdirs() }
        val files = sources.map { (name, code) -> File(srcDir, name).apply { writeText(code) } }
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
            "Generated ResolverData Kotlin must compile:\n" + messages.joinToString("\n"),
        )
        return URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)
    }

    private fun prop(obj: Any, name: String): Any? =
        obj.javaClass.getMethod("get" + name.replaceFirstChar { it.uppercase() }).invoke(obj)

    private fun parseData(loader: ClassLoader, objectClass: String, raw: Map<String, Any?>): Any {
        val obj = loader.loadClass(objectClass).getField("INSTANCE").get(null)
        return obj.javaClass.getMethod("parseData", Map::class.java).invoke(obj, raw)
    }

    private fun fragmentArtifact(
        name: String,
        type: String,
        selections: List<ReaderSelection>,
    ): ParsedRelayArtifact = ParsedRelayArtifact.FragmentArtifact(
        ReaderFragment(name = name, type = type, selections = selections),
    )

    private fun resolver(name: String): ReaderSelection =
        ReaderSelection.RelayResolver(name = name, resolverModule = "Resolvers.$name")

    @Test
    fun generatesTypedResolverObjectReturnClassAndRegistrationHelper() {
        val schema = GraphQLSchemaParser.parse(
            """
            type Query {
                user(id: ID!): User
            }
            type Badge {
                label: String!
                level: Int!
                note: String
            }
            type User {
                id: ID!
                name: String!
                badge: Badge
                badges: [Badge!]!
            }
            """.trimIndent(),
        )

        val request = ConcreteRequest(
            params = RequestParameters(
                name = "UserBadgeQuery",
                operationKind = OperationKind.QUERY,
                text = "query UserBadgeQuery { user(id: \"1\") { id } }",
            ),
            operation = NormalizationOperation(name = "UserBadgeQuery", selections = emptyList()),
            fragment = ReaderFragment(
                name = "UserBadgeQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        concreteType = "User",
                        selections = listOf(
                            ReaderSelection.ScalarField(name = "id"),
                            ReaderSelection.RelayResolver(
                                name = "badge",
                                resolverModule = "UserBadgeResolver.badge",
                            ),
                            ReaderSelection.RelayResolver(
                                name = "badges",
                                resolverModule = "UserBadgeResolver.badges",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val code = KotlinCodeGenerator.generate(ParsedRelayArtifact.RequestArtifact(request), "com.example.generated", schema)

        // Generated typed data class instead of Any?, namespaced per
        // artifact (loop4 L4-3) so same-package artifacts cannot clash.
        assertTrue(code.contains("data class UserBadgeQuery_Badge_ResolverData("), code)
        assertFalse(code.contains("data class Badge_ResolverData("), code)
        assertTrue(code.contains("val label: String,"), code)
        assertTrue(code.contains("val level: Int,"), code)
        assertTrue(code.contains("val note: String? = null,"), code)
        assertTrue(code.contains("fun fromMap(raw: Map<String, Any?>): UserBadgeQuery_Badge_ResolverData"), code)

        // Data properties use generated type, not Any?
        assertTrue(code.contains("val badge: UserBadgeQuery_Badge_ResolverData?"), code)
        assertTrue(code.contains("val badges: List<UserBadgeQuery_Badge_ResolverData>"), code)
        assertFalse(code.contains("val badge: Any?"), code)

        // Registration helpers resolve to the same namespaced class.
        assertTrue(code.contains("resolver: (dep: Map<String, Any?>?, args: Map<String, Any?>) -> UserBadgeQuery_Badge_ResolverData?"), code)
        assertTrue(code.contains("resolver: (dep: Map<String, Any?>?, args: Map<String, Any?>) -> List<UserBadgeQuery_Badge_ResolverData>"), code)
    }

    @Test
    fun twoFragmentsSamePackageSameResolverTypeCompileTogether(@TempDir tempDir: File) {
        val schema = GraphQLSchemaParser.parse(
            """
            type Query { user: User }
            type Owner { name: String! }
            type Badge { label: String! owner: Owner }
            type User { id: ID! badge: Badge }
            """.trimIndent(),
        )
        fun fragment(name: String) = KotlinCodeGenerator.generate(
            fragmentArtifact(
                name,
                "User",
                listOf(ReaderSelection.ScalarField(name = "id"), resolver("badge")),
            ),
            "com.example.generated",
            schema,
        )
        val alpha = fragment("Alpha_user")
        val beta = fragment("Beta_user")

        // Distinct namespaced classes (incl. transitive nested Owner);
        // no shared top-level Badge_ResolverData to redeclare.
        assertTrue(alpha.contains("data class Alpha_user_Badge_ResolverData("), alpha)
        assertTrue(alpha.contains("data class Alpha_user_Owner_ResolverData("), alpha)
        assertTrue(alpha.contains("val owner: Alpha_user_Owner_ResolverData? = null"), alpha)
        assertTrue(alpha.contains("-> Alpha_user_Badge_ResolverData?"), alpha)
        assertTrue(beta.contains("data class Beta_user_Badge_ResolverData("), beta)
        assertFalse(alpha.contains("Beta_user_Badge_ResolverData"), alpha)
        assertFalse(alpha.contains("data class Badge_ResolverData("), alpha)
        assertFalse(beta.contains("data class Badge_ResolverData("), beta)

        val loader = compileGenerated(
            tempDir,
            mapOf("Alpha_user.kt" to alpha, "Beta_user.kt" to beta),
        )
        val raw = mapOf(
            "id" to "u1",
            "badge" to mapOf("label" to "gold", "owner" to mapOf("name" to "Ada")),
        )
        for (fragmentName in listOf("Alpha_user", "Beta_user")) {
            val parsed = parseData(loader, "com.example.generated.$fragmentName", raw)
            val badge = prop(parsed, "badge")!!
            assertEquals(
                "com.example.generated.${fragmentName}_Badge_ResolverData",
                badge.javaClass.name,
            )
            assertEquals("gold", prop(badge, "label"))
            assertEquals("Ada", prop(prop(badge, "owner")!!, "name"))
        }
    }

    @Test
    fun nestedListResolverParseDataSingleListNestedAndNulls(@TempDir tempDir: File) {
        val schema = GraphQLSchemaParser.parse(
            """
            type Query { user: User }
            type Badge { label: String! level: Int }
            type User {
                id: ID!
                badge: Badge
                badges: [Badge!]!
                maybeBadges: [Badge]
                badgeGrid: [[Badge]]
                badgeGridNN: [[Badge!]!]!
            }
            """.trimIndent(),
        )
        val code = KotlinCodeGenerator.generate(
            fragmentArtifact(
                "Grid_user",
                "User",
                listOf(
                    ReaderSelection.ScalarField(name = "id"),
                    resolver("badge"),
                    resolver("badges"),
                    resolver("maybeBadges"),
                    resolver("badgeGrid"),
                    resolver("badgeGridNN"),
                ),
            ),
            "com.example.generated",
            schema,
        )
        assertTrue(code.contains("val badge: Grid_user_Badge_ResolverData?"), code)
        assertTrue(code.contains("val badges: List<Grid_user_Badge_ResolverData>"), code)
        assertTrue(code.contains("val maybeBadges: List<Grid_user_Badge_ResolverData?>?"), code)
        assertTrue(code.contains("val badgeGrid: List<List<Grid_user_Badge_ResolverData?>?>?"), code)
        assertTrue(code.contains("val badgeGridNN: List<List<Grid_user_Badge_ResolverData>>"), code)
        assertTrue(code.contains("-> List<List<Grid_user_Badge_ResolverData>>"), code)

        val loader = compileGenerated(tempDir, mapOf("Grid_user.kt" to code))
        fun badgeMap(label: String) = mapOf("label" to label, "level" to 3)

        // Map conversion at every nesting level, null elements preserved.
        val parsed = parseData(
            loader,
            "com.example.generated.Grid_user",
            mapOf(
                "id" to "u1",
                "badge" to badgeMap("single"),
                "badges" to listOf(badgeMap("a"), badgeMap("b")),
                "maybeBadges" to listOf(badgeMap("c"), null),
                "badgeGrid" to listOf(listOf(badgeMap("d"), null), null, emptyList<Any>()),
                "badgeGridNN" to listOf(listOf(badgeMap("e"))),
            ),
        )
        assertEquals("single", prop(prop(parsed, "badge")!!, "label"))
        assertEquals(
            listOf("a", "b"),
            (prop(parsed, "badges") as List<*>).map { prop(it!!, "label") },
        )
        assertEquals(
            listOf("c", null),
            (prop(parsed, "maybeBadges") as List<*>).map { it?.let { b -> prop(b, "label") } },
        )
        val grid = prop(parsed, "badgeGrid") as List<*>
        assertEquals(
            listOf("d", null),
            (grid[0] as List<*>).map { it?.let { b -> prop(b, "label") } },
        )
        assertEquals(null, grid[1])
        assertEquals(emptyList<Any>(), grid[2])
        val gridNN = prop(parsed, "badgeGridNN") as List<*>
        assertEquals("e", prop((gridNN[0] as List<*>)[0]!!, "label"))

        // Typed instances pass through unchanged, even nested.
        val badgeClass = loader.loadClass("com.example.generated.Grid_user_Badge_ResolverData")
        val instance = badgeClass.constructors.first { it.parameterCount == 2 }
            .newInstance("typed", 7)
        val typed = parseData(
            loader,
            "com.example.generated.Grid_user",
            mapOf(
                "id" to "u1",
                "badge" to instance,
                "badges" to listOf(instance),
                "maybeBadges" to null,
                "badgeGrid" to listOf(listOf(instance)),
                "badgeGridNN" to listOf(listOf(instance)),
            ),
        )
        assertSame(instance, prop(typed, "badge"))
        assertSame(instance, (prop(typed, "badges") as List<*>)[0])
        assertSame(instance, ((prop(typed, "badgeGrid") as List<*>)[0] as List<*>)[0])
        assertEquals(null, prop(typed, "maybeBadges"))

        // Null/missing outer values: nullable stays null; a null
        // non-null list is an error, not a fabricated emptyList()
        // (loop8).
        val nulls = parseData(
            loader,
            "com.example.generated.Grid_user",
            mapOf(
                "id" to "u1", "badge" to null, "maybeBadges" to null, "badgeGrid" to null,
                "badges" to emptyList<Any>(), "badgeGridNN" to emptyList<Any>(),
            ),
        )
        assertEquals(null, prop(nulls, "badge"))
        assertEquals(null, prop(nulls, "maybeBadges"))
        assertEquals(null, prop(nulls, "badgeGrid"))
        assertEquals(emptyList<Any>(), prop(nulls, "badges"))
        assertEquals(emptyList<Any>(), prop(nulls, "badgeGridNN"))
        assertFailsWith<InvocationTargetException> {
            parseData(
                loader,
                "com.example.generated.Grid_user",
                mapOf("id" to "u1", "badge" to null, "maybeBadges" to null, "badgeGrid" to null),
            )
        }

        // Null in a non-null element position is an error, at any depth.
        assertFailsWith<InvocationTargetException> {
            parseData(
                loader,
                "com.example.generated.Grid_user",
                mapOf(
                    "id" to "u1",
                    "badges" to listOf(null),
                    "badgeGridNN" to emptyList<Any>(),
                ),
            )
        }
        assertFailsWith<InvocationTargetException> {
            parseData(
                loader,
                "com.example.generated.Grid_user",
                mapOf(
                    "id" to "u1",
                    "badges" to emptyList<Any>(),
                    "badgeGridNN" to listOf(listOf(null)),
                ),
            )
        }
    }

    @Test
    fun nestedRecursiveInterfaceUnionAndRequiredArgumentFields(@TempDir tempDir: File) {
        val schema = GraphQLSchemaParser.parse(
            """
            type Query { user: User }
            interface Node { id: ID! }
            type Owner { name: String! }
            type Badge {
                label(locale: String!): String!
                title: String!
                owner: Owner
                history: [Badge!]!
                parent: Badge
            }
            type User implements Node {
                id: ID!
                name: String!
                badge: Badge
                node: Node
                search: SearchResult
            }
            union SearchResult = User | Owner
            """.trimIndent(),
        )
        // Required-argument field is recorded by the schema parser.
        assertEquals(setOf("label"), schema.fieldsWithRequiredArguments["Badge"])

        val code = KotlinCodeGenerator.generate(
            fragmentArtifact(
                "Node_user",
                "User",
                listOf(
                    ReaderSelection.ScalarField(name = "id"),
                    resolver("badge"),
                    resolver("node"),
                    resolver("search"),
                ),
            ),
            "com.example.generated",
            schema,
        )

        // Nested objects typed recursively; recursive type references
        // itself; required-argument field excluded.
        assertTrue(code.contains("data class Node_user_Badge_ResolverData("), code)
        assertTrue(code.contains("val owner: Node_user_Owner_ResolverData? = null"), code)
        assertTrue(code.contains("val history: List<Node_user_Badge_ResolverData> = emptyList()"), code)
        assertTrue(code.contains("val parent: Node_user_Badge_ResolverData? = null"), code)
        assertFalse(code.contains("val label"), code)

        // Interface: __typename + common fields only (no concrete `name`).
        val nodeClass = code.substringAfter("data class Node_user_Node_ResolverData(")
            .substringBefore("data class")
        assertTrue(nodeClass.contains("val __typename: String? = null"), nodeClass)
        assertTrue(nodeClass.contains("val id: String"), nodeClass)
        assertFalse(nodeClass.contains("val name"), nodeClass)

        // Union: __typename + raw map retained.
        val unionClass = code.substringAfter("data class Node_user_SearchResult_ResolverData(")
            .substringBefore("data class")
        assertTrue(unionClass.contains("val __typename: String? = null"), unionClass)
        assertTrue(unionClass.contains("val raw: Map<String, Any?> = emptyMap()"), unionClass)

        val loader = compileGenerated(tempDir, mapOf("Node_user.kt" to code))
        val parsed = parseData(
            loader,
            "com.example.generated.Node_user",
            mapOf(
                "id" to "u1",
                "badge" to mapOf(
                    "title" to "gold",
                    "owner" to mapOf("name" to "Ada"),
                    "history" to listOf(
                        mapOf("title" to "silver", "owner" to null, "history" to emptyList<Any>(), "parent" to null),
                    ),
                    "parent" to mapOf(
                        "title" to "root",
                        "owner" to null,
                        "history" to emptyList<Any>(),
                        "parent" to null,
                    ),
                ),
                "node" to mapOf("__typename" to "User", "id" to "u1", "name" to "ignored-extra"),
                "search" to mapOf("__typename" to "Owner", "name" to "Ada"),
            ),
        )
        val badge = prop(parsed, "badge")!!
        assertEquals("gold", prop(badge, "title"))
        assertEquals("Ada", prop(prop(badge, "owner")!!, "name"))
        val history = prop(badge, "history") as List<*>
        assertEquals("silver", prop(history[0]!!, "title"))
        assertEquals(null, prop(history[0]!!, "owner"))
        assertEquals("root", prop(prop(badge, "parent")!!, "title"))

        val node = prop(parsed, "node")!!
        assertEquals("User", prop(node, "__typename"))
        assertEquals("u1", prop(node, "id"))

        val search = prop(parsed, "search")!!
        assertEquals("Owner", prop(search, "__typename"))
        @Suppress("UNCHECKED_CAST")
        assertEquals("Ada", (prop(search, "raw") as Map<String, Any?>)["name"])
    }

    /**
     * Loop7: client-edge ResolverData model classes expose only the
     * fields this artifact selects on the model type (weak: selected
     * docblock fields; strong: id + selected), and fragment spreads
     * inside an edge sub-selection resolve through fragmentDefinitions
     * (unresolvable spread falls back to all fields).
     */
    @Test
    fun clientEdgeResolverDataLimitedToSelectedFields() {
        val schema = GraphQLSchemaParser.parse(
            """
            type Query { viewer: User }
            type User { id: ID! name: String! profile: LocalProfile saved: SavedFilter }
            type LocalProfile { displayName: String score: Int secret: String }
            type SavedFilter { id: ID! label: String internalNote: String }
            """.trimIndent(),
        )
        fun modelField(name: String, type: String) = ReaderSelection.RelayResolver(
            name = name,
            fragmentName = "${type}____relay_model_instance",
            resolverModule = "Resolvers.$name",
        )
        fun weakProfileEdge(subSelections: List<ReaderSelection>) =
            ReaderSelection.ClientEdgeToClientObject(
                backingField = ReaderSelection.RelayResolver(
                    name = "profile",
                    fragmentName = "Edge_user",
                    resolverModule = "Resolvers.profile",
                    normalizationInfo = ResolverNormalizationInfo(
                        kind = "WeakModel", concreteType = "LocalProfile",
                    ),
                ),
                linkedField = ReaderSelection.LinkedField(
                    name = "profile",
                    concreteType = "LocalProfile",
                    selections = subSelections,
                ),
                concreteType = "LocalProfile",
            )
        fun fragmentWith(profileEdge: ReaderSelection) = fragmentArtifact(
            "Edge_user",
            "User",
            listOf(
                ReaderSelection.ScalarField(name = "id"),
                profileEdge,
                ReaderSelection.ClientEdgeToClientObject(
                    backingField = ReaderSelection.RelayResolver(
                        name = "saved",
                        fragmentName = "Edge_user",
                        resolverModule = "Resolvers.saved",
                    ),
                    linkedField = ReaderSelection.LinkedField(
                        name = "saved",
                        concreteType = "SavedFilter",
                        selections = listOf(modelField("label", "SavedFilter")),
                    ),
                    concreteType = "SavedFilter",
                    modelResolvers = mapOf(
                        "SavedFilter" to ReaderSelection.RelayResolver(
                            name = "__relay_model_instance",
                            fragmentName = "SavedFilter__id",
                            resolverModule = "Resolvers.SavedFilter",
                        ),
                    ),
                ),
            ),
        )
        fun body(code: String, className: String): String {
            val start = code.indexOf("data class $className(")
            assertTrue(start >= 0, "missing $className in:\n$code")
            val rest = code.substring(start)
            val end = rest.indexOf("\n}\n").let { if (it < 0) rest.length else it }
            return rest.substring(0, end)
        }

        val code = KotlinCodeGenerator.generate(
            fragmentWith(weakProfileEdge(listOf(modelField("displayName", "LocalProfile")))),
            "com.example.generated",
            schema,
        )
        val profile = body(code, "Edge_user_LocalProfile_ResolverData")
        assertTrue(profile.contains("val displayName:"), profile)
        assertFalse(profile.contains("val score:"), profile)
        assertFalse(profile.contains("val secret:"), profile)
        val saved = body(code, "Edge_user_SavedFilter_ResolverData")
        assertTrue(saved.contains("val id:"), saved)
        assertTrue(saved.contains("val label:"), saved)
        assertFalse(saved.contains("val internalNote:"), saved)
        // Compile+execute of selection-limited generated code is
        // covered against the real relay-compiler fixtures in
        // ClientEdgeCodegenTest (whole artifact set); this hand-built
        // fragment references model-instance fragment objects that
        // only exist in a generated set.

        // Spread inside the edge sub-selection, resolved via
        // fragmentDefinitions: only the spread's fields.
        val spreadEdge = weakProfileEdge(
            listOf(ReaderSelection.FragmentSpread(name = "ProfileBits")),
        )
        val resolved = KotlinCodeGenerator.generate(
            fragmentWith(spreadEdge),
            "com.example.generated",
            schema,
            fragmentDefinitions = mapOf(
                "ProfileBits" to ReaderFragment(
                    name = "ProfileBits",
                    type = "LocalProfile",
                    selections = listOf(modelField("score", "LocalProfile")),
                ),
            ),
        )
        val resolvedProfile = body(resolved, "Edge_user_LocalProfile_ResolverData")
        assertTrue(resolvedProfile.contains("val score:"), resolvedProfile)
        assertFalse(resolvedProfile.contains("val displayName:"), resolvedProfile)
        assertFalse(resolvedProfile.contains("val secret:"), resolvedProfile)

        // Same spread without definitions: cannot prove the selected
        // set, falls back to all docblock/schema fields.
        val unresolved = KotlinCodeGenerator.generate(
            fragmentWith(spreadEdge),
            "com.example.generated",
            schema,
        )
        val unresolvedProfile = body(unresolved, "Edge_user_LocalProfile_ResolverData")
        assertTrue(unresolvedProfile.contains("val displayName:"), unresolvedProfile)
        assertTrue(unresolvedProfile.contains("val score:"), unresolvedProfile)
        assertTrue(unresolvedProfile.contains("val secret:"), unresolvedProfile)
    }
}
