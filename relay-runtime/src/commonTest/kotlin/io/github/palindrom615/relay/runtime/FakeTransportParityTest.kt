package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLHttpException
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop2 L2-3: in-process fake-transport equivalents of the local-socket
 * tests (`HttpGraphQLNetworkTest.jdkHttpTransportRoundTripsAgainstLocalHttpServer`,
 * OkHttp module test), asserting the same request/response behavior
 * without a socket, so they run everywhere. The real socket tests remain
 * for CI, where loopback is available.
 */
class FakeTransportParityTest {

    private class RecordingTransport(
        private val responder: (HttpRequestData) -> HttpResponseData,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequestData>()
        override suspend fun post(url: String, headers: Map<String, String>, body: String): String =
            execute(HttpRequestData("POST", url, headers, body)).body

        override suspend fun execute(request: HttpRequestData): HttpResponseData {
            requests.add(request)
            return responder(request)
        }
    }

    @Test
    fun roundTripsLikeLocalHttpServerTest() = runTest {
        val transport = RecordingTransport { request ->
            assertTrue(request.body.orEmpty().contains("PingQuery"))
            HttpResponseData(
                status = 200,
                headers = mapOf("Content-Type" to listOf("application/json")),
                body = """{"data":{"ping":"pong"}}""",
            )
        }
        val network = HttpGraphQLNetwork.create(
            url = "http://127.0.0.1/graphql",
            headers = mapOf("X-Relay-Client" to "relay-kotlin"),
            transport = transport,
        )
        val response = network.execute(
            RequestParameters("PingQuery", OperationKind.QUERY, text = "query PingQuery { ping }"),
            emptyMap(),
        )
        assertEquals("pong", response.data?.get("ping"))
        assertEquals(200, response.httpStatus)
        assertEquals("relay-kotlin", transport.requests.single().headers["X-Relay-Client"])
    }

    @Test
    fun non2xxGraphQLErrorsDeliveredWithStatus() = runTest {
        val transport = RecordingTransport {
            HttpResponseData(
                status = 400,
                headers = emptyMap(),
                body = """{"errors":[{"message":"bad query"}]}""",
            )
        }
        val network = HttpGraphQLNetwork.create(url = "http://x/graphql", transport = transport)
        val response = network.execute(
            RequestParameters("Q", OperationKind.QUERY, text = "query Q { x }"),
            emptyMap(),
        )
        assertEquals(400, response.httpStatus)
        assertEquals("bad query", response.errors?.single()?.message)
    }

    @Test
    fun non2xxNonGraphQLThrowsHttpException() = runTest {
        val transport = RecordingTransport {
            HttpResponseData(status = 502, headers = emptyMap(), body = "Bad Gateway")
        }
        val network = HttpGraphQLNetwork.create(url = "http://x/graphql", transport = transport)
        val e = assertFailsWith<GraphQLHttpException> {
            network.execute(
                RequestParameters("Q", OperationKind.QUERY, text = "query Q { x }"),
                emptyMap(),
            )
        }
        assertEquals(502, e.status)
    }
}
