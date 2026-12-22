package io.github.palindrom615.relay.runtime

import com.sun.net.httpserver.HttpServer
import io.github.palindrom615.relay.runtime.network.AndroidHttpTransport
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.test.runTest
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidHttpTransportTest {

    @Test
    fun androidHttpTransportRoundTripsAgainstLocalHttpServer() = runTest {
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/graphql") { exchange ->
            val resp = """{"data":{"platform":"android"}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val network = HttpGraphQLNetwork.create(
                url = "http://127.0.0.1:${server.address.port}/graphql",
                transport = AndroidHttpTransport(),
            )
            val response = network.execute(
                RequestParameters("AndroidPingQuery", OperationKind.QUERY, text = "query AndroidPingQuery { platform }"),
                emptyMap(),
            )
            assertEquals("android", response.data?.get("platform"))
        } finally {
            server.stop(0)
        }
    }
}
