package io.github.palindrom615.relay.runtime

import com.sun.net.httpserver.HttpServer
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.JdkHttpTransport
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.test.runTest
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HttpGraphQLNetworkTest {

    @Test
    fun encodesPersistedQueryAndDecodesErrorsAndData() {
        val params = RequestParameters(
            name = "FeedQuery",
            operationKind = OperationKind.QUERY,
            id = "persisted-sha256-abc",
            text = null,
        )
        val encoded = GraphQLJsonCodec.encodeRequest(params, mapOf("first" to 10, "after" to "c1"))
        assertTrue(encoded.contains("\"doc_id\":\"persisted-sha256-abc\""))
        assertTrue(encoded.contains("\"operationName\":\"FeedQuery\""))
        assertTrue(encoded.contains("\"first\":10"))

        val decoded = GraphQLJsonCodec.decodeResponse(
            """
            {
              "data": { "viewer": { "id": "u1" } },
              "errors": [{ "message": "Partial failure", "path": ["viewer", "email"] }],
              "hasNext": false
            }
            """.trimIndent(),
        )
        @Suppress("UNCHECKED_CAST")
        assertEquals("u1", (decoded.data?.get("viewer") as Map<String, Any?>)["id"])
        assertEquals(1, decoded.errors?.size)
        assertEquals("Partial failure", decoded.errors?.first()?.message)
        assertEquals(listOf("viewer", "email"), decoded.errors?.first()?.path)
    }

    @Test
    fun jdkHttpTransportRoundTripsAgainstLocalHttpServer() = runTest {
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/graphql") { exchange ->
            val reqBody = exchange.requestBody.bufferedReader().readText()
            assertTrue(reqBody.contains("PingQuery"))
            val resp = """{"data":{"ping":"pong"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val port = server.address.port
            val network = HttpGraphQLNetwork.create(
                url = "http://127.0.0.1:$port/graphql",
                headers = mapOf("X-Relay-Client" to "relay-kotlin"),
                transport = JdkHttpTransport(),
            )
            val response = network.execute(
                RequestParameters("PingQuery", OperationKind.QUERY, text = "query PingQuery { ping }"),
                emptyMap(),
            )
            assertEquals("pong", response.data?.get("ping"))
        } finally {
            server.stop(0)
        }
    }
}
