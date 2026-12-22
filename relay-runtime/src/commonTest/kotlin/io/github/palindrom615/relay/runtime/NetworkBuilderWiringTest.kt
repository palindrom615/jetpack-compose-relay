package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.relayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.network.SubscribeFunction
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Loop5 L5-4: `relayEnvironment { http(...) }` forwards the full
 * HttpGraphQLNetwork option set (headerProvider / GET / batch / APQ)
 * and no longer drops the incremental stream function, whichever
 * order `http(...)` and `subscriptions(...)` are called in.
 */
class NetworkBuilderWiringTest {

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

    private fun ok(
        body: String,
        status: Int = 200,
        headers: Map<String, List<String>> = emptyMap(),
    ) = HttpResponseData(status, headers, body)

    private val query = RequestParameters(
        "FeedQuery", OperationKind.QUERY, text = "query FeedQuery { ping }",
    )

    private val multipartBody =
        "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
            """{"data":{"user":{"id":"u1"}},"hasNext":true}""" +
            "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
            """{"incremental":[{"path":["user"],"data":{"bio":"builder!"}}],"hasNext":false}""" +
            "\r\n-----\r\n"

    private fun multipartTransport() = FakeTransport(
        ok(
            multipartBody,
            headers = mapOf("Content-Type" to listOf("multipart/mixed; boundary=\"-\"")),
        ),
    )

    @Test
    fun httpForwardsHeaderProviderGetAndApq() = runTest {
        var token = 0
        val transport = FakeTransport(
            ok("""{"errors":[{"message":"PersistedQueryNotFound"}]}"""),
            ok("""{"data":{"ping":"pong"}}"""),
        )
        val env = relayEnvironment {
            http(
                url = "https://example.com/graphql",
                headers = mapOf("X-Static" to "s"),
                transport = transport,
                headerProvider = { mapOf("Authorization" to "Bearer tok-${++token}") },
                persistedQueryMode = PersistedQueryMode.APQ,
                getForQueries = true,
            )
        }
        val persisted = RequestParameters(
            "FeedQuery", OperationKind.QUERY, id = "abc123",
            text = "query FeedQuery { ping }",
        )
        val response = env.network.execute(persisted, emptyMap())
        assertEquals("pong", response.data?.get("ping"))
        assertEquals(2, transport.requests.size)
        // GET + APQ hash-only first, retry carries the query text;
        // headerProvider re-evaluated per request.
        assertEquals("GET", transport.requests[0].method)
        assertTrue(transport.requests[0].url.contains("sha256Hash"), transport.requests[0].url)
        assertTrue(!transport.requests[0].url.contains("query="), transport.requests[0].url)
        assertTrue(transport.requests[1].url.contains("query="), transport.requests[1].url)
        assertEquals("Bearer tok-1", transport.requests[0].headers["Authorization"])
        assertEquals("Bearer tok-2", transport.requests[1].headers["Authorization"])
        assertEquals("s", transport.requests[1].headers["X-Static"])
    }

    @Test
    fun httpForwardsBatchOptions() = runTest {
        val transport = FakeTransport()
        transport.handler = { request ->
            val count = request.body!!.split("operationName").size - 1
            val items = (1..count).joinToString(",") { """{"data":{"n":$it}}""" }
            ok("[$items]")
        }
        val env = relayEnvironment {
            http(
                url = "https://example.com/graphql",
                transport = transport,
                batchWindowMs = 50,
                maxBatchSize = 10,
            )
        }
        val first = async { env.network.execute(query, mapOf("n" to 1)) }
        val second = async { env.network.execute(query, mapOf("n" to 2)) }
        assertEquals(1, first.await().data?.get("n"))
        assertEquals(2, second.await().data?.get("n"))
        assertEquals(1, transport.requests.size, "builder batch options must coalesce")
        assertTrue(transport.requests[0].body!!.startsWith("["), transport.requests[0].body)
    }

    @Test
    fun subscriptionsAfterHttpPreservesStreamFunction() = runTest {
        val transport = multipartTransport()
        val env = relayEnvironment {
            http(url = "https://example.com/graphql", transport = transport)
            subscriptions(SubscribeFunction { _, _ ->
                flowOf(GraphQLResponse(data = mapOf("tick" to 1)))
            })
        }
        // Stream function survived subscriptions(): multipart chunks,
        // not a single-fetch fallback.
        val chunks = env.network.executeStream(query, emptyMap()).toList()
        assertEquals(2, chunks.size)
        assertEquals("builder!", chunks[1].incremental?.first()?.data?.get("bio"))
        assertTrue(
            transport.requests.single().headers["Accept"]!!.contains("multipart/mixed"),
            transport.requests.single().headers.toString(),
        )
        // And the subscribe function is wired.
        val sub = env.network.subscribe(query, emptyMap()).toList()
        assertEquals(1, sub.single().data?.get("tick"))
    }

    @Test
    fun subscriptionsBeforeHttpPreservedAndStreamWired() = runTest {
        val transport = multipartTransport()
        val env = relayEnvironment {
            subscriptions(SubscribeFunction { _, _ ->
                flowOf(GraphQLResponse(data = mapOf("tick" to 2)))
            })
            http(url = "https://example.com/graphql", transport = transport)
        }
        val chunks = env.network.executeStream(query, emptyMap()).toList()
        assertEquals(2, chunks.size)
        val sub = env.network.subscribe(query, emptyMap()).toList()
        assertEquals(2, sub.single().data?.get("tick"))
    }

    @Test
    fun incrementalMultipartOptOutFallsBackToSingleFetch() = runTest {
        val transport = FakeTransport(ok("""{"data":{"ping":"pong"}}"""))
        val env = relayEnvironment {
            http(
                url = "https://example.com/graphql",
                transport = transport,
                incrementalMultipart = false,
            )
        }
        val chunks = env.network.executeStream(query, emptyMap()).toList()
        assertEquals(1, chunks.size)
        assertEquals("pong", chunks.single().data?.get("ping"))
        assertEquals(null, transport.requests.single().headers["Accept"])
    }
}
