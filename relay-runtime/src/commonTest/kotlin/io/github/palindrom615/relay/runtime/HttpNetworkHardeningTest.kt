package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLHttpException
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLUpload
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Parity item 14: dynamic auth headers, status/headers/extensions
 * exposure, GET, opt-in batching, multipart upload, persisted-query
 * shape (doc_id-only default, id+query legacy, APQ retry).
 */
class HttpNetworkHardeningTest {

    private class FakeTransport(
        vararg responses: HttpResponseData,
    ) : HttpTransport {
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

    private fun ok(body: String, status: Int = 200, headers: Map<String, List<String>> = emptyMap()) =
        HttpResponseData(status, headers, body)

    private val query = RequestParameters("FeedQuery", OperationKind.QUERY, text = "query FeedQuery { ping }")

    @Test
    fun persistedQueryShapes() {
        val persisted = RequestParameters(
            "FeedQuery", OperationKind.QUERY, id = "doc-123", text = "query FeedQuery { ping }",
        )
        val docIdOnly = GraphQLJsonCodec.encodeRequest(persisted, emptyMap())
        assertTrue(docIdOnly.contains("\"doc_id\":\"doc-123\""), docIdOnly)
        assertTrue(!docIdOnly.contains("\"query\""), docIdOnly)

        val legacy = GraphQLJsonCodec.encodeRequest(
            persisted, emptyMap(), PersistedQueryMode.ID_AND_QUERY,
        )
        assertTrue(legacy.contains("\"id\":\"doc-123\""), legacy)
        assertTrue(legacy.contains("\"query\":\"query FeedQuery { ping }\""), legacy)

        // APQ hash is computed from the text (loop6 L6-7), NOT the
        // compiler doc_id: sha256("query FeedQuery { ping }").
        val apq = GraphQLJsonCodec.encodeRequest(persisted, emptyMap(), PersistedQueryMode.APQ)
        assertTrue(
            apq.contains(
                "\"sha256Hash\":\"47e76eaaf3871b6c3f761966566d75b26cee6e2fc7f99f75cc7c55e3a9f8e8c8\"",
            ),
            apq,
        )
        assertTrue(!apq.contains("\"query\""), apq)
        // Text-less persisted operation falls back to params.id as hash.
        val apqIdOnly = GraphQLJsonCodec.encodeRequest(
            persisted.copy(text = null), emptyMap(), PersistedQueryMode.APQ,
        )
        assertTrue(apqIdOnly.contains("\"sha256Hash\":\"doc-123\""), apqIdOnly)
    }

    @Test
    fun dynamicHeadersEvaluatedPerRequestAnd401RetriesOnce() = runTest {
        var token = "token-1"
        val transport = FakeTransport(
            ok("unauthorized", status = 401),
            ok("""{"data":{"ping":"pong"},"extensions":{"trace":"t1"}}""", headers = mapOf("X-Req" to listOf("r1"))),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            headers = mapOf("X-Static" to "s"),
            transport = transport,
            headerProvider = {
                val current = token
                token = "token-2"
                mapOf("Authorization" to "Bearer $current")
            },
        )
        val response = network.execute(query, emptyMap())
        assertEquals("pong", response.data?.get("ping"))
        assertEquals(200, response.httpStatus)
        assertEquals(listOf("r1"), response.httpHeaders["X-Req"])
        assertEquals("t1", response.extensions?.get("trace"))
        assertEquals(2, transport.requests.size)
        assertEquals("Bearer token-1", transport.requests[0].headers["Authorization"])
        assertEquals("Bearer token-2", transport.requests[1].headers["Authorization"])
        assertEquals("s", transport.requests[1].headers["X-Static"])
    }

    @Test
    fun non2xxGraphQLErrorsDeliveredAndOtherBodiesThrow() = runTest {
        val errorsTransport = FakeTransport(
            ok(
                """{"errors":[{"message":"bad field","extensions":{"code":"VALIDATION"}}]}""",
                status = 400,
                headers = mapOf("X-Err" to listOf("e1")),
            ),
        )
        val network = HttpGraphQLNetwork.create("https://example.com/graphql", transport = errorsTransport)
        val response = network.execute(query, emptyMap())
        assertEquals(400, response.httpStatus)
        assertEquals("bad field", response.errors?.first()?.message)

        val htmlTransport = FakeTransport(ok("<html>oops</html>", status = 502))
        val network2 = HttpGraphQLNetwork.create("https://example.com/graphql", transport = htmlTransport)
        val error = assertFailsWith<GraphQLHttpException> { network2.execute(query, emptyMap()) }
        assertEquals(502, error.status)
        assertTrue(error.body.contains("oops"))
    }

    @Test
    fun getForQueriesOnlyAndPercentEncoded() = runTest {
        val transport = FakeTransport(ok("""{"data":{"ping":"pong"}}"""))
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql?api=1",
            transport = transport,
            getForQueries = true,
        )
        network.execute(query, mapOf("term" to "a b&c"))
        val get = transport.requests.single()
        assertEquals("GET", get.method)
        assertTrue(get.url.startsWith("https://example.com/graphql?api=1&operationName=FeedQuery"), get.url)
        assertTrue(get.url.contains("variables=%7B%22term%22%3A%22a%20b%26c%22%7D"), get.url)

        val mutation = RequestParameters("DoIt", OperationKind.MUTATION, text = "mutation DoIt { x }")
        network.execute(mutation, emptyMap())
        assertEquals("POST", transport.requests[1].method)
    }

    @Test
    fun apqRetriesWithQueryTextOnPersistedQueryNotFound() = runTest {
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound"}]}"""),
            ok("""{"data":{"ping":"pong"}}"""),
        )
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            persistedQueryMode = PersistedQueryMode.APQ,
        )
        val persisted = RequestParameters(
            "FeedQuery", OperationKind.QUERY, id = "abc123", text = "query FeedQuery { ping }",
        )
        val response = network.execute(persisted, emptyMap())
        assertEquals("pong", response.data?.get("ping"))
        assertEquals(2, transport.requests.size)
        assertTrue(!transport.requests[0].body!!.contains("\"query\""), transport.requests[0].body)
        assertTrue(transport.requests[1].body!!.contains("\"query\""), transport.requests[1].body)
        assertTrue(
            transport.requests[1].body!!.contains(
                "\"sha256Hash\":\"47e76eaaf3871b6c3f761966566d75b26cee6e2fc7f99f75cc7c55e3a9f8e8c8\"",
            ),
            transport.requests[1].body,
        )
    }

    @Test
    fun batchingCoalescesQueriesButNotMutations() = runTest {
        val transport = FakeTransport()
        transport.handler = { request ->
            val count = request.body!!.split("operationName").size - 1
            val items = (1..count).joinToString(",") { """{"data":{"n":$it}}""" }
            ok("[$items]")
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            batchWindowMs = 50,
            maxBatchSize = 10,
        )
        val first = async { network.execute(query, mapOf("n" to 1)) }
        val second = async { network.execute(query, mapOf("n" to 2)) }
        assertEquals(1, first.await().data?.get("n"))
        assertEquals(2, second.await().data?.get("n"))
        assertEquals(1, transport.requests.size, "two queries must coalesce into one POST")
        assertTrue(transport.requests[0].body!!.startsWith("["), transport.requests[0].body)

        // Mutations are never batched.
        transport.handler = { ok("""{"data":{"ok":true}}""") }
        val mutation = RequestParameters("DoIt", OperationKind.MUTATION, text = "mutation DoIt { x }")
        network.execute(mutation, emptyMap())
        assertEquals(2, transport.requests.size)
        assertTrue(!transport.requests[1].body!!.startsWith("["), transport.requests[1].body)
    }

    @Test
    fun uploadVariablesSwitchToMultipart() = runTest {
        val transport = FakeTransport(ok("""{"data":{"upload":true}}"""))
        val network = HttpGraphQLNetwork.create("https://example.com/graphql", transport = transport)
        val mutation = RequestParameters(
            "UploadMutation", OperationKind.MUTATION,
            text = "mutation UploadMutation(\$file: Upload!) { upload(file: \$file) }",
        )
        val response = network.execute(
            mutation,
            mapOf(
                "file" to GraphQLUpload("a.txt", "text/plain", "hello".encodeToByteArray()),
                "input" to mapOf(
                    "attachments" to listOf(
                        GraphQLUpload("b.bin", bytes = byteArrayOf(1, 2, 3)),
                    ),
                ),
            ),
        )
        assertEquals(true, response.data?.get("upload"))
        val request = transport.requests.single()
        assertTrue(request.multipartContentType!!.startsWith("multipart/form-data; boundary="))
        val body = request.multipartBody!!.decodeToString()
        assertTrue(body.contains("name=\"operations\""), body)
        assertTrue(body.contains("\"file\":null"), body)
        assertTrue(body.contains("\"0\":[\"variables.file\"]"), body)
        assertTrue(body.contains("\"1\":[\"variables.input.attachments.0\"]"), body)
        assertTrue(body.contains("filename=\"a.txt\""), body)
        assertTrue(body.contains("hello"), body)
    }

    private enum class Color { RED, GREEN }

    @Test
    fun uploadContentTypeRejectsCrlfInjection() {
        // Loop5 L5-11.
        assertFailsWith<IllegalArgumentException> {
            GraphQLUpload("a.txt", "text/plain\r\nX-Injected: 1", byteArrayOf(1))
        }
        assertFailsWith<IllegalArgumentException> {
            GraphQLUpload("a.txt", "text/plain\n\r\n--boundary", byteArrayOf(1))
        }
        // Legitimate parameterized content type still works.
        GraphQLUpload("a.txt", "text/plain; charset=utf-8", byteArrayOf(1))
    }

    @Test
    fun variableEncodingFailsFastOnUnsupportedValues() {
        // Loop5 L5-11: no silent toString() corruption.
        assertFailsWith<IllegalArgumentException> {
            GraphQLJsonCodec.encodeRequest(query, mapOf("blob" to byteArrayOf(1, 2)))
        }
        assertFailsWith<IllegalArgumentException> {
            GraphQLJsonCodec.encodeRequest(query, mapOf("tags" to setOf("a", "b")))
        }
        assertFailsWith<IllegalArgumentException> {
            GraphQLJsonCodec.encodeRequest(query, mapOf("when" to EpochLike(1)))
        }
        assertFailsWith<IllegalArgumentException> {
            GraphQLJsonCodec.encodeRequest(query, mapOf("ratio" to Double.NaN))
        }
        @Suppress("UNCHECKED_CAST")
        val nonStringKey = mapOf(1 to "x") as Map<String, Any?>
        assertFailsWith<IllegalArgumentException> {
            GraphQLJsonCodec.encodeRequest(query, mapOf("input" to nonStringKey))
        }
        // Enums encode by name; nested supported values unchanged.
        val encoded = GraphQLJsonCodec.encodeRequest(
            query,
            mapOf("color" to Color.RED, "input" to mapOf("n" to 3, "ok" to true)),
        )
        assertTrue(encoded.contains("\"color\":\"RED\""), encoded)
        assertTrue(encoded.contains("\"n\":3"), encoded)
    }

    private data class EpochLike(val value: Long)
}
