package io.relaykotlin.network.okhttp

import com.sun.net.httpserver.HttpServer
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.async
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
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

/** Loop8: OkHttp WS listener bounds/binary + transport method/Content-Type. */
class OkHttpLoop8HardeningTest {

    private class FakeWebSocket : okhttp3.WebSocket {
        var closeCode: Int? = null
        var cancelled = false
        override fun request(): okhttp3.Request =
            okhttp3.Request.Builder().url("ws://127.0.0.1/").build()
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean = true
        override fun send(bytes: okio.ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closeCode = code
            return true
        }
        override fun cancel() {
            cancelled = true
        }
    }

    @org.junit.jupiter.api.Test
    fun binaryFrameSurfacesErrorInsteadOfSilentDrop() {
        val channel = kotlinx.coroutines.channels.Channel<String>(256)
        val listener = OkHttpWsListener(
            channel,
            java.util.concurrent.atomic.AtomicBoolean(false),
        )
        val socket = FakeWebSocket()
        listener.onMessage(socket, okio.ByteString.of(1, 2, 3))
        val result = channel.tryReceive()
        kotlin.test.assertTrue(result.isClosed)
        // Channel closed with cause: receive throws it.
        val error = kotlin.test.assertFailsWith<IllegalStateException> {
            kotlinx.coroutines.runBlocking { channel.receive() }
        }
        kotlin.test.assertTrue(error.message!!.contains("Binary"), error.message)
        kotlin.test.assertEquals(1003, socket.closeCode)
    }

    @org.junit.jupiter.api.Test
    fun incomingBufferOverflowFailsAndCancels() {
        val channel = kotlinx.coroutines.channels.Channel<String>(2)
        val listener = OkHttpWsListener(
            channel,
            java.util.concurrent.atomic.AtomicBoolean(false),
        )
        val socket = FakeWebSocket()
        listener.onMessage(socket, "a")
        listener.onMessage(socket, "b")
        listener.onMessage(socket, "c")
        kotlin.test.assertTrue(socket.cancelled)
        // Buffered frames still drain, then the failure surfaces.
        kotlinx.coroutines.runBlocking {
            kotlin.test.assertEquals("a", channel.receive())
            kotlin.test.assertEquals("b", channel.receive())
            val error = kotlin.test.assertFailsWith<IllegalStateException> {
                channel.receive()
            }
            kotlin.test.assertTrue(error.message!!.contains("buffer full"), error.message)
        }
    }

    @org.junit.jupiter.api.Test
    fun peerCloseCodePropagates() {
        val channel = kotlinx.coroutines.channels.Channel<String>(256)
        val listener = OkHttpWsListener(
            channel,
            java.util.concurrent.atomic.AtomicBoolean(false),
        )
        listener.onClosing(FakeWebSocket(), 4401, "unauthorized")
        val error = kotlin.test.assertFailsWith<
            io.relaykotlin.runtime.network.WebSocketClosedException,
        > {
            kotlinx.coroutines.runBlocking { channel.receive() }
        }
        kotlin.test.assertEquals(4401, error.code)
    }

    @org.junit.jupiter.api.Test
    fun transportHonorsMethodAndMultipartContentTypeWins() {
        // Socket-free: an interceptor captures the request and
        // answers synthetically.
        val captured = mutableListOf<okhttp3.Request>()
        val client = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                captured.add(chain.request())
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        "{\"data\":{\"ok\":true}}"
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
            .build()
        val transport = OkHttpTransport(client)
        val url = "http://127.0.0.1/graphql"
        kotlinx.coroutines.runBlocking {
            // Non-POST method is sent as-is, not silently POST.
            transport.execute(
                io.relaykotlin.runtime.network.HttpRequestData(
                    "PUT", url, emptyMap(), body = "{}",
                ),
            )
            // A stray Content-Type header must not override the
            // multipart boundary content type.
            transport.execute(
                io.relaykotlin.runtime.network.HttpRequestData(
                    "POST",
                    url,
                    mapOf("content-type" to "application/json"),
                    multipartContentType = "multipart/form-data; boundary=XYZ",
                    multipartBody = "--XYZ--\r\n".encodeToByteArray(),
                ),
            )
        }
        kotlin.test.assertEquals("PUT", captured[0].method)
        kotlin.test.assertEquals("POST", captured[1].method)
        kotlin.test.assertEquals(
            "multipart/form-data; boundary=XYZ",
            captured[1].body?.contentType()?.toString(),
        )
        kotlin.test.assertEquals(null, captured[1].header("Content-Type"))
    }

    @org.junit.jupiter.api.Test
    fun streamingInitialResponseCancelDoesNotLeakResponse() {
        // Caller already cancelled when execute() returns the
        // response: it must be closed, not leaked (loop8).
        var bodyClosed = false
        val trackingBody = object : okhttp3.ResponseBody() {
            override fun contentType(): okhttp3.MediaType? =
                "application/json".toMediaType()
            override fun contentLength(): Long = 2
            override fun source(): okio.BufferedSource {
                val buffer = okio.Buffer().writeUtf8("{}")
                val source = object : okio.Source by buffer {
                    override fun close() {
                        bodyClosed = true
                        buffer.close()
                    }
                }
                return source.buffer()
            }
        }
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val client = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                entered.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(trackingBody)
                    .build()
            }
            .build()
        val transport = OkHttpTransport(client)
        kotlinx.coroutines.runBlocking {
            val job = async {
                transport.executeStreaming(
                    io.relaykotlin.runtime.network.HttpRequestData(
                        "POST", "http://127.0.0.1/graphql", emptyMap(), body = "{}",
                    ),
                )
            }
            // Wait until execute() is actually in flight, then cancel
            // and let the response arrive into the cancelled caller.
            var waitedEnter = 0
            while (entered.count > 0 && waitedEnter < 200) {
                kotlinx.coroutines.delay(10)
                waitedEnter++
            }
            job.cancel()
            release.countDown()
            kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> {
                job.await()
            }
            // The detached execute() may finish after cancellation;
            // give it a moment, then the body must be closed.
            var waited = 0
            while (!bodyClosed && waited < 200) {
                kotlinx.coroutines.delay(10)
                waited++
            }
        }
        kotlin.test.assertTrue(bodyClosed, "streaming response body leaked on cancel")
    }
}
