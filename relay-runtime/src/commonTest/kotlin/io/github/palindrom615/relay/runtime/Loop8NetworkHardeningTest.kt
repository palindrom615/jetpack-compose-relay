package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLUpload
import io.github.palindrom615.relay.runtime.network.GraphQLWsConnectionException
import io.github.palindrom615.relay.runtime.network.GraphQLWsSubscriptionClient
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpRetryPolicy
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.MultipartIncrementalParser
import io.github.palindrom615.relay.runtime.network.MultipartIncrementalStreamParser
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.network.WebSocketClosedException
import io.github.palindrom615.relay.runtime.network.WebSocketConnector
import io.github.palindrom615.relay.runtime.network.WebSocketSession
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.testing.createMockEnvironment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Loop8 network/iOS/mock hardening regressions: graphql-ws send
 * serialization + registration-after-exit, batch flush cancellation
 * isolation, multipart line-anchored delimiters + bounded buffer,
 * exact APQ miss (no mutation re-execution), upload map escaping,
 * header casing, mock resolver exceptions, and the low items
 * (equals asymmetry, method dispatch, Retry-After overflow).
 */
class Loop8NetworkHardeningTest {

    private class FakeTransport(
        vararg responses: HttpResponseData,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequestData>()
        private val queue = ArrayDeque(responses.toList())
        var handler: (suspend (HttpRequestData) -> HttpResponseData)? = null

        override suspend fun post(url: String, headers: Map<String, String>, body: String): String =
            execute(HttpRequestData("POST", url, headers, body = body)).body

        override suspend fun execute(request: HttpRequestData): HttpResponseData {
            requests.add(request)
            handler?.let { return it(request) }
            return if (queue.size > 1) queue.removeFirst() else queue.first()
        }
    }

    private fun ok(body: String) = HttpResponseData(200, emptyMap(), body)

    private val query = RequestParameters(
        "FeedQuery", OperationKind.QUERY, text = "query FeedQuery { ping }",
    )
    private val mutation = RequestParameters(
        "DoThing", OperationKind.MUTATION, text = "mutation DoThing { doThing }",
    )

    // --- graphql-ws: send serialization ---

    private class SlowSendSession : WebSocketSession {
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
        val sent = mutableListOf<String>()
        var activeSends = 0
        var maxActiveSends = 0
        var closed = false

        override suspend fun send(text: String) {
            activeSends++
            if (activeSends > maxActiveSends) maxActiveSends = activeSends
            delay(100)
            sent.add(text)
            activeSends--
        }

        override suspend fun close() {
            closed = true
            incomingChannel.close()
        }

        fun push(frame: String) {
            incomingChannel.trySend(frame)
        }
    }

    @Test
    fun graphqlWsSendsAreSerializedAcrossCallSites() = runTest {
        val session = SlowSendSession()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = WebSocketConnector { _, _ -> session },
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        val jobA = launch {
            client.subscribe(
                RequestParameters("SubA", OperationKind.SUBSCRIPTION, text = "subscription SubA { tick }"),
                emptyMap(),
            ).collect { }
        }
        runCurrent()
        // Ack: the collect loop starts sending A's subscribe frame
        // (100ms). While it is in flight, B subscribes (collector
        // coroutine), the server pings (pong from the collect loop),
        // and A is cancelled (complete from unregister). None may
        // overlap the in-flight send: JDK sendText throws on that.
        session.push("""{"type":"connection_ack"}""")
        // Let connection_init finish and the ack handler start A's
        // subscribe send (in flight for another 100ms).
        advanceTimeBy(100)
        runCurrent()
        val jobB = launch {
            client.subscribe(
                RequestParameters("SubB", OperationKind.SUBSCRIPTION, text = "subscription SubB { tick }"),
                emptyMap(),
            ).collect { }
        }
        session.push("""{"type":"ping"}""")
        runCurrent()
        jobA.cancel()
        // Client runs in backgroundScope: advance virtual time
        // explicitly so the queued serialized sends (100ms each)
        // all complete.
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, session.maxActiveSends)
        assertTrue(session.sent.any { it.contains("SubA") }, session.sent.toString())
        assertTrue(session.sent.any { it.contains("SubB") }, session.sent.toString())
        assertTrue(session.sent.any { it.contains("\"pong\"") }, session.sent.toString())
        assertTrue(
            session.sent.any { it == """{"id":"1","type":"complete"}""" },
            session.sent.toString(),
        )
        jobB.cancel()
        advanceTimeBy(2_000)
        runCurrent()
    }

    // --- graphql-ws: registration after loop exit ---

    private class FakeWsSession : WebSocketSession {
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
        val sent = mutableListOf<String>()
        var closed = false
        override suspend fun send(text: String) {
            sent.add(text)
        }
        override suspend fun close() {
            closed = true
            incomingChannel.close()
        }
        fun push(frame: String) {
            incomingChannel.trySend(frame)
        }
        fun closeWith(code: Int) {
            incomingChannel.close(WebSocketClosedException(code, "bye"))
        }
    }

    @Test
    fun subscribeAfterFatalCloseStartsFreshConnection() = runTest {
        val sessions = mutableListOf<FakeWsSession>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = WebSocketConnector { _, _ ->
                FakeWsSession().also { sessions.add(it) }
            },
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        val params = RequestParameters(
            "Sub", OperationKind.SUBSCRIPTION, text = "subscription Sub { tick }",
        )
        val first = async {
            runCatching { client.subscribe(params, emptyMap()).toList() }
        }
        runCurrent()
        sessions[0].push("""{"type":"connection_ack"}""")
        runCurrent()
        sessions[0].closeWith(4401)
        advanceUntilIdle()
        val firstResult = first.await()
        assertTrue(firstResult.exceptionOrNull() is GraphQLWsConnectionException)

        // The loop has exited; a new subscription must start a fresh
        // connection instead of registering into the dead loop and
        // hanging forever.
        val second = async { client.subscribe(params, emptyMap()).toList() }
        runCurrent()
        assertEquals(2, sessions.size)
        sessions[1].push("""{"type":"connection_ack"}""")
        runCurrent()
        sessions[1].push(
            """{"id":"2","type":"next","payload":{"data":{"tick":{"v":"ok"}}}}""",
        )
        sessions[1].push("""{"id":"2","type":"complete"}""")
        advanceUntilIdle()
        assertEquals(1, second.await().size)
    }

    @Test
    fun resubscribeAfterLastUnregisterReconnects() = runTest {
        val sessions = mutableListOf<FakeWsSession>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = WebSocketConnector { _, _ ->
                FakeWsSession().also { sessions.add(it) }
            },
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        val params = RequestParameters(
            "Sub", OperationKind.SUBSCRIPTION, text = "subscription Sub { tick }",
        )
        val jobA = launch { client.subscribe(params, emptyMap()).collect { } }
        runCurrent()
        sessions[0].push("""{"type":"connection_ack"}""")
        runCurrent()
        jobA.cancel()
        advanceUntilIdle()
        assertTrue(sessions[0].closed)

        val second = async { client.subscribe(params, emptyMap()).toList() }
        runCurrent()
        assertEquals(2, sessions.size)
        sessions[1].push("""{"type":"connection_ack"}""")
        runCurrent()
        sessions[1].push("""{"id":"2","type":"complete"}""")
        advanceUntilIdle()
        assertEquals(0, second.await().size)
    }


    @Test
    fun graphqlWsApqSubstringErrorDoesNotResubscribe() = runTest {
        val session = FakeWsSession()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = WebSocketConnector { _, _ -> session },
            persistedQueryMode = PersistedQueryMode.APQ,
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        val result = async {
            runCatching {
                client.subscribe(
                    RequestParameters(
                        "Sub", OperationKind.SUBSCRIPTION,
                        text = "subscription Sub { tick }",
                    ),
                    emptyMap(),
                ).toList()
            }
        }
        runCurrent()
        session.push("""{"type":"connection_ack"}""")
        runCurrent()
        val subscribesBefore = session.sent.count { it.contains("\"subscribe\"") }
        // Mentions PersistedQueryNotFound but is not the exact APQ
        // miss: must fail the op, not re-subscribe with text.
        session.push(
            """{"id":"1","type":"error","payload":""" +
                """[{"message":"PersistedQueryNotFound in cache layer"}]}""",
        )
        advanceUntilIdle()
        assertTrue(result.await().isFailure)
        assertEquals(
            subscribesBefore,
            session.sent.count { it.contains("\"subscribe\"") },
        )
    }

    // --- batch flush cancellation isolation ---

    @Test
    fun cancellingBatchFillerDoesNotCancelWholeBatch() = runTest {
        val transport = FakeTransport()
        val gate = CompletableDeferred<Unit>()
        transport.handler = {
            gate.await()
            ok("""[{"data":{"ping":"a"}},{"data":{"ping":"b"}}]""")
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            batchWindowMs = 1_000,
            maxBatchSize = 2,
        )
        val first = async { network.execute(query, emptyMap()) }
        runCurrent()
        // Second caller fills the batch and triggers the flush.
        val second = async { network.execute(query, emptyMap()) }
        runCurrent()
        // The flush runs in the batcher's own (real) dispatcher scope;
        // wait until the batch request is actually in flight.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            var waited = 0
            while (transport.requests.isEmpty() && waited < 500) {
                delay(10)
                waited++
            }
        }
        assertEquals(1, transport.requests.size)
        // Cancelling the filler must not cancel the batch request
        // for the other caller.
        second.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("a", first.await().data?.get("ping"))
        assertTrue(second.isCancelled)
    }

    // --- multipart line-anchored delimiters + bound ---

    @Test
    fun multipartDelimiterInsideJsonStringDoesNotCutPart() {
        val body = "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
            """{"data":{"text":"foo --- bar ---- baz"},"hasNext":true}""" +
            "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
            """{"incremental":[{"path":["text"],"data":{"text":"done"}}],"hasNext":false}""" +
            "\r\n-----\r\n"
        val chunks = MultipartIncrementalParser.parse(body, boundary = "-")
        assertEquals(2, chunks.size)
        @Suppress("UNCHECKED_CAST")
        assertEquals(
            "foo --- bar ---- baz",
            (chunks[0].data?.get("text") as? Map<String, Any?>)?.get("text")
                ?: chunks[0].data?.get("text"),
        )
    }

    @Test
    fun multipartDelimiterWithSuffixOnLineDoesNotCutPart() {
        // A line that starts with the delimiter but continues with
        // other text is a different boundary, not a delimiter line:
        // the whole body is one part, not two.
        val body = "--graphql\r\nContent-Type: application/json\r\n\r\n" +
            "{\"data\":{\"a\":1},\"hasNext\":false}\r\n" +
            "--graphqlXYZ\r\n" +
            "Content-Type: application/json\r\n\r\n" +
            "{\"data\":{\"a\":2},\"hasNext\":false}\r\n" +
            "--graphql--\r\n"
        val chunks = MultipartIncrementalParser.parse(body, boundary = "graphql")
        assertEquals(1, chunks.size)
    }

    @Test
    fun multipartBufferIsBounded() {
        val parser = MultipartIncrementalStreamParser("graphql", maxBufferedBytes = 1024)
        val part = "--graphql\r\nContent-Type: application/json\r\n\r\n" +
            "{\"data\":{\"text\":\"" + "x".repeat(4096) + "\"}}"
        assertFailsWith<IllegalStateException> {
            parser.feed(part.encodeToByteArray())
        }
    }

    @Test
    fun multipartManySmallChunksParseLinearlyAndCorrectly() {
        // Byte-by-byte feeding of a largish part: correctness here,
        // linear behavior by construction (resume scan + amortized
        // append; see parser docs).
        val text = "y".repeat(20_000)
        val body = "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
            "{\"data\":{\"text\":\"$text\"},\"hasNext\":false}" +
            "\r\n-----\r\n"
        val parser = MultipartIncrementalStreamParser("-")
        val chunks = mutableListOf<io.github.palindrom615.relay.runtime.network.GraphQLResponse>()
        for (byte in body.encodeToByteArray()) {
            chunks.addAll(parser.feed(byteArrayOf(byte)))
        }
        chunks.addAll(parser.finish())
        assertEquals(1, chunks.size)
        assertEquals(text, chunks[0].data?.get("text"))
        assertEquals(0, parser.bufferedBytes)
    }

    // --- APQ exactness ---

    @Test
    fun apqPartialDataDoesNotRetryMutation() = runTest {
        val transport = FakeTransport(
            ok(
                """{"data":{"doThing":true},"errors":[{"message":"PersistedQueryNotFound"}]}""",
            ),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
        )
        val response = network.execute(mutation, emptyMap())
        assertEquals(true, response.data?.get("doThing"))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun apqSubstringMessageDoesNotRetry() = runTest {
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound: hash abc unknown"}]}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
        )
        network.execute(mutation, emptyMap())
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun apqMissAlongsideOtherErrorsDoesNotRetry() = runTest {
        val transport = FakeTransport(
            ok(
                """{"errors":[{"message":"PersistedQueryNotFound"},""" +
                    """{"message":"Field exploded"}]}""",
            ),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
        )
        network.execute(mutation, emptyMap())
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun apqExactMissStillRetries() = runTest {
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound"}]}"""),
            ok("""{"data":{"doThing":true}}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
        )
        val response = network.execute(mutation, emptyMap())
        assertEquals(true, response.data?.get("doThing"))
        assertEquals(2, transport.requests.size)
    }

    // --- upload map escaping + header casing ---

    @Test
    fun uploadMapJsonEscapesVariableNames() = runTest {
        val transport = FakeTransport(ok("""{"data":{"ok":true}}"""))
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
        )
        network.execute(
            mutation,
            mapOf(
                "we\"ird\\key" to GraphQLUpload("a.txt", "text/plain", byteArrayOf(1)),
            ),
        )
        val body = transport.requests.single().multipartBody!!.decodeToString()
        assertTrue(
            body.contains("""{"0":["variables.we\"ird\\key"]}"""),
            body,
        )
    }

    @Test
    fun headerCasingDoesNotDuplicateContentType() = runTest {
        val transport = FakeTransport(ok("""{"data":{"ok":true}}"""))
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            headers = mapOf("content-type" to "application/vnd.custom+json"),
            transport = transport,
            headerProvider = { mapOf("CONTENT-TYPE" to "application/json") },
        )
        // Upload: no Content-Type header at all may remain (the
        // multipart content type travels separately), whatever casing
        // the user/provider used.
        network.execute(
            mutation,
            mapOf("file" to GraphQLUpload("a.txt", "text/plain", byteArrayOf(1))),
        )
        val uploadRequest = transport.requests.single()
        assertTrue(
            uploadRequest.headers.keys.none { it.equals("Content-Type", ignoreCase = true) },
            uploadRequest.headers.toString(),
        )
        assertTrue(uploadRequest.multipartContentType!!.startsWith("multipart/form-data"))

        // Plain POST: exactly one Content-Type, provider wins.
        network.execute(query, emptyMap())
        val postRequest = transport.requests[1]
        val contentTypes = postRequest.headers.entries
            .filter { it.key.equals("Content-Type", ignoreCase = true) }
        assertEquals(1, contentTypes.size)
        assertEquals("application/json", contentTypes.single().value)
    }

    // --- mock resolver exception ---

    @Test
    fun mockResolverExceptionWakesAwaiter() = runTest {
        val env = createMockEnvironment()
        val pending = async {
            runCatching { env.network.execute(query, emptyMap()) }
        }
        runCurrent()
        assertEquals(1, env.mock.getAllOperations().size)
        val boom = IllegalStateException("resolver boom")
        val thrown = assertFailsWith<IllegalStateException> {
            env.mock.resolveMostRecentOperation { throw boom }
        }
        assertEquals("resolver boom", thrown.message)
        advanceUntilIdle()
        // Awaiter woke with the same failure instead of hanging.
        val failure = pending.await().exceptionOrNull()
        assertTrue(failure is IllegalStateException, "expected IllegalStateException, got $failure")
        assertEquals("resolver boom", failure?.message)
        assertEquals(0, env.mock.getAllOperations().size)
    }

    // --- low items ---

    @Test
    fun httpRequestDataEqualsIsSymmetricForNullVsEmptyMultipart() {
        val nullBody = HttpRequestData("POST", "https://x", emptyMap())
        val emptyBody = HttpRequestData(
            "POST", "https://x", emptyMap(), multipartBody = ByteArray(0),
        )
        assertFalse(nullBody == emptyBody)
        assertFalse(emptyBody == nullBody)
        val emptyBody2 = HttpRequestData(
            "POST", "https://x", emptyMap(), multipartBody = ByteArray(0),
        )
        assertEquals(emptyBody, emptyBody2)
        assertEquals(emptyBody.hashCode(), emptyBody2.hashCode())
    }

    @Test
    fun defaultTransportDispatchRejectsUnsupportedMethod() = runTest {
        val transport = object : HttpTransport {
            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: String,
            ): String = "posted"
        }
        assertFailsWith<UnsupportedOperationException> {
            transport.execute(HttpRequestData("PUT", "https://x", emptyMap(), body = "{}"))
        }
        assertEquals(
            "posted",
            transport.execute(HttpRequestData("POST", "https://x", emptyMap(), body = "{}")).body,
        )
    }

    @Test
    fun retryAfterHugeValueSaturatesInsteadOfOverflowing() = runTest {
        val transport = FakeTransport()
        var calls = 0
        transport.handler = {
            calls++
            if (calls == 1) {
                HttpResponseData(
                    429,
                    mapOf("Retry-After" to listOf("9223372036854775807")),
                    """{"errors":[{"message":"slow down"}]}""",
                )
            } else {
                ok("""{"data":{"ping":"pong"}}""")
            }
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            retryPolicy = HttpRetryPolicy(maxAttempts = 2, jitterRatio = 0.0),
        )
        val pending = async { network.execute(query, emptyMap()) }
        runCurrent()
        // Still waiting (saturated delay), not retrying immediately
        // from a wrapped-negative delay, and not crashed.
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, calls)
        assertFalse(pending.isCompleted)
        pending.cancel()
    }
}
