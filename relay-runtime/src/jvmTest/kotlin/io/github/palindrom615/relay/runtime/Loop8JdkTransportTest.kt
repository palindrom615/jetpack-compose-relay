package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.JdkHttpTransport
import io.github.palindrom615.relay.runtime.network.JdkWebSocketConnector
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.Authenticator
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop8 JDK transport/connector regressions, socket-free via a fake
 * [HttpClient]: method + multipart Content-Type handling, streaming
 * initial-response cancel leak, WebSocket connect cancel leak.
 */
class Loop8JdkTransportTest {

    private class FakeHttpResponse<T>(
        private val bodyValue: T,
        private val requestValue: HttpRequest,
    ) : HttpResponse<T> {
        override fun statusCode(): Int = 200
        override fun request(): HttpRequest = requestValue
        override fun previousResponse(): Optional<HttpResponse<T>> = Optional.empty()
        override fun headers(): HttpHeaders =
            HttpHeaders.of(emptyMap()) { _, _ -> true }
        override fun body(): T = bodyValue
        override fun sslSession(): Optional<javax.net.ssl.SSLSession> = Optional.empty()
        override fun uri(): URI = requestValue.uri()
        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
    }

    private class FakeWebSocket : WebSocket {
        var aborted = false
        override fun sendText(data: CharSequence, last: Boolean): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)
        override fun sendBinary(data: ByteBuffer, last: Boolean): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)
        override fun sendPing(message: ByteBuffer): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)
        override fun sendPong(message: ByteBuffer): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)
        override fun sendClose(statusCode: Int, reason: String): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)
        override fun request(n: Long) = Unit
        override fun abort() {
            aborted = true
        }
        override fun isOutputClosed(): Boolean = aborted
        override fun isInputClosed(): Boolean = aborted
        override fun getSubprotocol(): String = ""
    }

    /** Future whose cancel() loses the race, like a handshake/response
     * that completes concurrently with cancellation. */
    private class NonCancellableFuture<T> : CompletableFuture<T>() {
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
    }

    private class FakeHttpClient : HttpClient() {
        var lastRequest: HttpRequest? = null
        var streamBody: InputStream = ByteArrayInputStream("{}".encodeToByteArray())
        var deferSend: Boolean = false
        var pendingSend: CompletableFuture<HttpResponse<InputStream>>? = null
        var pendingRequest: HttpRequest? = null
        val fakeSocket = FakeWebSocket()
        var pendingConnect: CompletableFuture<WebSocket>? = null

        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()
        override fun connectTimeout(): Optional<Duration> = Optional.empty()
        override fun followRedirects(): Redirect = Redirect.NEVER
        override fun proxy(): Optional<ProxySelector> = Optional.empty()
        override fun sslContext(): SSLContext = SSLContext.getDefault()
        override fun sslParameters(): SSLParameters = SSLParameters()
        override fun authenticator(): Optional<Authenticator> = Optional.empty()
        override fun version(): Version = Version.HTTP_1_1
        override fun executor(): Optional<Executor> = Optional.empty()

        override fun <T> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> = throw UnsupportedOperationException("fake")

        @Suppress("UNCHECKED_CAST")
        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> {
            lastRequest = request
            if (deferSend) {
                pendingRequest = request
                val future = NonCancellableFuture<HttpResponse<InputStream>>()
                pendingSend = future
                return future as CompletableFuture<HttpResponse<T>>
            }
            val body = when {
                streamBody is ByteArrayInputStream ->
                    String(streamBody.readAllBytes(), Charsets.UTF_8)
                else -> streamBody
            }
            // ofString handler expects String; ofInputStream expects stream.
            val value = try {
                body as T
            } catch (e: ClassCastException) {
                streamBody as T
            }
            return CompletableFuture.completedFuture(FakeHttpResponse(value, request))
        }

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = sendAsync(request, responseBodyHandler)

        override fun newWebSocketBuilder(): WebSocket.Builder =
            object : WebSocket.Builder {
                override fun header(name: String, value: String): WebSocket.Builder = this
                override fun connectTimeout(timeout: Duration): WebSocket.Builder = this
                override fun subprotocols(
                    mostPreferred: String,
                    vararg lesserPreferred: String,
                ): WebSocket.Builder = this
                override fun buildAsync(
                    uri: URI,
                    listener: WebSocket.Listener,
                ): CompletableFuture<WebSocket> {
                    val future = NonCancellableFuture<WebSocket>()
                    pendingConnect = future
                    return future
                }
            }
    }

    @Test
    fun jdkTransportHonorsMethodAndMultipartContentType() = runBlocking {
        val client = FakeHttpClient()
        val transport = JdkHttpTransport(client)
        transport.execute(
            HttpRequestData("PUT", "http://127.0.0.1/graphql", emptyMap(), body = "{}"),
        )
        assertEquals("PUT", client.lastRequest!!.method())

        transport.execute(
            HttpRequestData(
                "POST",
                "http://127.0.0.1/graphql",
                mapOf("content-type" to "application/json"),
                multipartContentType = "multipart/form-data; boundary=XYZ",
                multipartBody = "--XYZ--\r\n".encodeToByteArray(),
            ),
        )
        assertEquals(
            listOf("multipart/form-data; boundary=XYZ"),
            client.lastRequest!!.headers().allValues("Content-Type"),
        )
    }

    @Test
    fun jdkStreamingCancelBeforeResponseClosesStream() = runTest {
        val client = FakeHttpClient()
        client.deferSend = true
        var streamClosed = false
        val stream = object : ByteArrayInputStream("{}".encodeToByteArray()) {
            override fun close() {
                streamClosed = true
                super.close()
            }
        }
        val transport = JdkHttpTransport(client)
        val pending = async {
            transport.executeStreaming(
                HttpRequestData("POST", "http://127.0.0.1/graphql", emptyMap(), body = "{}"),
            )
        }
        runCurrent()
        pending.cancel()
        runCurrent()
        // Response arrives after cancellation: stream must be closed,
        // not leaked.
        client.pendingSend!!.complete(
            FakeHttpResponse(stream, client.pendingRequest!!),
        )
        runCurrent()
        assertTrue(pending.isCancelled)
        assertTrue(streamClosed, "streaming response stream leaked on cancel")
    }

    @Test
    fun jdkWebSocketConnectCancelAbortsLateSocket() = runBlocking {
        val client = FakeHttpClient()
        val connector = JdkWebSocketConnector(client)
        val pending = async {
            connector.connect("ws://127.0.0.1/graphql", emptyMap())
        }
        delay(50)
        pending.cancel()
        assertFailsWith<kotlinx.coroutines.CancellationException> { pending.await() }
        // Handshake completes after cancellation: socket aborted.
        client.pendingConnect!!.complete(client.fakeSocket)
        delay(50)
        assertTrue(client.fakeSocket.aborted, "late socket leaked on connect cancel")
    }
}
