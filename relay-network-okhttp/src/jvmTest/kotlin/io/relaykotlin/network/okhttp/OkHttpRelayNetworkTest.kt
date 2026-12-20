package io.relaykotlin.network.okhttp

import com.sun.net.httpserver.HttpServer
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class OkHttpRelayNetworkTest {

    @Test
    fun okHttpRelayNetworkHandlesStandardJsonAndMultipartIncrementalDelivery() = runTest {
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/graphql") { exchange ->
            val req = exchange.requestBody.bufferedReader().readText()
            val body = if (req.contains("DeferQuery")) {
                "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
                    """{"data":{"user":{"id":"u1"}},"hasNext":true}""" +
                    "\r\n---\r\nContent-Type: application/json\r\n\r\n" +
                    """{"incremental":[{"path":["user"],"data":{"bio":"OkHttp!"}}],"hasNext":false}""" +
                    "\r\n-----\r\n"
            } else {
                """{"data":{"ping":"okhttp-pong"}}"""
            }.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val net = OkHttpRelayNetwork.create(url = "http://127.0.0.1:${server.address.port}/graphql")

            val res = net.execute(RequestParameters("PingQuery", OperationKind.QUERY, text = "{ ping }"), emptyMap())
            assertEquals("okhttp-pong", res.data?.get("ping"))

            val chunks = net.executeStream(RequestParameters("DeferQuery", OperationKind.QUERY, text = "{ user { id } }"), emptyMap()).toList()
            assertEquals(2, chunks.size)
            assertEquals("OkHttp!", chunks[1].incremental?.first()?.data?.get("bio"))
        } finally {
            server.stop(0)
        }
    }
}
