package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLHttpException
import io.github.palindrom615.relay.runtime.network.GraphQLWsSubscriptionClient
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpRetryPolicy
import io.github.palindrom615.relay.runtime.network.HttpStreamingResponse
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.network.Sha256
import io.github.palindrom615.relay.runtime.network.WebSocketConnector
import io.github.palindrom615.relay.runtime.network.WebSocketSession
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop6 L6-7 (APQ SHA-256 computation + batch/stream/WS APQ retry) and
 * L6-8 (single-flight auth refresh + opt-in 429/5xx retry).
 */
class Loop6ApqAuthRetryTest {

    private class FakeTransport(
        vararg responses: HttpResponseData,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequestData>()
        private val queue = ArrayDeque(responses.toList())
        var handler: (suspend (HttpRequestData) -> HttpResponseData)? = null
        var streamingHandler: ((HttpRequestData) -> HttpStreamingResponse?)? = null
        val streamingRequests = mutableListOf<HttpRequestData>()

        override suspend fun post(url: String, headers: Map<String, String>, body: String): String =
            execute(HttpRequestData("POST", url, headers, body = body)).body

        override suspend fun execute(request: HttpRequestData): HttpResponseData {
            requests.add(request)
            handler?.let { return it(request) }
            return if (queue.size > 1) queue.removeFirst() else queue.first()
        }

        override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse? {
            streamingRequests.add(request)
            return streamingHandler?.invoke(request)
        }
    }

    private fun ok(
        body: String,
        status: Int = 200,
        headers: Map<String, List<String>> = emptyMap(),
    ) = HttpResponseData(status, headers, body)

    private val query = RequestParameters(
        "FeedQuery", OperationKind.QUERY, text = "query FeedQuery { ping }",
    )
    private val feedHash =
        "47e76eaaf3871b6c3f761966566d75b26cee6e2fc7f99f75cc7c55e3a9f8e8c8"

    // --- L6-7: SHA-256 ---

    @Test
    fun sha256MatchesFipsTestVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(""),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc"),
        )
        // 56-byte FIPS vector: exercises the two-block padding edge.
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            Sha256.hex("a".repeat(1_000_000)),
        )
        // UTF-8 encoding for non-ASCII text.
        assertEquals(
            "3c48591d8d098a4538f5e013dfcf406e948eac4d3277b10bf614e295d6068179",
            Sha256.hex("héllo"),
        )
        assertEquals(feedHash, Sha256.hex("query FeedQuery { ping }"))
        assertEquals(Sha256.hex("abc"), Sha256.hex("abc".encodeToByteArray()))
    }

    @Test
    fun apqComputesHashWithoutPersistedIdAndRegistersOnMiss() = runTest {
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound"}]}"""),
            ok("""{"data":{"ping":"pong"}}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
        )
        // No params.id at all: hash is computed from the text.
        val response = network.execute(query, emptyMap())
        assertEquals("pong", response.data?.get("ping"))
        assertEquals(2, transport.requests.size)
        val first = transport.requests[0].body!!
        assertTrue(first.contains("\"sha256Hash\":\"$feedHash\""), first)
        assertTrue(!first.contains("\"query\""), first)
        val second = transport.requests[1].body!!
        assertTrue(second.contains("\"sha256Hash\":\"$feedHash\""), second)
        assertTrue(second.contains("\"query\":\"query FeedQuery { ping }\""), second)
    }

    @Test
    fun apqBatchRetriesOnlyMissedEntriesWithText() = runTest {
        val other = RequestParameters(
            "OtherQuery", OperationKind.QUERY, text = "query OtherQuery { pong }",
        )
        val transport = FakeTransport()
        var call = 0
        transport.handler = { request ->
            call++
            if (call == 1) {
                // FeedQuery misses, OtherQuery hits.
                ok(
                    """[{"errors":[{"message":"PersistedQueryNotFound"}]},""" +
                        """{"data":{"pong":"ok"}}]""",
                )
            } else {
                ok("""[{"data":{"ping":"pong"}}]""")
            }
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
            batchWindowMs = 10,
            maxBatchSize = 10,
        )
        val first = async { network.execute(query, emptyMap()) }
        val second = async { network.execute(other, emptyMap()) }
        assertEquals("pong", first.await().data?.get("ping"))
        assertEquals("ok", second.await().data?.get("pong"))
        assertEquals(2, transport.requests.size)
        val initial = transport.requests[0].body!!
        assertTrue(initial.contains("\"sha256Hash\":\"$feedHash\""), initial)
        assertTrue(!initial.contains("\"query\""), initial)
        // Retry batch carries only the missed operation, with text.
        val retry = transport.requests[1].body!!
        assertTrue(retry.contains("FeedQuery"), retry)
        assertTrue(!retry.contains("OtherQuery"), retry)
        assertTrue(retry.contains("\"query\":\"query FeedQuery { ping }\""), retry)
    }

    @Test
    fun apqStreamRetriesWithTextOnMissWholeBodyTransport() = runTest {
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound"}]}"""),
            ok("""{"data":{"ping":"pong"},"hasNext":false}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
            incrementalMultipart = true,
        )
        val chunks = network.executeStream(query, emptyMap()).toList()
        assertEquals(1, chunks.size, "APQ miss chunk must not be emitted")
        assertEquals("pong", chunks.single().data?.get("ping"))
        assertEquals(2, transport.requests.size)
        assertTrue(!transport.requests[0].body!!.contains("\"query\""))
        assertTrue(transport.requests[1].body!!.contains("\"query\""))
    }

    @Test
    fun apqStreamRetriesWithTextOnMissStreamingTransport() = runTest {
        val transport = FakeTransport()
        var call = 0
        transport.streamingHandler = {
            call++
            val body = if (call == 1) {
                """{"errors":[{"message":"PersistedQueryNotFound","extensions":{"code":"PERSISTED_QUERY_NOT_FOUND"}}]}"""
            } else {
                """{"data":{"ping":"pong"},"hasNext":false}"""
            }
            HttpStreamingResponse(
                status = 200,
                headers = mapOf("Content-Type" to listOf("application/json")),
                body = flowOf(body.encodeToByteArray()),
            )
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
            incrementalMultipart = true,
        )
        val chunks = network.executeStream(query, emptyMap()).toList()
        assertEquals(1, chunks.size)
        assertEquals("pong", chunks.single().data?.get("ping"))
        assertEquals(2, transport.streamingRequests.size)
        assertTrue(transport.streamingRequests[1].body!!.contains("\"query\""))
    }

    @Test
    fun apqWsResendsSubscribeWithTextOnErrorFrame() = runTest {
        val session = object : WebSocketSession {
            val incomingChannel = Channel<String>(Channel.UNLIMITED)
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
            val sent = mutableListOf<String>()
            override suspend fun send(text: String) {
                sent.add(text)
            }
            override suspend fun close() {
                incomingChannel.close()
            }
        }
        val client = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = WebSocketConnector { _, _ -> session },
            persistedQueryMode = PersistedQueryMode.APQ,
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        val received = mutableListOf<String?>()
        val job = launch {
            client.subscribe(
                RequestParameters(
                    "TickSub", OperationKind.SUBSCRIPTION,
                    text = "subscription TickSub { tick }",
                ),
                emptyMap(),
            ).collect { received.add(it.data?.get("tick") as String?) }
        }
        runCurrent()
        session.incomingChannel.trySend("""{"type":"connection_ack"}""")
        runCurrent()
        val subscribes = { session.sent.filter { it.contains("\"subscribe\"") } }
        assertEquals(1, subscribes().size)
        assertTrue(subscribes()[0].contains("\"sha256Hash\""), subscribes()[0])
        assertTrue(!subscribes()[0].contains("\"query\""), subscribes()[0])

        // Server does not know the hash: error frame -> resend with text.
        session.incomingChannel.trySend(
            """{"id":"1","type":"error","payload":[{"message":"PersistedQueryNotFound"}]}""",
        )
        runCurrent()
        assertEquals(2, subscribes().size)
        assertTrue(subscribes()[1].contains("\"id\":\"1\""), subscribes()[1])
        assertTrue(
            subscribes()[1].contains("\"query\":\"subscription TickSub { tick }\""),
            subscribes()[1],
        )

        session.incomingChannel.trySend(
            """{"id":"1","type":"next","payload":{"data":{"tick":"t1"}}}""",
        )
        session.incomingChannel.trySend("""{"id":"1","type":"complete"}""")
        runCurrent()
        job.join()
        assertEquals(listOf<String?>("t1"), received)
    }

    // --- L6-8: single-flight auth refresh ---

    @Test
    fun concurrent401sShareOneAuthRefresh() = runTest {
        var token = "old"
        var refreshes = 0
        var providerCalls = 0
        val transport = FakeTransport()
        transport.handler = { request ->
            if (request.headers["Authorization"] == "Bearer new") {
                ok("""{"data":{"ping":"pong"}}""")
            } else {
                ok("unauthorized", status = 401)
            }
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            headerProvider = {
                providerCalls++
                mapOf("Authorization" to "Bearer $token")
            },
            authRefresh = {
                refreshes++
                delay(100)
                token = "new"
            },
        )
        val results = (1..5).map { async { network.execute(query, emptyMap()) } }
        runCurrent()
        // All five first attempts 401'd; one refresh is in flight.
        assertEquals(5, transport.requests.size)
        advanceTimeBy(100)
        runCurrent()
        results.forEach { assertEquals("pong", it.await().data?.get("ping")) }
        assertEquals(1, refreshes, "concurrent 401s must share one refresh")
        assertEquals(10, transport.requests.size)
        // Retries all carry the refreshed token; provider was evaluated
        // once per first attempt plus once by the refresh leader.
        assertTrue(
            transport.requests.drop(5).all {
                it.headers["Authorization"] == "Bearer new"
            },
        )
        assertEquals(6, providerCalls)
    }

    @Test
    fun authRefreshAloneEnables401RetryAndFailurePropagates() = runTest {
        var refreshed = false
        val transport = FakeTransport()
        transport.handler = {
            if (refreshed) ok("""{"data":{"ping":"pong"}}""") else ok("no", status = 401)
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            authRefresh = { refreshed = true },
        )
        assertEquals("pong", network.execute(query, emptyMap()).data?.get("ping"))
        assertEquals(2, transport.requests.size)

        // A throwing refresh surfaces instead of the 401 response, and
        // a later request may attempt the refresh again.
        var attempts = 0
        val failing = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = FakeTransport(ok("no", status = 401)),
            headerProvider = { mapOf("Authorization" to "Bearer old") },
            authRefresh = {
                attempts++
                throw IllegalStateException("refresh endpoint down")
            },
        )
        assertFailsWith<IllegalStateException> { failing.execute(query, emptyMap()) }
        assertFailsWith<IllegalStateException> { failing.execute(query, emptyMap()) }
        assertEquals(2, attempts)
    }

    @Test
    fun second401AfterRefreshIsNotRetriedAgain() = runTest {
        var refreshes = 0
        val transport = FakeTransport(ok("no", status = 401))
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            headerProvider = { mapOf("Authorization" to "Bearer x") },
            authRefresh = { refreshes++ },
        )
        val error = assertFailsWith<GraphQLHttpException> {
            network.execute(query, emptyMap())
        }
        assertEquals(401, error.status)
        assertEquals(1, refreshes)
        assertEquals(2, transport.requests.size)
    }

    // --- L6-8: opt-in 429/5xx retry ---

    @Test
    fun retryPolicyRetries429HonoringRetryAfter() = runTest {
        val transport = FakeTransport(
            ok("slow down", status = 429, headers = mapOf("Retry-After" to listOf("2"))),
            ok("""{"data":{"ping":"pong"}}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            retryPolicy = HttpRetryPolicy(
                maxAttempts = 3, initialBackoffMs = 100, jitterRatio = 0.0,
            ),
        )
        val result = async { network.execute(query, emptyMap()) }
        runCurrent()
        assertEquals(1, transport.requests.size)
        // Computed backoff (100ms) must not fire before Retry-After (2s).
        advanceTimeBy(1_999)
        runCurrent()
        assertEquals(1, transport.requests.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("pong", result.await().data?.get("ping"))
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun retryPolicyBackoffExhaustionAndNonRetryableStatus() = runTest {
        val transport = FakeTransport(ok("boom", status = 503))
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            retryPolicy = HttpRetryPolicy(
                maxAttempts = 3, initialBackoffMs = 100, jitterRatio = 0.0,
            ),
        )
        val result = async {
            runCatching { network.execute(query, emptyMap()) }
        }
        runCurrent()
        assertEquals(1, transport.requests.size)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, transport.requests.size)
        advanceTimeBy(199)
        runCurrent()
        assertEquals(2, transport.requests.size, "second backoff is 200ms")
        advanceTimeBy(1)
        runCurrent()
        val error = result.await().exceptionOrNull()
        assertTrue(error is GraphQLHttpException && error.status == 503, "$error")
        assertEquals(3, transport.requests.size)

        // 400 is not retryable even with a policy.
        val badRequest = FakeTransport(ok("bad", status = 400))
        val network2 = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = badRequest,
            retryPolicy = HttpRetryPolicy(jitterRatio = 0.0),
        )
        assertFailsWith<GraphQLHttpException> { network2.execute(query, emptyMap()) }
        assertEquals(1, badRequest.requests.size)
    }

    @Test
    fun noRetryByDefaultOn429And5xx() = runTest {
        val transport = FakeTransport(ok("boom", status = 503))
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
        )
        assertFailsWith<GraphQLHttpException> { network.execute(query, emptyMap()) }
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun retryPolicyAppliesToBatchAndStreamInitialResponse() = runTest {
        // Batch: flush runs on the batcher's own scope (real time), so
        // use a 1ms backoff here; virtual-time timing is covered above.
        val batchTransport = FakeTransport(
            ok("boom", status = 502),
            ok("""[{"data":{"ping":"pong"}}]"""),
        )
        val batchNetwork = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = batchTransport,
            batchWindowMs = 5,
            retryPolicy = HttpRetryPolicy(
                maxAttempts = 2, initialBackoffMs = 1, jitterRatio = 0.0,
            ),
        )
        assertEquals("pong", batchNetwork.execute(query, emptyMap()).data?.get("ping"))
        assertEquals(2, batchTransport.requests.size)

        // Stream: 503 streaming response is closed and retried.
        var closed = 0
        val streamTransport = FakeTransport()
        var call = 0
        streamTransport.streamingHandler = {
            call++
            if (call == 1) {
                HttpStreamingResponse(
                    status = 503,
                    headers = emptyMap(),
                    body = flowOf("boom".encodeToByteArray()),
                    close = { closed++ },
                )
            } else {
                HttpStreamingResponse(
                    status = 200,
                    headers = mapOf("Content-Type" to listOf("application/json")),
                    body = flowOf("""{"data":{"ping":"pong"}}""".encodeToByteArray()),
                )
            }
        }
        val streamNetwork = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = streamTransport,
            incrementalMultipart = true,
            retryPolicy = HttpRetryPolicy(
                maxAttempts = 2, initialBackoffMs = 100, jitterRatio = 0.0,
            ),
        )
        val chunks = async { streamNetwork.executeStream(query, emptyMap()).toList() }
        runCurrent()
        assertEquals(1, closed, "discarded 503 streaming response must be closed")
        advanceTimeBy(100)
        runCurrent()
        assertEquals("pong", chunks.await().single().data?.get("ping"))
        assertEquals(2, streamTransport.streamingRequests.size)
    }

    @Test
    fun retryAfterHttpDateIsHonored() = runTest {
        // A Retry-After date far in the past means no extra wait beyond
        // backoff; a far-future date dominates. (Exact date parsing is
        // exercised via the future date not firing early.)
        val transport = FakeTransport(
            ok(
                "slow down",
                status = 429,
                headers = mapOf("Retry-After" to listOf("Wed, 21 Oct 2099 07:28:00 GMT")),
            ),
            ok("""{"data":{"ping":"pong"}}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            retryPolicy = HttpRetryPolicy(
                maxAttempts = 2, initialBackoffMs = 100, jitterRatio = 0.0,
            ),
        )
        val result = async { network.execute(query, emptyMap()) }
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, transport.requests.size, "HTTP-date Retry-After must be honored")
        result.cancel()
    }
}
