package io.github.palindrom615.relay.runtime

import com.sun.net.httpserver.HttpServer
import io.github.palindrom615.relay.runtime.environment.PaginationController
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.JdkHttpTransport
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.ParsedFragmentArtifact
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Execution-level tests ported from the deleted
 * relay-compiler-adapter suite (`OfficialCompilerEndToEndTest`,
 * `RelayEndToEndIntegrationTest`, loop9): fork-compiler `nodeJson`
 * fixture artifacts (see `src/jvmTest/resources/node-json`) parsed
 * by [RelayArtifactJson] and executed against the normalized store
 * — query + connection normalization, pagination via the
 * compiler-generated refetch query, declarative
 * `@appendEdge`/`@deleteRecord` mutations, interface/union inline
 * fragments with data masking, and a live local HTTP GraphQL
 * server round-trip. Generated-Kotlin compilation of the full
 * fixture corpus is covered by the preflight generated-corpus
 * compile step instead of an in-test K2JVMCompiler run.
 */
class ForkArtifactsExecutionTest {

    private fun request(name: String): ConcreteRequest =
        RelayArtifactJson.parseRequest(NodeJsonFixtures.nodeJson(name))

    private fun fragment(name: String): ParsedFragmentArtifact =
        RelayArtifactJson.parseFragmentArtifact(NodeJsonFixtures.nodeJson(name))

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
        env.execute(request("FixturesFeedQuery"), mapOf("count" to 2, "cursor" to null))
        val feedFragment = fragment("FixturesFeed_query")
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
                    request("FixturesFeedPaginationQuery")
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
            io.github.palindrom615.relay.runtime.environment.LoadMoreOptions { error -> loadDone.complete(error) },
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
            request("FixturesCreatePostMutation"),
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
            request("FixturesDeletePostMutation"),
            mapOf("input" to mapOf("id" to "p1", "clientMutationId" to "cm2")),
        )
        val postCard = fragment("FixturesPostCard_post").fragment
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
        val query = request("FixturesQuery")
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
        val userCard = fragment("FixturesUserCard_user").fragment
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

/**
 * Live local HTTP GraphQL server round-trip (ported from
 * `RelayEndToEndIntegrationTest`, loop9): fork nodeJson request ->
 * HttpGraphQLNetwork + JdkHttpTransport -> RelayEnvironment ->
 * normalized store, data masking, fragment unmasking, and
 * subscription reactivity. Socket test: excluded from the
 * preflight harness like the other socket suites, runs in CI.
 */
class ForkArtifactsHttpExecutionTest {

    @Test
    fun httpEndToEndThroughStoreWithMasking() = runBlocking {
        val query = RelayArtifactJson.parseRequest(
            NodeJsonFixtures.nodeJson("FixturesQuery"),
        )
        val userCard = RelayArtifactJson.parseFragment(
            NodeJsonFixtures.nodeJson("FixturesUserCard_user"),
        )
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/graphql") { exchange ->
            val payload = """
                {
                  "data": {
                    "viewer": {
                      "id": "u0",
                      "name": "Viewer",
                      "bio": "hello",
                      "avatarUrl": "https://example.com/a128.png"
                    },
                    "node": null,
                    "search": [],
                    "featuredPosts": [],
                    "post": null
                  }
                }
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val env = RelayEnvironment(
                network = HttpGraphQLNetwork.create(
                    url = "http://127.0.0.1:${server.address.port}/graphql",
                    transport = JdkHttpTransport(),
                ),
            )
            val variables = mapOf("userId" to "u1", "showBio" to true, "searchText" to "x")
            env.execute(query, variables)

            // Parent read enforces data masking.
            val rootSnap = env.store.lookup(
                SingularReaderSelector(ROOT_ID, query.fragment, variables),
            )
            assertFalse(rootSnap.isMissingData)
            @Suppress("UNCHECKED_CAST")
            val viewer = rootSnap.data?.get("viewer") as Map<String, Any?>
            assertEquals("u0", viewer["id"])
            assertNull(viewer["name"], "parent must NOT see FixturesUserCard_user fields")
            assertEquals("u0", viewer["__id"])

            // Unmask child fragment & verify reactivity.
            val childSnap = env.store.lookup(
                SingularReaderSelector(
                    "u0",
                    userCard,
                    mapOf("showBio" to true, "avatarSize" to 128),
                ),
            )
            assertEquals("Viewer", childSnap.data?.get("name"))
            assertEquals("hello", childSnap.data?.get("bio"))

            var updatedName: String? = null
            val sub = env.store.subscribe(childSnap) { next ->
                updatedName = next.data?.get("name") as? String
            }
            env.commitUpdate { proxy ->
                proxy.get("u0")?.setValue("Updated Viewer", "name")
            }
            assertEquals("Updated Viewer", updatedName)
            sub.dispose()
        } finally {
            server.stop(0)
        }
    }
}
