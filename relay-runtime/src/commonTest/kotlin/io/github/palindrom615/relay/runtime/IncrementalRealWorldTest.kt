package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop5 L5-6: incremental `@defer`/`@stream` real-world support.
 * Both envelope generations (advertised `deferSpec=20220824`
 * label/path entries and the newer pending/completed id/subPath
 * entries), AST-based deep merge (alias/argument fields, list
 * paths), and consumption from the standard `execute` path with
 * progressive store publishes. Server payloads are hand-built
 * Apollo-style fixtures; operation ASTs mirror relay-compiler
 * Defer/Stream selections.
 */
@OptIn(RelayInternalApi::class)
class IncrementalRealWorldTest {

    // viewer(id: $id) aliased as `me`, deferred bio/profile, streamed
    // posts(first: 2) aliased as `feed`, scalar list `tags`.
    private val meQuery = ConcreteRequest(
        params = RequestParameters(
            "MeQuery", OperationKind.QUERY,
            text = "query MeQuery(\$id: ID!) { me: viewer(id: \$id) { id name " +
                "...MeBio @defer(label: \"MeBio_defer\") " +
                "feed: posts(first: 2) @stream(label: \"MePosts_stream\") { id } tags } }",
        ),
        operation = NormalizationOperation(
            name = "MeQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "viewer",
                    alias = "me",
                    args = listOf(NormalizationArgument.Variable("id", "id")),
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                        NormalizationSelection.Defer(
                            label = "MeBio_defer",
                            selections = listOf(
                                NormalizationSelection.ScalarField("bio"),
                                NormalizationSelection.LinkedField(
                                    name = "profile",
                                    concreteType = "Profile",
                                    selections = listOf(
                                        NormalizationSelection.ScalarField("headline"),
                                        NormalizationSelection.LinkedField(
                                            name = "avatar",
                                            concreteType = "Image",
                                            selections = listOf(
                                                NormalizationSelection.ScalarField("url"),
                                            ),
                                        ),
                                        NormalizationSelection.LinkedField(
                                            name = "friends",
                                            plural = true,
                                            concreteType = "User",
                                            selections = listOf(
                                                NormalizationSelection.ScalarField("id"),
                                                NormalizationSelection.ScalarField("name"),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        NormalizationSelection.Stream(
                            label = "MePosts_stream",
                            selections = listOf(
                                NormalizationSelection.LinkedField(
                                    name = "posts",
                                    alias = "feed",
                                    args = listOf(NormalizationArgument.Literal("first", 2)),
                                    plural = true,
                                    concreteType = "Post",
                                    selections = listOf(
                                        NormalizationSelection.ScalarField("id"),
                                        NormalizationSelection.ScalarField("title"),
                                        NormalizationSelection.LinkedField(
                                            name = "author",
                                            concreteType = "User",
                                            selections = listOf(
                                                NormalizationSelection.ScalarField("id"),
                                                NormalizationSelection.ScalarField("name"),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        NormalizationSelection.ScalarField("tags"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment(
            name = "MeQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "viewer",
                    alias = "me",
                    args = listOf(ReaderArgument.Variable("id", "id")),
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("name"),
                        ReaderSelection.ScalarField("bio"),
                        ReaderSelection.LinkedField(
                            name = "profile",
                            selections = listOf(
                                ReaderSelection.ScalarField("headline"),
                                ReaderSelection.LinkedField(
                                    name = "avatar",
                                    selections = listOf(ReaderSelection.ScalarField("url")),
                                ),
                                ReaderSelection.LinkedField(
                                    name = "friends",
                                    plural = true,
                                    selections = listOf(
                                        ReaderSelection.ScalarField("id"),
                                        ReaderSelection.ScalarField("name"),
                                    ),
                                ),
                            ),
                        ),
                        ReaderSelection.LinkedField(
                            name = "posts",
                            alias = "feed",
                            args = listOf(ReaderArgument.Literal("first", 2)),
                            plural = true,
                            selections = listOf(
                                ReaderSelection.ScalarField("id"),
                                ReaderSelection.ScalarField("title"),
                                ReaderSelection.LinkedField(
                                    name = "author",
                                    selections = listOf(
                                        ReaderSelection.ScalarField("id"),
                                        ReaderSelection.ScalarField("name"),
                                    ),
                                ),
                            ),
                        ),
                        ReaderSelection.ScalarField("tags"),
                    ),
                ),
            ),
        ),
    )

    private val vars = mapOf("id" to "u1")

    private fun env(
        network: Network,
        // Pinned THROW for throw assertions; env default is DELIVER (L6-10).
        policy: GraphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        cache: QueryResponseCache? = null,
    ) = RelayEnvironment(
        network = network,
        store = RelayStore(),
        normalizationDispatcher = Dispatchers.Unconfined,
        graphQLErrorPolicy = policy,
        queryResponseCache = cache,
    )

    @Suppress("UNCHECKED_CAST")
    private fun me(env: RelayEnvironment): Map<String, Any?> {
        val snapshot = env.store.lookup(
            SingularReaderSelector(ROOT_ID, meQuery.fragment, vars),
        )
        return snapshot.data?.get("me") as Map<String, Any?>
    }

    private val initialChunk = GraphQLResponse(
        data = mapOf(
            "me" to mapOf(
                "id" to "u1",
                "name" to "Alice",
                "tags" to listOf("a"),
                "feed" to listOf(
                    mapOf(
                        "id" to "p1", "title" to "One",
                        "author" to mapOf("id" to "u1", "name" to "Alice"),
                    ),
                ),
            ),
        ),
        hasNext = true,
    )

    private val bioChunk = GraphQLResponse(
        incremental = listOf(
            IncrementalPayload(
                label = "MeBio_defer",
                path = listOf("me"),
                data = mapOf(
                    "bio" to "Deferred bio",
                    "profile" to mapOf(
                        "headline" to "Builder",
                        "avatar" to mapOf("url" to "https://example.com/a.png"),
                        "friends" to listOf(
                            mapOf("id" to "u2", "name" to "Bob"),
                            mapOf("id" to "u3", "name" to "Carol"),
                        ),
                    ),
                ),
            ),
        ),
        hasNext = true,
    )

    private val postsChunk = GraphQLResponse(
        incremental = listOf(
            IncrementalPayload(
                label = "MePosts_stream",
                path = listOf("me", "feed"),
                items = listOf(
                    mapOf(
                        "id" to "p2", "title" to "Two",
                        "author" to mapOf("id" to "u2", "name" to "Bob"),
                    ),
                    mapOf("id" to "p3", "title" to "Three", "author" to null),
                ),
            ),
        ),
        hasNext = false,
    )

    @Test
    fun executeConsumesDeferAndStreamWithAliasArgsAndDeepMerge() = runTest {
        var fetchCalls = 0
        val network = Network.create(
            fetchFn = { _, _ -> fetchCalls++; GraphQLResponse() },
            streamFetchFn = { _, _ -> flowOf(initialChunk, bioChunk, postsChunk) },
        )
        val env = env(network)
        val response = env.execute(meQuery, vars)

        assertEquals(0, fetchCalls, "defer/stream query must use the stream function")
        val me = me(env)
        assertEquals("Alice", me["name"])
        assertEquals("Deferred bio", me["bio"])
        @Suppress("UNCHECKED_CAST")
        val profile = me["profile"] as Map<String, Any?>
        assertEquals("Builder", profile["headline"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "https://example.com/a.png",
            (profile["avatar"] as Map<String, Any?>)["url"],
        )
        @Suppress("UNCHECKED_CAST")
        val friends = profile["friends"] as List<Map<String, Any?>>
        assertEquals(listOf("Bob", "Carol"), friends.map { it["name"] })
        @Suppress("UNCHECKED_CAST")
        val feed = me["feed"] as List<Map<String, Any?>>
        assertEquals(listOf("One", "Two", "Three"), feed.map { it["title"] })
        @Suppress("UNCHECKED_CAST")
        assertEquals("Bob", (feed[1]["author"] as Map<String, Any?>)["name"])
        assertNull(feed[2]["author"])

        // Merged final response: complete data, no continuation.
        assertEquals(false, response.hasNext)
        @Suppress("UNCHECKED_CAST")
        val mergedMe = response.data?.get("me") as Map<String, Any?>
        assertEquals("Deferred bio", mergedMe["bio"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            listOf("One", "Two", "Three"),
            (mergedMe["feed"] as List<Map<String, Any?>>).map { it["title"] },
        )
    }

    @Test
    fun executePublishesProgressivelyBeforeStreamCompletes() = runTest {
        val gate = CompletableDeferred<Unit>()
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flow {
                    emit(initialChunk)
                    gate.await()
                    emit(bioChunk)
                    emit(postsChunk)
                }
            },
        )
        val env = env(network)
        val deferred = async { env.execute(meQuery, vars) }
        runCurrent()

        // First chunk is in the store while the stream is still open.
        assertEquals("Alice", me(env)["name"])
        assertNull(me(env)["bio"])

        gate.complete(Unit)
        deferred.await()
        assertEquals("Deferred bio", me(env)["bio"])
    }

    @Test
    fun apolloMultipart20220824ThroughHttpNetworkAndExecute() = runTest {
        val body = buildString {
            append("---\r\nContent-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: 118\r\n\r\n")
            append(
                """{"data":{"me":{"id":"u1","name":"Alice","tags":["a"],""" +
                    """"feed":[{"id":"p1","title":"One","author":{"id":"u1","name":"Alice"}}]}},"hasNext":true}""",
            )
            append("\r\n---\r\nContent-Type: application/json; charset=utf-8\r\n\r\n")
            append(
                """{"incremental":[{"label":"MeBio_defer","path":["me"],""" +
                    """"data":{"bio":"Apollo bio","profile":{"headline":"H",""" +
                    """"avatar":{"url":"u"},"friends":[]}}}],"hasNext":true}""",
            )
            append("\r\n---\r\nContent-Type: application/json; charset=utf-8\r\n\r\n")
            append(
                """{"incremental":[{"label":"MePosts_stream","path":["me","feed"],""" +
                    """"items":[{"id":"p2","title":"Two","author":null}]}],"hasNext":false}""",
            )
            append("\r\n-----\r\n")
        }
        val requests = mutableListOf<HttpRequestData>()
        val transport = object : HttpTransport {
            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: String,
            ): String = execute(HttpRequestData("POST", url, headers, body = body)).body

            override suspend fun execute(request: HttpRequestData): HttpResponseData {
                requests.add(request)
                return HttpResponseData(
                    200,
                    mapOf(
                        "Content-Type" to listOf(
                            "multipart/mixed; boundary=\"-\"; deferSpec=20220824",
                        ),
                    ),
                    body,
                )
            }
        }
        val env = env(
            HttpGraphQLNetwork.create(
                url = "https://example.com/graphql",
                transport = transport,
                incrementalMultipart = true,
            ),
        )
        env.execute(meQuery, vars)

        assertEquals(
            "multipart/mixed; deferSpec=20220824, application/json",
            requests.single().headers["Accept"],
        )
        assertEquals("Apollo bio", me(env)["bio"])
        @Suppress("UNCHECKED_CAST")
        val feed = me(env)["feed"] as List<Map<String, Any?>>
        assertEquals(listOf("One", "Two"), feed.map { it["title"] })
    }

    @Test
    fun newerPendingCompletedEnvelopeThroughExecuteAndExecuteIncremental() = runTest {
        val chunks = listOf(
            """{"data":{"me":{"id":"u1","name":"Alice","tags":["a"],""" +
                """"feed":[{"id":"p1","title":"One","author":null}]}},""" +
                """"pending":[{"id":"0","path":["me"],"label":"MeBio_defer"},""" +
                """{"id":"1","path":["me","feed"],"label":"MePosts_stream"}],""" +
                """"hasNext":true}""",
            """{"incremental":[{"id":"0","data":{"bio":"Newer bio",""" +
                """"profile":{"headline":"H","avatar":{"url":"u"},"friends":[]}}}],""" +
                """"completed":[{"id":"0"}],"hasNext":true}""",
            """{"incremental":[{"id":"1","items":[{"id":"p2","title":"Two","author":null}]}],""" +
                """"completed":[{"id":"1"}],"hasNext":false}""",
        )
        fun network() = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(*chunks.map { GraphQLJsonCodec.decodeResponse(it) }.toTypedArray())
            },
        )

        val env = env(network())
        val response = env.execute(meQuery, vars)
        assertEquals("Newer bio", me(env)["bio"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            listOf("One", "Two"),
            (me(env)["feed"] as List<Map<String, Any?>>).map { it["title"] },
        )
        assertEquals(listOf("0", "1"), response.pending?.map { it.id })
        assertEquals(listOf("0", "1"), response.completed?.map { it.id })
        assertEquals(listOf("0", "1"), response.incremental?.map { it.id })

        // executeIncremental exposes the same chunks and merges identically.
        val env2 = env(network())
        val emitted = env2.executeIncremental(meQuery, vars).toList()
        assertEquals(3, emitted.size)
        assertEquals("MeBio_defer", emitted[0].pending?.first()?.label)
        assertEquals("Newer bio", me(env2)["bio"])
    }

    @Test
    fun pendingSubPathResolvesRelativeToAnnouncement() = runTest {
        val chunks = listOf(
            GraphQLResponse(
                data = mapOf(
                    "me" to mapOf(
                        "id" to "u1", "name" to "Alice", "tags" to emptyList<String>(),
                        "feed" to emptyList<Any?>(),
                        "profile" to mapOf(
                            "headline" to "Old", "avatar" to null,
                            "friends" to emptyList<Any?>(),
                        ),
                    ),
                ),
                pending = listOf(
                    io.github.palindrom615.relay.runtime.network.IncrementalPending(
                        id = "0", path = listOf("me"), label = "MeBio_defer",
                    ),
                ),
                hasNext = true,
            ),
            GraphQLResponse(
                incremental = listOf(
                    IncrementalPayload(
                        id = "0",
                        subPath = listOf("profile"),
                        data = mapOf("headline" to "SubPath headline"),
                    ),
                ),
                completed = listOf(
                    io.github.palindrom615.relay.runtime.network.IncrementalCompleted(id = "0"),
                ),
                hasNext = false,
            ),
        )
        val env = env(
            Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                streamFetchFn = { _, _ -> flowOf(*chunks.toTypedArray()) },
            ),
        )
        env.execute(meQuery, vars)
        @Suppress("UNCHECKED_CAST")
        val profile = me(env)["profile"] as Map<String, Any?>
        assertEquals("SubPath headline", profile["headline"])
    }

    @Test
    fun listTraversedPathsMergeIntoCorrectItems() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters("UsersQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UsersQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "users",
                        plural = true,
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                            NormalizationSelection.Defer(
                                label = "UserBio_defer",
                                selections = listOf(NormalizationSelection.ScalarField("bio")),
                            ),
                            NormalizationSelection.LinkedField(
                                name = "posts",
                                plural = true,
                                concreteType = "Post",
                                selections = listOf(
                                    NormalizationSelection.ScalarField("id"),
                                    NormalizationSelection.ScalarField("title"),
                                    NormalizationSelection.Defer(
                                        label = "PostSummary_defer",
                                        selections = listOf(
                                            NormalizationSelection.ScalarField("summary"),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "UsersQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "users",
                        plural = true,
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("name"),
                            ReaderSelection.ScalarField("bio"),
                            ReaderSelection.LinkedField(
                                name = "posts",
                                plural = true,
                                selections = listOf(
                                    ReaderSelection.ScalarField("id"),
                                    ReaderSelection.ScalarField("title"),
                                    ReaderSelection.ScalarField("summary"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf(
                            "users" to listOf(
                                mapOf(
                                    "id" to "u1", "name" to "Alice",
                                    "posts" to listOf(
                                        mapOf("id" to "p1", "title" to "One"),
                                        mapOf("id" to "p2", "title" to "Two"),
                                    ),
                                ),
                                mapOf(
                                    "id" to "u2", "name" to "Bob",
                                    "posts" to emptyList<Any?>(),
                                ),
                            ),
                        ),
                        hasNext = true,
                    ),
                    GraphQLResponse(
                        incremental = listOf(
                            IncrementalPayload(
                                label = "UserBio_defer",
                                path = listOf("users", 1),
                                data = mapOf("bio" to "Bob bio"),
                            ),
                            IncrementalPayload(
                                label = "PostSummary_defer",
                                path = listOf("users", 0, "posts", 1),
                                data = mapOf("summary" to "Second summary"),
                            ),
                        ),
                        hasNext = false,
                    ),
                )
            },
        )
        val env = env(network)
        env.execute(request)
        val snapshot = env.store.lookup(SingularReaderSelector(ROOT_ID, request.fragment))
        @Suppress("UNCHECKED_CAST")
        val users = snapshot.data?.get("users") as List<Map<String, Any?>>
        assertNull(users[0]["bio"])
        assertEquals("Bob bio", users[1]["bio"])
        @Suppress("UNCHECKED_CAST")
        val posts = users[0]["posts"] as List<Map<String, Any?>>
        assertNull(posts[0]["summary"])
        assertEquals("Second summary", posts[1]["summary"])
    }

    @Test
    fun streamScalarItemsAppend() = runTest {
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    initialChunk,
                    GraphQLJsonCodec.decodeResponse(
                        """{"incremental":[{"label":"MeTags_stream",""" +
                            """"path":["me","tags"],"items":["b","c",null]}],""" +
                            """"hasNext":false}""",
                    ),
                )
            },
        )
        val env = env(network)
        val response = env.execute(meQuery, vars)
        assertEquals(listOf("a", "b", "c", null), me(env)["tags"])
        assertEquals(listOf("b", "c", null), response.incremental?.single()?.itemValues)
        assertEquals(listOf(null, null, null), response.incremental?.single()?.items)
    }

    @Test
    fun completedErrorsFollowThrowAndDeliverPolicies() = runTest {
        fun chunks() = flowOf(
            GraphQLResponse(
                data = mapOf(
                    "me" to mapOf(
                        "id" to "u1", "name" to "Alice", "bio" to null,
                        "tags" to emptyList<String>(), "feed" to emptyList<Any?>(),
                    ),
                ),
                pending = listOf(
                    io.github.palindrom615.relay.runtime.network.IncrementalPending(
                        id = "0", path = listOf("me"), label = "MeBio_defer",
                    ),
                ),
                hasNext = true,
            ),
            GraphQLResponse(
                completed = listOf(
                    io.github.palindrom615.relay.runtime.network.IncrementalCompleted(
                        id = "0",
                        errors = listOf(
                            GraphQLError("bio failed", path = listOf("me", "bio")),
                        ),
                    ),
                ),
                hasNext = false,
            ),
        )
        fun network() = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ -> chunks() },
        )

        // DELIVER: partial data + delivered errors, __errors stored.
        val deliverEnv = env(network(), GraphQLErrorPolicy.DELIVER)
        val response = deliverEnv.execute(meQuery, vars)
        assertEquals("Alice", me(deliverEnv)["name"])
        assertEquals(listOf("bio failed"), response.errors?.map { it.message })
        assertTrue(deliverEnv.exportStoreSnapshot().contains("__errors"))

        // THROW: partial data published, then the error surfaces.
        val throwEnv = env(network(), GraphQLErrorPolicy.THROW)
        val ex = assertFailsWith<GraphQLResponseException> {
            throwEnv.execute(meQuery, vars)
        }
        assertEquals(listOf("bio failed"), ex.errors.map { it.message })
        assertEquals("Alice", me(throwEnv)["name"])
    }

    @Test
    fun incrementalDataNullWithErrorsDeliversUnderDeliver() = runTest {
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    initialChunk,
                    GraphQLJsonCodec.decodeResponse(
                        """{"incremental":[{"label":"MeBio_defer","path":["me"],""" +
                            """"data":null,"errors":[{"message":"bio down",""" +
                            """"path":["me","bio"]}]}],"hasNext":false}""",
                    ),
                )
            },
        )
        val env = env(network, GraphQLErrorPolicy.DELIVER)
        val response = env.execute(meQuery, vars)
        assertEquals("Alice", me(env)["name"])
        assertEquals(listOf("bio down"), response.errors?.map { it.message })
    }

    @Test
    fun singleFetchResponseIncrementalEntriesAreApplied() = runTest {
        // No stream function configured: the single response's
        // incremental entries still merge instead of being dropped.
        val network = Network.create(
            fetchFn = { _, _ ->
                GraphQLResponse(
                    data = initialChunk.data,
                    incremental = bioChunk.incremental,
                    hasNext = false,
                )
            },
        )
        val env = env(network)
        val response = env.execute(meQuery, vars)
        assertEquals("Deferred bio", me(env)["bio"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "Deferred bio",
            (response.data?.get("me") as Map<String, Any?>)["bio"],
        )
    }

    @Test
    fun ordinaryQueryKeepsSingleFetchPath() = runTest {
        var streamCalls = 0
        val plain = ConcreteRequest(
            params = RequestParameters("PlainQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "PlainQuery",
                selections = listOf(NormalizationSelection.ScalarField("greeting")),
            ),
            fragment = ReaderFragment(
                "PlainQuery", "Query",
                selections = listOf(ReaderSelection.ScalarField("greeting")),
            ),
        )
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse(data = mapOf("greeting" to "hi")) },
            streamFetchFn = { _, _ -> streamCalls++; flowOf(GraphQLResponse()) },
        )
        val env = env(network)
        assertEquals("hi", env.execute(plain).data?.get("greeting"))
        assertEquals(0, streamCalls)
    }

    @Test
    fun queryResponseCacheStoresMergedResponseWithoutDoubleAppend() = runTest {
        var streamCalls = 0
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                streamCalls++
                flowOf(initialChunk, bioChunk, postsChunk)
            },
        )
        val env = env(network, cache = QueryResponseCache())
        env.execute(meQuery, vars)
        env.execute(meQuery, vars)
        assertEquals(1, streamCalls)
        @Suppress("UNCHECKED_CAST")
        val feed = me(env)["feed"] as List<Map<String, Any?>>
        assertEquals(listOf("One", "Two", "Three"), feed.map { it["title"] })
        assertEquals("Deferred bio", me(env)["bio"])
    }

    @Test
    fun parsersAcceptBothEnvelopeGenerations() {
        val text = """{"data":{"me":{"id":"u1"}},""" +
            """"pending":[{"id":0,"path":["me"],"label":"MeBio_defer"}],""" +
            """"incremental":[{"id":0,"subPath":["profile"],"data":{"headline":"H"}},""" +
            """{"label":"Tags_stream","path":["me","tags"],"items":["x",2]}],""" +
            """"completed":[{"id":0,"errors":[{"message":"late","path":["me","bio"]}]}],""" +
            """"hasNext":false}"""

        // Raw-text envelope scan.
        val raw = GraphQLJsonCodec.decodeResponse(text)
        assertEquals("0", raw.pending?.single()?.id)
        assertEquals(listOf("me"), raw.pending?.single()?.path)
        assertEquals("0", raw.incremental?.first()?.id)
        assertEquals(listOf("profile"), raw.incremental?.first()?.subPath)
        assertEquals(listOf("x", 2), raw.incremental?.get(1)?.itemValues)
        assertEquals("late", raw.completed?.single()?.errors?.single()?.message)

        // Tree decoder agrees.
        val tree = GraphQLJsonCodec.decodeResponse(
            Json.parseToJsonElement(text).jsonObject,
        )
        assertEquals(raw.pending, tree.pending)
        assertEquals(raw.completed, tree.completed)
        assertEquals(raw.incremental, tree.incremental)
    }
}
