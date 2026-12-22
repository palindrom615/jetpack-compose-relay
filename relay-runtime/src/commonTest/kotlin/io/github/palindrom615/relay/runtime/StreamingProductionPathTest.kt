package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.GraphQLHttpException
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.GraphQLWsSubscriptionClient
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.network.WebSocketConnector
import io.github.palindrom615.relay.runtime.network.WebSocketSession
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop4 L4-2: streaming JSON normalization wired into the production
 * execution path. Raw response text from the built-in HTTP / multipart /
 * batch / graphql-ws paths is carried as [GraphQLResponse.rawJson] (no
 * JSON tree at decode time) and streamed into records by
 * `RelayEnvironment`; error policy, incremental delivery, handlers,
 * optimistic updates, and subscription payloads behave exactly as on
 * the tree path, which remains available via
 * `useStreamingJsonNormalization = false` and for already-decoded
 * (Map/JsonElement) payloads from custom networks.
 */
@OptIn(RelayInternalApi::class)
class StreamingProductionPathTest {

    /** Fake HTTP transport returning queued raw bodies; records requests. */
    private class FakeTransport(vararg responses: HttpResponseData) : HttpTransport {
        val requests = mutableListOf<HttpRequestData>()
        private val queue = ArrayDeque(responses.toList())
        var handler: ((HttpRequestData) -> HttpResponseData)? = null

        override suspend fun post(url: String, headers: Map<String, String>, body: String): String =
            execute(HttpRequestData("POST", url, headers, body = body)).body

        override suspend fun execute(request: HttpRequestData): HttpResponseData {
            requests.add(request)
            handler?.let { return it(request) }
            return if (queue.size > 1) queue.removeFirst() else queue.first()
        }
    }

    private fun ok(
        body: String,
        status: Int = 200,
        headers: Map<String, List<String>> = emptyMap(),
    ) = HttpResponseData(status, headers, body)

    private fun httpEnv(
        transport: FakeTransport,
        // Pinned THROW for this suite's throw assertions; the
        // environment default is DELIVER (loop6 L6-10), passed
        // explicitly where delivery is under test.
        errorPolicy: GraphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        streaming: Boolean = true,
        incrementalMultipart: Boolean = false,
        batchWindowMs: Long = 0,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        queryResponseCache: QueryResponseCache? = null,
    ): RelayEnvironment = RelayEnvironment(
        network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = persistedQueryMode,
            batchWindowMs = batchWindowMs,
            incrementalMultipart = incrementalMultipart,
        ),
        store = RelayStore(),
        normalizationDispatcher = Dispatchers.Unconfined,
        graphQLErrorPolicy = errorPolicy,
        useStreamingJsonNormalization = streaming,
        queryResponseCache = queryResponseCache,
    )

    private val userQuery = ConcreteRequest(
        params = RequestParameters("UserQuery", OperationKind.QUERY, text = "query UserQuery { user { id name bio } }"),
        operation = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                        NormalizationSelection.ScalarField("bio"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment("UserQuery", "Query"),
    )

    private fun scalar(env: RelayEnvironment, id: String, field: String): Any? =
        env.store.lookup(
            SingularReaderSelector(
                id,
                ReaderFragment("F_$field", "User", selections = listOf(ReaderSelection.ScalarField(field))),
            ),
        ).data?.get(field)

    @Test
    fun httpQueryStreamsRawJsonIntoStoreWithoutTreeDecode() = runTest {
        val transport = FakeTransport(
            ok(
                """{"data":{"user":{"id":"u1","name":"Alice","bio":"hi"}},""" +
                    """"extensions":{"trace":"t1"}}""",
                headers = mapOf("X-Req" to listOf("r1")),
            ),
        )
        val env = httpEnv(transport, queryResponseCache = QueryResponseCache())
        val response = env.execute(userQuery)

        // Proof of representation: raw text carried, no JsonElement tree.
        assertNotNull(response.rawJson)
        assertNull(response.dataJson)
        assertEquals(200, response.httpStatus)
        assertEquals("t1", response.extensions?.get("trace"))
        assertEquals("Alice", scalar(env, "u1", "name"))
        assertEquals("hi", scalar(env, "u1", "bio"))
        // Map form materializes on demand, identical to tree decoding.
        @Suppress("UNCHECKED_CAST")
        assertEquals("Alice", (response.data?.get("user") as Map<String, Any?>)["name"])

        // Second execute is served from the query response cache (the
        // cached raw response re-streams), no second HTTP request.
        env.execute(userQuery)
        assertEquals(1, transport.requests.size)
        assertEquals("Alice", scalar(env, "u1", "name"))
    }

    @Test
    fun duplicateDataKeyProvesStreamingPathAndTreeFallback() = runTest {
        // Streaming rejects a duplicate envelope "data" key; the tree
        // decoder is last-wins. Same bytes, opposite outcomes, proves
        // which normalizer the production path actually ran.
        val body = """{"data":{"user":{"id":"u1","name":"First","bio":null}},""" +
            """"data":{"user":{"id":"u1","name":"Second","bio":null}}}"""
        val streamingEnv = httpEnv(FakeTransport(ok(body)))
        assertFailsWith<IllegalArgumentException> { streamingEnv.execute(userQuery) }

        val fallbackEnv = httpEnv(FakeTransport(ok(body)), streaming = false)
        fallbackEnv.execute(userQuery)
        assertEquals("Second", scalar(fallbackEnv, "u1", "name"))

        // Malformed JSON inside data: streaming fails with its strict
        // reader error, fallback with the kotlinx serialization error.
        val malformed = """{"data":{"user":{"id":"u1","name":}}}"""
        assertFailsWith<IllegalArgumentException> {
            httpEnv(FakeTransport(ok(malformed))).execute(userQuery)
        }
        assertFailsWith<SerializationException> {
            httpEnv(FakeTransport(ok(malformed)), streaming = false).execute(userQuery)
        }
    }

    @Test
    fun graphQLErrorsThrowAfterPublishingPartialDataAndDeliverOptIn() = runTest {
        val body = """{"data":{"user":{"id":"u1","name":"Alice","bio":null}},""" +
            """"errors":[{"message":"bio down","path":["user","bio"]}]}"""

        val throwEnv = httpEnv(FakeTransport(ok(body)))
        val ex = assertFailsWith<GraphQLResponseException> { throwEnv.execute(userQuery) }
        assertEquals(listOf("bio down"), ex.errors.map { it.message })
        // Partial data was published before the throw; exception carries it.
        assertEquals("Alice", scalar(throwEnv, "u1", "name"))
        @Suppress("UNCHECKED_CAST")
        assertEquals("Alice", (ex.data?.get("user") as Map<String, Any?>)["name"])

        val deliverEnv = httpEnv(
            FakeTransport(ok(body)),
            errorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        val response = deliverEnv.execute(userQuery)
        assertEquals(listOf("bio down"), response.errors?.map { it.message })
        assertEquals("Alice", scalar(deliverEnv, "u1", "name"))

        // Errors with no data still throw under DELIVER.
        val noDataEnv = httpEnv(
            FakeTransport(ok("""{"data":null,"errors":[{"message":"nope"}]}""")),
            errorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        val noDataEx = assertFailsWith<GraphQLResponseException> { noDataEnv.execute(userQuery) }
        assertEquals(listOf("nope"), noDataEx.errors.map { it.message })
    }

    @Test
    fun non2xxErrorsPayloadAndMalformedBodyKeepHttpSemantics() = runTest {
        val errorsEnv = httpEnv(
            FakeTransport(ok("""{"errors":[{"message":"bad field"}]}""", status = 400)),
        )
        val ex = assertFailsWith<GraphQLResponseException> { errorsEnv.execute(userQuery) }
        assertEquals(listOf("bad field"), ex.errors.map { it.message })

        // Malformed non-2xx body is an HTTP exception, not a JSON error,
        // even though raw decoding is lazy.
        val htmlEnv = httpEnv(FakeTransport(ok("<html>oops</html>", status = 502)))
        val httpEx = assertFailsWith<GraphQLHttpException> { htmlEnv.execute(userQuery) }
        assertEquals(502, httpEx.status)
    }

    @Test
    fun apqRetryReadsRawEnvelopeErrors() = runTest {
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound"}]}"""),
            ok("""{"data":{"user":{"id":"u1","name":"Alice","bio":null}}}"""),
        )
        val env = httpEnv(transport, persistedQueryMode = PersistedQueryMode.APQ)
        val persisted = userQuery.copy(
            params = RequestParameters(
                "UserQuery", OperationKind.QUERY,
                id = "abc123", text = "query UserQuery { user { id name bio } }",
            ),
        )
        env.execute(persisted)
        assertEquals(2, transport.requests.size)
        assertTrue(transport.requests[1].body!!.contains("query UserQuery"))
        assertEquals("Alice", scalar(env, "u1", "name"))
    }

    @Test
    fun incrementalMultipartChunksMergeThroughStreamingPath() = runTest {
        val body = buildString {
            append("--graphql\r\nContent-Type: application/json\r\n\r\n")
            append("""{"data":{"user":{"id":"u1","name":"Alice","bio":null}},"hasNext":true}""")
            append("\r\n--graphql\r\nContent-Type: application/json\r\n\r\n")
            append(
                """{"incremental":[{"label":"UserBio","path":["user"],""" +
                    """"data":{"bio":"Deferred!"}}],"hasNext":false}""",
            )
            append("\r\n--graphql--\r\n")
        }
        val transport = FakeTransport(
            ok(body, headers = mapOf("Content-Type" to listOf("multipart/mixed; boundary=graphql"))),
        )
        val env = httpEnv(transport, incrementalMultipart = true)
        val chunks = env.executeIncremental(userQuery).toList()
        assertEquals(2, chunks.size)
        assertTrue(chunks[0].hasNext)
        assertNotNull(chunks[0].rawJson, "multipart chunk carries raw JSON")
        assertEquals("Alice", scalar(env, "u1", "name"))
        assertEquals("Deferred!", scalar(env, "u1", "bio"))
    }

    @Test
    fun incrementalSameChunkDataAndErrorsTerminateAfterEmit() = runTest {
        // One chunk carrying data + incremental + incremental errors:
        // the envelope primed by streaming normalization drives the
        // merge and the error policy.
        val chunk = GraphQLJsonCodec.decodeResponse(
            """{"data":{"user":{"id":"u1","name":"Alice","bio":null}},"hasNext":true,""" +
                """"incremental":[{"label":"UserBio","path":["user"],""" +
                """"data":{"bio":"Deferred!"},"errors":[{"message":"bio partial"}]}]}""",
        )
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                streamFetchFn = { _, _ -> flowOf(chunk) },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            // Opt-in THROW; default DELIVER delivers the partial
            // chunk and continues (loop6 L6-10).
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        )
        val emitted = mutableListOf<GraphQLResponse>()
        val ex = assertFailsWith<GraphQLResponseException> {
            env.executeIncremental(userQuery).collect { emitted.add(it) }
        }
        assertEquals(1, emitted.size, "chunk emitted before error termination")
        assertEquals(listOf("bio partial"), ex.errors.map { it.message })
        assertEquals("Deferred!", scalar(env, "u1", "bio"))
    }

    private val feedQuery = ConcreteRequest(
        params = RequestParameters("FeedQuery", OperationKind.QUERY, text = "query FeedQuery { posts }"),
        operation = NormalizationOperation(
            name = "FeedQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "posts",
                    args = listOf(
                        NormalizationArgument.Variable("first", "first"),
                        NormalizationArgument.Variable("after", "after"),
                    ),
                    concreteType = "PostConnection",
                    selections = listOf(
                        NormalizationSelection.LinkedField(
                            name = "edges",
                            plural = true,
                            concreteType = "PostEdge",
                            selections = listOf(
                                NormalizationSelection.ScalarField("cursor"),
                                NormalizationSelection.LinkedField(
                                    name = "node",
                                    concreteType = "Post",
                                    selections = listOf(
                                        NormalizationSelection.ScalarField("id"),
                                        NormalizationSelection.ScalarField("title"),
                                    ),
                                ),
                            ),
                        ),
                        NormalizationSelection.LinkedField(
                            name = "pageInfo",
                            concreteType = "PageInfo",
                            selections = listOf(
                                NormalizationSelection.ScalarField("hasNextPage"),
                                NormalizationSelection.ScalarField("endCursor"),
                            ),
                        ),
                    ),
                ),
                NormalizationSelection.LinkedHandle(
                    name = "posts",
                    args = listOf(
                        NormalizationArgument.Variable("first", "first"),
                        NormalizationArgument.Variable("after", "after"),
                    ),
                    handle = "connection",
                    key = "Feed_posts",
                ),
            ),
        ),
        fragment = ReaderFragment("FeedQuery", "Query"),
    )

    private fun connectionTitles(env: RelayEnvironment): List<String?> {
        val fragment = ReaderFragment(
            "Feed_posts",
            "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "posts",
                    storageKey = "__Feed_posts_connection",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "edges",
                            plural = true,
                            selections = listOf(
                                ReaderSelection.LinkedField(
                                    name = "node",
                                    selections = listOf(ReaderSelection.ScalarField("title")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val snap = env.store.lookup(SingularReaderSelector(ROOT_ID, fragment))
        @Suppress("UNCHECKED_CAST")
        val edges = (snap.data?.get("posts") as? Map<String, Any?>)
            ?.get("edges") as? List<Map<String, Any?>>
        return edges.orEmpty().map {
            (it["node"] as? Map<String, Any?>)?.get("title") as? String
        }
    }

    @Test
    fun connectionPaginationMergesPagesFromRawJson() = runTest {
        val transport = FakeTransport(
            ok(
                """{"data":{"posts":{"edges":[{"cursor":"c1","node":{"id":"p1","title":"First"}}],""" +
                    """"pageInfo":{"hasNextPage":true,"endCursor":"c1"}}}}""",
            ),
            ok(
                """{"data":{"posts":{"edges":[{"cursor":"c1","node":{"id":"p1","title":"First"}},""" +
                    """{"cursor":"c2","node":{"id":"p2","title":"Second"}}],""" +
                    """"pageInfo":{"hasNextPage":false,"endCursor":"c2"}}}}""",
            ),
        )
        val env = httpEnv(transport)
        env.execute(feedQuery, mapOf("first" to 1, "after" to null))
        assertEquals(listOf("First"), connectionTitles(env))
        // Second page overlaps p1: ConnectionHandler dedupes by node and
        // appends p2, driven by the streaming handle payload.
        env.execute(feedQuery, mapOf("first" to 2, "after" to "c1"))
        assertEquals(listOf("First", "Second"), connectionTitles(env))
    }

    private val renameMutation = ConcreteRequest(
        params = RequestParameters("RenameMutation", OperationKind.MUTATION, text = "mutation RenameMutation { renameUser { id name } }"),
        operation = NormalizationOperation(
            name = "RenameMutation",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "renameUser",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment("RenameMutation", "Mutation"),
    )

    @Test
    fun mutationOptimisticReplaceUpdaterAndRollbackThroughRawJson() = runTest {
        // Success: optimistic layer replaced by the streamed server
        // payload; updater receives the materialized data Map.
        val transport = FakeTransport(
            ok("""{"data":{"user":{"id":"u1","name":"Alice","bio":null}}}"""),
            ok("""{"data":{"renameUser":{"id":"u1","name":"Server"}}}"""),
        )
        val env = httpEnv(transport)
        env.execute(userQuery)
        var updaterData: Map<String, Any?>? = null
        val response = env.executeMutation(
            renameMutation,
            optimisticResponse = mapOf(
                "renameUser" to mapOf("id" to "u1", "name" to "Optimistic"),
            ),
            updater = { _, data -> updaterData = data },
        )
        assertNotNull(response.rawJson)
        assertEquals("Server", scalar(env, "u1", "name"))
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "Server",
            (updaterData?.get("renameUser") as Map<String, Any?>)["name"],
        )

        // GraphQL errors without data: optimistic layer rolls back.
        val failingTransport = FakeTransport(
            ok("""{"data":{"user":{"id":"u1","name":"Alice","bio":null}}}"""),
            ok("""{"data":null,"errors":[{"message":"rename denied"}]}"""),
        )
        val failingEnv = httpEnv(failingTransport)
        failingEnv.execute(userQuery)
        val ex = assertFailsWith<GraphQLResponseException> {
            failingEnv.executeMutation(
                renameMutation,
                optimisticResponse = mapOf(
                    "renameUser" to mapOf("id" to "u1", "name" to "Optimistic"),
                ),
            )
        }
        assertEquals(listOf("rename denied"), ex.errors.map { it.message })
        assertEquals("Alice", scalar(failingEnv, "u1", "name"), "optimistic update rolled back")
    }

    @Test
    fun subscriptionPayloadsStreamFromGraphQLWsFrames() = runTest {
        val session = object : WebSocketSession {
            override val incoming: Flow<String> = flowOf(
                """{"type":"connection_ack"}""",
                """{"id":"1","type":"next","payload":{"data":{"user":{"id":"u1","name":"One","bio":null}}}}""",
                """{"id":"1","type":"next","payload":{"data":{"user":{"id":"u1","name":"Two","bio":null}},""" +
                    """"errors":[{"message":"partial"}]}}""",
                """{"id":"1","type":"complete"}""",
            )
            override suspend fun send(text: String) {}
            override suspend fun close() {}
        }
        val client = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = WebSocketConnector { _, _ -> session },
        )
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = client.asSubscribeFunction(),
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            // Opt-in THROW; default DELIVER delivers the partial
            // chunk and continues (loop6 L6-10).
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        )
        val emitted = mutableListOf<GraphQLResponse>()
        val ex = assertFailsWith<GraphQLResponseException> {
            env.executeSubscription(userQuery).collect { emitted.add(it) }
        }
        assertEquals(2, emitted.size, "partial chunk emitted before termination")
        assertNotNull(emitted[0].rawJson, "ws payload carried as raw JSON slice")
        assertNull(emitted[0].dataJson)
        assertEquals(listOf("partial"), ex.errors.map { it.message })
        assertEquals("Two", scalar(env, "u1", "name"))
    }

    @Test
    fun batchedQueriesDemultiplexRawSlices() = runTest {
        val transport = FakeTransport()
        transport.handler = { request ->
            val count = request.body!!.split("operationName").size - 1
            val items = (1..count).joinToString(",") {
                """{"data":{"user":{"id":"u$it","name":"User $it","bio":null}}}"""
            }
            ok("[$items]")
        }
        val env = httpEnv(transport, batchWindowMs = 50)
        val first = async { env.execute(userQuery, mapOf("n" to 1)) }
        val second = async { env.execute(userQuery, mapOf("n" to 2)) }
        val r1 = first.await()
        val r2 = second.await()
        assertEquals(1, transport.requests.size, "queries coalesced into one POST")
        assertNotNull(r1.rawJson)
        assertNotNull(r2.rawJson)
        assertEquals("User 1", scalar(env, "u1", "name"))
        assertEquals("User 2", scalar(env, "u2", "name"))
    }

    @Test
    fun alreadyDecodedCustomNetworkPayloadsKeepTreeAndMapPaths() = runTest {
        // Map payload (mock/custom network): unchanged.
        val mapEnv = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf(
                            "user" to mapOf("id" to "u1", "name" to "Map", "bio" to null),
                        ),
                    )
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        mapEnv.execute(userQuery)
        assertEquals("Map", scalar(mapEnv, "u1", "name"))

        // JsonElement payload (decodeResponse from a parsed object):
        // item-25 tree path, even with streaming enabled.
        val treeResponse = GraphQLJsonCodec.decodeResponse(
            Json.parseToJsonElement(
                """{"data":{"user":{"id":"u1","name":"Tree","bio":null}}}""",
            ).jsonObject,
        )
        assertNotNull(treeResponse.dataJson)
        assertNull(treeResponse.rawJson)
        val treeEnv = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> treeResponse }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        treeEnv.execute(userQuery)
        assertEquals("Tree", scalar(treeEnv, "u1", "name"))
    }

    @Test
    fun rawResponseEnvelopeAndDataMaterializeLazilyAndEqualTree() {
        val json = """{"errors":[{"message":"x","path":["user"]}],""" +
            """"data":{"user":{"id":"u1","name":"Alice"}},"hasNext":true,""" +
            """"extensions":{"trace":"t1"},""" +
            """"incremental":[{"label":"L","path":["user"],"data":{"bio":"hi"}}]}"""
        val raw = GraphQLJsonCodec.decodeResponse(json)
        val tree = GraphQLJsonCodec.decodeResponse(Json.parseToJsonElement(json).jsonObject)
        assertEquals(tree.errors, raw.errors)
        assertEquals(tree.incremental, raw.incremental)
        assertEquals(tree.hasNext, raw.hasNext)
        assertEquals(tree.extensions, raw.extensions)
        assertEquals(tree.data, raw.data)
        assertEquals(tree, raw)
        assertEquals(tree.hashCode(), raw.hashCode())
        assertTrue(raw.hasData)

        // data-before-errors ordering and absent data behave the same.
        assertTrue(GraphQLJsonCodec.decodeResponse("""{"data":{}}""").hasData)
        assertEquals(
            false,
            GraphQLJsonCodec.decodeResponse("""{"errors":[{"message":"x"}]}""").hasData,
        )
        assertNull(GraphQLJsonCodec.decodeResponse("""{"data":null}""").data)
        assertFailsWith<IllegalArgumentException> {
            GraphQLJsonCodec.decodeResponse("""[{"data":{}}]""")
        }
    }

    @Test
    fun treeFallbackDuplicateDataNullFirstSucceeds() = runTest {
        // Regression (loop4 review): with streaming off, the first
        // "data" being null must not hide the second one. Previously
        // hasData/rawHasData saw only the first key, the tree fallback
        // never ran, and the errors scan threw Duplicate "data" key
        // despite the flag being off.
        val body = """{"data":null,"data":{"user":{"id":"u1","name":"Second","bio":null}}}"""
        val fallbackEnv = httpEnv(FakeTransport(ok(body)), streaming = false)
        val response = fallbackEnv.execute(userQuery)
        assertEquals("Second", scalar(fallbackEnv, "u1", "name"))
        assertTrue(response.errors.isNullOrEmpty())
        assertTrue(response.hasData)
        @Suppress("UNCHECKED_CAST")
        assertEquals("Second", (response.data?.get("user") as Map<String, Any?>)["name"])

        // Streaming still rejects the same bytes.
        assertFailsWith<IllegalArgumentException> {
            httpEnv(FakeTransport(ok(body))).execute(userQuery)
        }

        // Errors-only duplicate-"data" body, flag off: hasData answers
        // false from the primed tree envelope (no streaming rescan, no
        // Duplicate-key throw) and the GraphQL errors surface.
        val errorsBody = """{"data":null,"data":null,"errors":[{"message":"nope"}]}"""
        val errorsEnv = httpEnv(
            FakeTransport(ok(errorsBody)),
            streaming = false,
            errorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        val ex = assertFailsWith<GraphQLResponseException> { errorsEnv.execute(userQuery) }
        assertEquals(listOf("nope"), ex.errors.map { it.message })
        assertNull(ex.data)

        // Same payload as a non-2xx body: GraphQL errors, not a bare
        // HTTP exception, on the tree fallback.
        val httpErrorsEnv = httpEnv(
            FakeTransport(ok(errorsBody, status = 400)),
            streaming = false,
        )
        val httpEx = assertFailsWith<GraphQLResponseException> {
            httpErrorsEnv.execute(userQuery)
        }
        assertEquals(listOf("nope"), httpEx.errors.map { it.message })
    }

    @Test
    fun treeFallbackMutationUpdaterReadsPrimedData() = runTest {
        // Regression (loop4 review): the tree fallback primed only the
        // envelope, so updater(proxy, response.data) re-parsed via the
        // streaming reader and failed on duplicate "data" keys / deep
        // nesting even with streaming off.
        val duplicateBody = """{"data":null,"data":{"renameUser":{"id":"u1","name":"Server"}}}"""
        val env = httpEnv(FakeTransport(ok(duplicateBody)), streaming = false)
        var updaterData: Map<String, Any?>? = null
        var updaterCalled = false
        val response = env.executeMutation(
            renameMutation,
            updater = { _, data ->
                updaterCalled = true
                updaterData = data
            },
        )
        assertTrue(updaterCalled)
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "Server",
            (updaterData?.get("renameUser") as Map<String, Any?>)["name"],
        )
        // Caller-side data read after execution uses the primed tree too.
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "Server",
            (response.data?.get("renameUser") as Map<String, Any?>)["name"],
        )
        assertEquals("Server", scalar(env, "u1", "name"))

        // Nesting deeper than the streaming reader's limit (512) in an
        // unselected field: tree fallback handles normalization and the
        // updater's data Map.
        val depth = 600
        val deep = "[".repeat(depth) + "1" + "]".repeat(depth)
        val deepBody = """{"data":{"renameUser":{"id":"u1","name":"Deep"},"deep":$deep}}"""
        val deepEnv = httpEnv(FakeTransport(ok(deepBody)), streaming = false)
        var deepUpdaterData: Map<String, Any?>? = null
        deepEnv.executeMutation(
            renameMutation,
            updater = { _, data -> deepUpdaterData = data },
        )
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "Deep",
            (deepUpdaterData?.get("renameUser") as Map<String, Any?>)["name"],
        )
        assertEquals("Deep", scalar(deepEnv, "u1", "name"))

        // Streaming rejects the deep payload.
        assertFailsWith<IllegalArgumentException> {
            httpEnv(FakeTransport(ok(deepBody))).executeMutation(renameMutation)
        }
    }

    @Test
    fun treeFallbackSubscriptionAndIncrementalChunks() = runTest {
        // Flag-off priming also covers subscription / incremental chunk
        // receipt, not just execute/executeMutation.
        val chunk = GraphQLJsonCodec.decodeResponse(
            """{"data":null,"data":{"user":{"id":"u1","name":"Sub","bio":null}}}""",
        )
        val subEnv = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ -> flowOf(chunk) },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            useStreamingJsonNormalization = false,
        )
        val emitted = subEnv.executeSubscription(userQuery).toList()
        assertEquals(1, emitted.size)
        assertEquals("Sub", scalar(subEnv, "u1", "name"))
        @Suppress("UNCHECKED_CAST")
        assertEquals("Sub", (emitted[0].data?.get("user") as Map<String, Any?>)["name"])

        val incChunk = GraphQLJsonCodec.decodeResponse(
            """{"data":null,"data":{"user":{"id":"u1","name":"Inc","bio":null}},"hasNext":false}""",
        )
        val incEnv = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                streamFetchFn = { _, _ -> flowOf(incChunk) },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            useStreamingJsonNormalization = false,
        )
        val incEmitted = incEnv.executeIncremental(userQuery).toList()
        assertEquals(1, incEmitted.size)
        assertEquals("Inc", scalar(incEnv, "u1", "name"))
    }
}
