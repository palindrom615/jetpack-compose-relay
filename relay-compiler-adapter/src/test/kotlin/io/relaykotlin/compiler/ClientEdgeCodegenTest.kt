package io.relaykotlin.compiler

import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.environment.fetchQuery
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.store.RelayResolverRegistry
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Loop6 L6-1: client edges / weak + strong Relay Resolver types
 * through the official relay-compiler 21.0.1 fixtures
 * (`FixturesClientEdges.js` + `FixturesLocalProfile.js`).
 */
class ClientEdgeCodegenTest {

    @Test
    fun parsesClientEdgeShapesFromRealArtifacts() {
        val fragment = assertIs<ParsedRelayArtifact.FragmentArtifact>(
            RelayCompilerFixtures.parse("FixturesClientEdgeUser_user.graphql.js"),
        ).fragment
        val serverEdge = fragment.selections
            .filterIsInstance<ReaderSelection.ClientEdgeToServerObject>().single()
        assertEquals("bestFriend", serverEdge.backingField.name)
        assertEquals("FixturesUserBestFriend_user", serverEdge.backingField.fragmentName)
        assertEquals("FixturesClientEdges.bestFriend", serverEdge.backingField.resolverModule)
        assertEquals(
            "ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend",
            serverEdge.operationName,
        )
        assertEquals("User", serverEdge.linkedField.concreteType)
        assertTrue(
            serverEdge.linkedField.selections
                .any { it is ReaderSelection.FragmentSpread },
        )

        val clientEdge = fragment.selections
            .filterIsInstance<ReaderSelection.ClientEdgeToClientObject>().single()
        assertEquals("profile", clientEdge.backingField.name)
        assertEquals("LocalProfile", clientEdge.concreteType)
        assertEquals("WeakModel", clientEdge.backingField.normalizationInfo?.kind)
        assertEquals(false, clientEdge.backingField.normalizationInfo?.plural)
        assertTrue(clientEdge.modelResolvers.isEmpty())
        // Nested field resolvers on the weak type: resolverDataInjector
        // reduces to the wrapped module.
        val displayName = clientEdge.linkedField.selections
            .filterIsInstance<ReaderSelection.RelayResolver>()
            .single { it.name == "displayName" }
        assertEquals("FixturesClientEdges.displayName", displayName.resolverModule)
        assertEquals(
            "LocalProfile____relay_model_instance",
            displayName.fragmentName,
        )
        val friendEdge = clientEdge.linkedField.selections
            .filterIsInstance<ReaderSelection.ClientEdgeToServerObject>().single()
        assertEquals("friend", friendEdge.backingField.name)
        assertEquals(
            "ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend",
            friendEdge.operationName,
        )

        val request = assertIs<ParsedRelayArtifact.RequestArtifact>(
            RelayCompilerFixtures.parse("FixturesClientEdgeQuery.graphql.js"),
        ).request
        // Normalization: client edges to client types wrap backing +
        // linked; the server edge is a plain RelayResolver backing field.
        val viewer = request.operation.selections
            .filterIsInstance<NormalizationSelection.LinkedField>()
            .single { it.name == "viewer" }
        assertTrue(
            viewer.selections.any {
                it is NormalizationSelection.RelayResolver && it.name == "bestFriend"
            },
        )
        val normProfile = viewer.selections
            .filterIsInstance<NormalizationSelection.ClientEdgeToClientObject>()
            .single { it.backingField.name == "profile" }
        assertTrue(normProfile.backingField.isOutputType)
        assertEquals("LocalProfile", normProfile.linkedField.concreteType)
        val normSavedFilter = request.operation.selections
            .filterIsInstance<NormalizationSelection.ClientEdgeToClientObject>()
            .single { it.backingField.name == "savedFilter" }
        // Strong type backing field: isOutputType false in real output.
        assertFalse(normSavedFilter.backingField.isOutputType)
        val normProfiles = request.operation.selections
            .filterIsInstance<NormalizationSelection.ClientEdgeToClientObject>()
            .single { it.backingField.name == "profiles" }
        assertTrue(normProfiles.linkedField.plural)
        // Operation text contains no client-edge fields.
        assertFalse(request.params.text!!.contains("bestFriend"))
        assertFalse(request.params.text!!.contains("profile"))

        // Strong type reader shape carries modelResolvers.
        val savedFilter = request.fragment.selections
            .filterIsInstance<ReaderSelection.ClientEdgeToClientObject>()
            .single { it.backingField.name == "savedFilter" }
        assertEquals("SavedFilter", savedFilter.concreteType)
        val modelResolver = savedFilter.modelResolvers.getValue("SavedFilter")
        assertEquals("__relay_model_instance", modelResolver.name)
        assertEquals("FixturesClientEdges.SavedFilter", modelResolver.resolverModule)
        assertEquals("SavedFilter__id", modelResolver.fragmentName)
    }

    @Test
    fun docblockParserExtractsClientTypes() {
        val edges = File(RelayCompilerFixtures.srcDir, "FixturesClientEdges.js").readText()
        val weak = File(RelayCompilerFixtures.srcDir, "FixturesLocalProfile.js").readText()
        val types = RelayResolverDocblocks.parseTypes(edges) +
            RelayResolverDocblocks.parseTypes(weak)
        assertEquals(
            listOf(
                RelayResolverTypeDef("SavedFilter", weak = false),
                RelayResolverTypeDef("LocalProfile", weak = true),
            ),
            types,
        )
        val defs = RelayResolverDocblocks.parse(edges)
        assertTrue(defs.any { it.parentType == "User" && it.fieldName == "bestFriend" })
        assertTrue(defs.any { it.parentType == "LocalProfile" && it.fieldName == "friend" })
        assertTrue(defs.any { it.parentType == "Query" && it.fieldName == "profiles" })
    }

    @Test
    fun generatedCodeIsTypedCompilesAndExecutesClientEdges(@TempDir tempDir: File) {
        val srcDir = File(tempDir, "src").apply { mkdirs() }
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = RelayCompilerFixtures.generatedDir,
            outputDir = srcDir,
            packageName = "com.fixtures.edges",
            schemaFile = RelayCompilerFixtures.schemaFile,
            clientSchemaFiles = listOf(RelayCompilerFixtures.clientSchemaFile),
            resolverSourceFiles = listOf(RelayCompilerFixtures.srcDir),
        )
        val byName = generated.associateBy { it.name }
        val user = byName.getValue("FixturesClientEdgeUser_user.kt").readText()
        // Selection-limited typed data for client-edge sub-selections.
        assertTrue(user.contains("val bestFriend:"), user)
        assertTrue(user.contains("val profile:"), user)
        assertTrue(user.contains("val displayName: String?"), user)
        assertTrue(user.contains("val score: Int?"), user)
        assertTrue(
            user.contains("ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend.request"),
            user,
        )
        assertTrue(user.contains("fun registerBestFriendResolver("), user)
        assertTrue(user.contains("fun registerProfileResolver("), user)
        assertTrue(user.contains("fun registerDisplayNameResolver("), user)
        val query = byName.getValue("FixturesClientEdgeQuery.kt").readText()
        assertTrue(query.contains("fun registerSavedFilterModelResolver("), query)
        assertTrue(query.contains("fun registerSavedFilterResolver("), query)
        assertTrue(query.contains("fun registerProfilesResolver("), query)
        assertTrue(query.contains("val profiles:"), query)

        // Loop7: ResolverData model classes are limited to fields this
        // artifact selects on the model type (plus id for strong/server
        // edge targets), not all docblock/schema fields.
        fun resolverDataBody(code: String, className: String): String {
            val start = code.indexOf("data class $className(")
            assertTrue(start >= 0, "missing $className in:\n$code")
            val rest = code.substring(start)
            val end = rest.indexOf("\n}\n").let { if (it < 0) rest.length else it }
            return rest.substring(0, end)
        }
        // Query selects profiles { displayName score }: no friend.
        val queryProfile = resolverDataBody(
            query, "FixturesClientEdgeQuery_LocalProfile_ResolverData",
        )
        assertTrue(queryProfile.contains("val displayName:"), queryProfile)
        assertTrue(queryProfile.contains("val score:"), queryProfile)
        assertFalse(queryProfile.contains("val friend:"), queryProfile)
        // Strong SavedFilter: id + selected label/owner.
        val queryFilter = resolverDataBody(
            query, "FixturesClientEdgeQuery_SavedFilter_ResolverData",
        )
        assertTrue(queryFilter.contains("val id:"), queryFilter)
        assertTrue(queryFilter.contains("val label:"), queryFilter)
        assertTrue(queryFilter.contains("val owner:"), queryFilter)
        // Server-edge target User (savedFilter.owner): {id} reference
        // only — sub-selection fields are store data, not model fields.
        val queryUser = resolverDataBody(query, "FixturesClientEdgeQuery_User_ResolverData")
        assertTrue(queryUser.contains("val id:"), queryUser)
        assertFalse(queryUser.contains("val name:"), queryUser)
        assertFalse(queryUser.contains("val bio:"), queryUser)
        // Fragment selects profile { displayName score friend { id name } }
        // and bestFriend { ...FixturesClientEdgeFriend_user }.
        val fragmentProfile = resolverDataBody(
            user, "FixturesClientEdgeUser_user_LocalProfile_ResolverData",
        )
        assertTrue(fragmentProfile.contains("val displayName:"), fragmentProfile)
        assertTrue(fragmentProfile.contains("val score:"), fragmentProfile)
        assertTrue(fragmentProfile.contains("val friend:"), fragmentProfile)
        val fragmentUser = resolverDataBody(
            user, "FixturesClientEdgeUser_user_User_ResolverData",
        )
        assertTrue(fragmentUser.contains("val id:"), fragmentUser)
        assertFalse(fragmentUser.contains("val name:"), fragmentUser)
        assertFalse(fragmentUser.contains("val bio:"), fragmentUser)
        assertFalse(fragmentUser.contains("val posts:"), fragmentUser)

        val args = K2JVMCompiler().createArguments().apply {
            destination = classesDir.absolutePath
            classpath = System.getProperty("java.class.path")
            freeArgs = generated.map { it.absolutePath }
            noStdlib = true
            jvmTarget = "21"
        }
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
        assertEquals(
            ExitCode.OK,
            K2JVMCompiler().exec(collector, Services.EMPTY, args),
            "Generated client-edge Kotlin must compile:\n" + messages.joinToString("\n"),
        )

        // Execute the generated query end to end: weak profile, strong
        // savedFilter (+ owner server edge to the already-fetched
        // viewer), plural weak profiles; then the fragment's server
        // edges via fetchMissingClientEdges.
        val loader = URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)
        fun generatedObject(name: String): Any =
            loader.loadClass("com.fixtures.edges.$name").getField("INSTANCE").get(null)
        val queryObj = generatedObject("FixturesClientEdgeQuery")
        val request = queryObj.javaClass.getMethod("getRequest").invoke(queryObj)
            as ConcreteRequest

        val registry = RelayResolverRegistry()
        registry.register("User", "bestFriend") { _, _ -> mapOf("id" to "u2") }
        registry.register("User", "profile") { dep, _ ->
            mapOf(
                "displayName" to dep?.get("name"),
                "score" to 7,
                "friend" to mapOf("id" to "u2"),
            )
        }
        registry.register("LocalProfile", "displayName") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("displayName")
        }
        registry.register("LocalProfile", "score") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("score")
        }
        registry.register("LocalProfile", "friend") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("friend")
        }
        registry.register("Query", "savedFilter") { _, _ -> mapOf("id" to "f1") }
        registry.register("SavedFilter", "__relay_model_instance") { dep, _ ->
            mapOf("id" to dep?.get("id"), "label" to "Filter ${dep?.get("id")}")
        }
        registry.register("SavedFilter", "label") { dep, _ ->
            (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("label")
        }
        registry.register("SavedFilter", "owner") { _, _ -> mapOf("id" to "u1") }
        registry.register("Query", "profiles") { _, _ ->
            listOf(
                mapOf("displayName" to "P1", "score" to 1),
                null,
                mapOf("displayName" to "P2", "score" to 2),
            )
        }

        val fetches = mutableListOf<String>()
        val environment = RelayEnvironment(
            network = Network.create(fetchFn = { params, variables ->
                fetches.add(params.name)
                when (params.name) {
                    "FixturesClientEdgeQuery" -> GraphQLResponse(
                        data = mapOf(
                            "viewer" to mapOf("id" to "u1", "name" to "Ada"),
                        ),
                    )
                    else -> GraphQLResponse(
                        data = mapOf(
                            "node" to mapOf(
                                "__typename" to "User",
                                "id" to variables["id"],
                                "name" to if (variables["id"] == "u1") "Ada" else "Bob",
                            ),
                        ),
                    )
                }
            }),
            store = RelayStore(relayResolvers = registry),
        )
        val relayQuery = object : RelayQuery<Map<String, Any?>> {
            override val request: ConcreteRequest = request
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }
        val data = runBlocking { fetchQuery(environment, relayQuery) }
        @Suppress("UNCHECKED_CAST")
        val savedFilter = data["savedFilter"] as Map<String, Any?>
        assertEquals("Filter f1", savedFilter["label"])
        @Suppress("UNCHECKED_CAST")
        val owner = savedFilter["owner"] as Map<String, Any?>
        assertEquals("Ada", owner["name"])
        @Suppress("UNCHECKED_CAST")
        val profiles = data["profiles"] as List<Map<String, Any?>?>
        assertEquals(2, profiles.size)
        assertEquals("P1", profiles[0]?.get("displayName"))
        assertEquals("P2", profiles[1]?.get("displayName"))

        // Fragment-level server edges (bestFriend + profile.friend).
        val fragmentObj = generatedObject("FixturesClientEdgeUser_user")
        val fragment = fragmentObj.javaClass.getMethod("getFragment").invoke(fragmentObj)
            as ReaderFragment
        val selector = SingularReaderSelector("u1", fragment)
        val missing = environment.store.lookup(selector)
        assertTrue(missing.isMissingData)
        assertEquals(2, missing.missingClientEdges.size)
        val completed = runBlocking { environment.fetchMissingClientEdges(selector) }
        assertFalse(completed.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val bestFriend = completed.data?.get("bestFriend") as Map<String, Any?>
        // bestFriend selects only a fragment spread: snapshot carries
        // the fragment ref, fields read through the fragment.
        assertEquals("u2", bestFriend["__id"])
        assertTrue(bestFriend.containsKey("__fragments"))
        @Suppress("UNCHECKED_CAST")
        val profile = completed.data?.get("profile") as Map<String, Any?>
        assertEquals("Ada", profile["displayName"])
        assertEquals(7, profile["score"])
        @Suppress("UNCHECKED_CAST")
        val friend = profile["friend"] as Map<String, Any?>
        assertEquals("Bob", friend["name"])
        assertTrue(
            fetches.contains("ClientEdgeQuery_FixturesClientEdgeUser_user_bestFriend"),
            fetches.toString(),
        )
        assertTrue(
            fetches.contains("ClientEdgeQuery_FixturesClientEdgeUser_user_profile__friend"),
            fetches.toString(),
        )
    }
}
