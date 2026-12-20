package io.relaykotlin.compiler

import io.relaykotlin.runtime.environment.PaginationController
import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.DefaultFragmentRef
import io.relaykotlin.runtime.query.PaginationMetadata
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayPaginationFragment
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.store.ROOT_ID
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.kotlin.cli.common.ExitCode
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end proof of official relay-compiler reuse:
 *
 * schema + documents --(official relay-compiler 21.0.1, committed artifacts;
 * provenance proven by RelayCompilerRunnerTest)--> adapter parse -->
 * generated Kotlin compiles with K2JVMCompiler --> runtime executes
 * query / pagination / declarative mutations against a fake network and the
 * normalized store + reader produce the expected data.
 */
class OfficialCompilerEndToEndTest {

    private fun request(name: String): ConcreteRequest =
        assertIs<ParsedRelayArtifact.RequestArtifact>(RelayCompilerFixtures.parse(name)).request

    private fun fragment(name: String): ParsedRelayArtifact.FragmentArtifact =
        assertIs<ParsedRelayArtifact.FragmentArtifact>(RelayCompilerFixtures.parse(name))

    @Test
    fun generatedKotlinFromAllRealArtifactsCompiles(@TempDir tempDir: File) {
        val srcDir = File(tempDir, "src").apply { mkdirs() }
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val generated = RelayCompilerRunner().generateKotlinFromArtifacts(
            artifactDir = RelayCompilerFixtures.generatedDir,
            outputDir = srcDir,
            packageName = "com.fixtures.generated",
            schemaFile = RelayCompilerFixtures.schemaFile,
        )
        // 40 compiler artifacts (incl. loop6 L6-1 client-edge and
        // L6-4 semantic-nullability artifacts) + RelaySchemaTypes
        // (enums/inputs/possible types)
        assertEquals(41, generated.size, generated.map { it.name }.toString())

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
                severity: org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity,
                message: String,
                location: org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation?,
            ) {
                if (severity.isError) messages.add("${location?.path}:${location?.line} $message")
            }
        }
        assertEquals(
            ExitCode.OK,
            K2JVMCompiler().exec(collector, Services.EMPTY, args),
            "Kotlin generated from real relay-compiler artifacts must compile:\n" +
                messages.joinToString("\n"),
        )

        val loader = URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)

        // Generated query object carries the compiler's cacheID.
        val queryObj = loader.loadClass("com.fixtures.generated.FixturesQuery")
            .getField("INSTANCE").get(null)
        val generatedRequest = queryObj.javaClass.getMethod("getRequest").invoke(queryObj)
            as ConcreteRequest
        assertEquals(request("FixturesQuery.graphql.js").params.cacheID, generatedRequest.params.cacheID)
        assertEquals("FixturesQuery", generatedRequest.params.name)

        // Generated @live/@client_polling queries carry directive metadata
        // (loop5 L5-3): polling interval from compiler metadata, plain
        // @live recovered from the operation text.
        val pollingObj = loader.loadClass("com.fixtures.generated.FixturesPollingQuery")
            .getField("INSTANCE").get(null)
        val pollingRequest = pollingObj.javaClass.getMethod("getRequest").invoke(pollingObj)
            as ConcreteRequest
        assertEquals(5_000L, pollingRequest.params.metadata?.live?.pollingIntervalMs)
        val liveObj = loader.loadClass("com.fixtures.generated.FixturesLiveQuery")
            .getField("INSTANCE").get(null)
        val liveRequest = liveObj.javaClass.getMethod("getRequest").invoke(liveObj)
            as ConcreteRequest
        assertTrue(liveRequest.params.metadata?.live != null)
        assertEquals(null, liveRequest.params.metadata?.live?.pollingIntervalMs)

        // Generated pagination fragment carries recovered connection metadata.
        val feedObj = loader.loadClass("com.fixtures.generated.FixturesFeed_query")
            .getField("INSTANCE").get(null)
        val metadata = feedObj.javaClass.getMethod("getPaginationMetadata").invoke(feedObj)
            as PaginationMetadata
        assertEquals("FixturesFeed_feed", metadata.connectionKey)
        assertEquals(listOf("feed"), metadata.connectionPath)

        // Generated typed parseData works on reader-shaped raw data.
        val postCardObj = loader.loadClass("com.fixtures.generated.FixturesPostCard_post")
            .getField("INSTANCE").get(null)
        val parsed = postCardObj.javaClass.getMethod("parseData", Map::class.java).invoke(
            postCardObj,
            mapOf(
                "id" to "p1",
                "title" to "First",
                "status" to "PUBLISHED",
                "createdAt" to "2026-12-19T00:00:00Z",
                "tags" to listOf("relay"),
                "author" to mapOf("id" to "u0", "name" to "Viewer"),
            ),
        )
        assertTrue(parsed.toString().contains("title=First"), parsed.toString())
        assertTrue(parsed.toString().contains("status=PUBLISHED"), parsed.toString())
    }

    @Test
    fun runtimeExecutesQueryPaginationAndDeclarativeMutations() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, Any?>>>()
        val network = Network.create(fetchFn = { params, variables ->
            calls.add(params.name to variables)
            when (params.name) {
                "FixturesFeedQuery" -> GraphQLResponse(
                    data = mapOf(
                        "feed" to mapOf(
                            "edges" to listOf(
                                edge("p1", "First", "c1"),
                                edge("p2", "Second", "c2"),
                            ),
                            "pageInfo" to mapOf("hasNextPage" to true, "endCursor" to "c2"),
                        ),
                    ),
                )
                "FixturesFeedPaginationQuery" -> GraphQLResponse(
                    data = mapOf(
                        "feed" to mapOf(
                            "edges" to listOf(edge("p3", "Third", "c3")),
                            "pageInfo" to mapOf("hasNextPage" to false, "endCursor" to "c3"),
                        ),
                    ),
                )
                "FixturesCreatePostMutation" -> GraphQLResponse(
                    data = mapOf(
                        "createPost" to mapOf(
                            "postEdge" to edge("p4", "Fourth", "c4"),
                            "post" to mapOf("id" to "p4", "title" to "Fourth"),
                            "clientMutationId" to "cm1",
                        ),
                    ),
                )
                "FixturesDeletePostMutation" -> GraphQLResponse(
                    data = mapOf(
                        "deletePost" to mapOf(
                            "deletedPostId" to "p1",
                            "clientMutationId" to "cm2",
                        ),
                    ),
                )
                else -> error("Unexpected operation ${params.name}")
            }
        })
        val env = RelayEnvironment(network = network)

        // --- Query + connection normalization + reader ---
        env.execute(request("FixturesFeedQuery.graphql.js"), mapOf("count" to 2, "cursor" to null))
        val feedFragment = fragment("FixturesFeed_query.graphql.js")
        assertEquals(listOf("First", "Second"), feedTitles(env, feedFragment.fragment))
        assertTrue(
            env.store.getRecordSourceSnapshot().get("client:root:__FixturesFeed_feed_connection") != null,
            "client connection record must use the real relay handle storage key",
        )

        // --- Pagination via the compiler-generated refetch query ---
        val paginationFragment = object :
            RelayPaginationFragment<DefaultFragmentRef<Map<String, Any?>>, Map<String, Any?>> {
            override val fragment: ReaderFragment = feedFragment.fragment
            override val refetchQuery: RelayQuery<*> = object : RelayQuery<Map<String, Any?>> {
                override val request: ConcreteRequest =
                    request("FixturesFeedPaginationQuery.graphql.js")
                override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
            }
            override val paginationMetadata: PaginationMetadata =
                assertNotNull(feedFragment.refetchMetadata?.pagination)
            override fun parseData(raw: Map<String, Any?>): Map<String, Any?> = raw
        }
        val controller = PaginationController(
            environment = env,
            scope = CoroutineScope(Dispatchers.Default),
            fragment = paginationFragment,
            fragmentRef = DefaultFragmentRef(
                ROOT_ID,
                mapOf("FixturesFeed_query" to mapOf("count" to 2)),
            ),
        )
        assertTrue(controller.state().hasNext)
        assertEquals("c2", controller.state().endCursor)
        val loadDone = CompletableDeferred<Throwable?>()
        controller.loadNext(
            1,
            io.relaykotlin.runtime.environment.LoadMoreOptions { error -> loadDone.complete(error) },
        )
        assertEquals(null, withTimeout(10_000) { loadDone.await() })
        val paginationCall = calls.first { it.first == "FixturesFeedPaginationQuery" }
        assertEquals(1, paginationCall.second["count"])
        assertEquals("c2", paginationCall.second["cursor"])
        assertEquals(listOf("First", "Second", "Third"), feedTitles(env, feedFragment.fragment))
        assertFalse(controller.state().hasNext)
        controller.dispose()

        // --- Declarative @appendEdge mutation ---
        env.execute(
            request("FixturesCreatePostMutation.graphql.js"),
            mapOf(
                "input" to mapOf("title" to "Fourth", "clientMutationId" to "cm1"),
                "connections" to listOf("client:root:__FixturesFeed_feed_connection"),
            ),
        )
        assertEquals(
            listOf("First", "Second", "Third", "Fourth"),
            feedTitles(env, feedFragment.fragment),
        )

        // --- Declarative @deleteRecord mutation ---
        env.execute(
            request("FixturesDeletePostMutation.graphql.js"),
            mapOf("input" to mapOf("id" to "p1", "clientMutationId" to "cm2")),
        )
        val postCard = fragment("FixturesPostCard_post.graphql.js").fragment
        val deletedSnapshot = env.store.lookup(SingularReaderSelector("p1", postCard))
        assertTrue(
            env.store.getRecordSourceSnapshot().isDeleted("p1"),
            "p1 must be deleted by @deleteRecord",
        )
        assertEquals(null, deletedSnapshot.data)
    }

    @Test
    fun runtimeExecutesInterfaceUnionConditionAndMaskingQuery() = runBlocking {
        val network = Network.create(fetchFn = { params, _ ->
            assertEquals("FixturesQuery", params.name)
            GraphQLResponse(
                data = mapOf(
                    "viewer" to mapOf(
                        "id" to "u0",
                        "name" to "Viewer",
                        "bio" to "hello",
                        "avatarUrl" to "https://example.com/a128.png",
                    ),
                    "node" to mapOf(
                        "__typename" to "User",
                        "id" to "u1",
                        "name" to "Node User",
                        "bio" to "node bio",
                        "__isActor" to "User",
                    ),
                    "search" to listOf(
                        mapOf("__typename" to "User", "id" to "u2", "name" to "Search User"),
                        mapOf("__typename" to "Post", "id" to "p9", "title" to "Search Post"),
                    ),
                    "featuredPosts" to listOf(
                        mapOf("id" to "p10", "title" to "Featured"),
                    ),
                    "post" to mapOf(
                        "id" to "p11",
                        "title" to "Card Post",
                        "status" to "DRAFT",
                        "createdAt" to null,
                        "tags" to emptyList<String>(),
                        "author" to mapOf("id" to "u0", "name" to "Viewer"),
                    ),
                ),
            )
        })
        val env = RelayEnvironment(network = network)
        val variables = mapOf("userId" to "u1", "showBio" to true, "searchText" to "x")
        val query = request("FixturesQuery.graphql.js")
        env.execute(query, variables)

        val snapshot = env.store.lookup(SingularReaderSelector(ROOT_ID, query.fragment, variables))
        assertFalse(snapshot.isMissingData)
        val data = assertNotNull(snapshot.data)

        // Data masking: viewer exposes id + fragment ref, not user-card fields.
        @Suppress("UNCHECKED_CAST")
        val viewer = data["viewer"] as Map<String, Any?>
        assertEquals("u0", viewer["id"])
        assertFalse(viewer.containsKey("name"), "parent must not see FixturesUserCard_user fields")
        assertTrue(viewer.containsKey("__fragments"))

        // Interface inline fragments + @skip(if: true) removes bio.
        @Suppress("UNCHECKED_CAST")
        val node = data["node"] as Map<String, Any?>
        assertEquals("Node User", node["name"])
        assertFalse(node.containsKey("bio"), "@skip(if: \$showBio=true) must hide bio")

        // Union inline fragments match by __typename.
        @Suppress("UNCHECKED_CAST")
        val search = data["search"] as List<Map<String, Any?>>
        assertEquals("Search User", search[0]["name"])
        assertEquals("Search Post", search[1]["title"])

        // Unmask the user card: @required name, @include bio, avatarUrl(size: 128).
        val userCard = fragment("FixturesUserCard_user.graphql.js").fragment
        val cardSnapshot = env.store.lookup(
            SingularReaderSelector(
                "u0",
                userCard,
                mapOf("showBio" to true, "avatarSize" to 128),
            ),
        )
        assertFalse(cardSnapshot.isMissingData)
        assertEquals("Viewer", cardSnapshot.data?.get("name"))
        assertEquals("hello", cardSnapshot.data?.get("bio"))
        assertEquals("https://example.com/a128.png", cardSnapshot.data?.get("avatarUrl"))
    }

    private fun edge(id: String, title: String, cursor: String): Map<String, Any?> =
        mapOf(
            "node" to buildMap<String, Any?> {
                put("__typename", "Post")
                put("id", id)
                put("title", title)
                put("status", "PUBLISHED")
                // FixturesPostCard_post fields selected under feed edges.
                put("createdAt", null)
                put("tags", emptyList<String>())
                put("author", null)
            },
            "cursor" to cursor,
        )

    private fun feedTitles(env: RelayEnvironment, feedFragment: ReaderFragment): List<String?> {
        val snapshot = env.store.lookup(
            SingularReaderSelector(ROOT_ID, feedFragment, mapOf("count" to 2)),
        )
        assertFalse(
            snapshot.isMissingData,
            "feed fragment data must be present; data=${snapshot.data}\n${env.store.dumpDebugString()}",
        )
        @Suppress("UNCHECKED_CAST")
        val feed = snapshot.data?.get("feed") as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val edges = feed["edges"] as List<Map<String, Any?>>
        return edges.map { edge ->
            @Suppress("UNCHECKED_CAST")
            (edge["node"] as Map<String, Any?>)["title"] as String?
        }
    }
}
