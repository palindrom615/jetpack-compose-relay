package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.JdkHttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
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
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop5 L5-5: JDK transport cancellation/timeout propagation, socket-free
 * via a fake [HttpClient] whose `sendAsync` futures the test controls.
 */
class JdkHttpTransportCancellationTest {

    private class FakeResponse<T>(
        private val request: HttpRequest,
        private val bodyValue: T,
    ) : HttpResponse<T> {
        override fun statusCode(): Int = 200
        override fun request(): HttpRequest = request
        override fun previousResponse(): Optional<HttpResponse<T>> = Optional.empty()
        override fun headers(): HttpHeaders =
            HttpHeaders.of(mapOf("Content-Type" to listOf("application/json"))) { _, _ -> true }
        override fun body(): T = bodyValue
        override fun sslSession(): Optional<SSLSession> = Optional.empty()
        override fun uri(): URI = request.uri()
        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
    }

    private class FakeHttpClient(
        private val handler: (HttpRequest) -> CompletableFuture<*>,
    ) : HttpClient() {
        @Volatile var lastRequest: HttpRequest? = null

        @Suppress("UNCHECKED_CAST")
        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> {
            lastRequest = request
            return handler(request) as CompletableFuture<HttpResponse<T>>
        }

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = sendAsync(request, responseBodyHandler)

        override fun <T> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> = throw UnsupportedOperationException("sendAsync only")

        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()
        override fun connectTimeout(): Optional<Duration> = Optional.empty()
        override fun followRedirects(): Redirect = Redirect.NEVER
        override fun proxy(): Optional<ProxySelector> = Optional.empty()
        override fun sslContext(): SSLContext = SSLContext.getDefault()
        override fun sslParameters(): SSLParameters = SSLParameters()
        override fun authenticator(): Optional<Authenticator> = Optional.empty()
        override fun version(): Version = Version.HTTP_1_1
        override fun executor(): Optional<Executor> = Optional.empty()
        override fun newWebSocketBuilder(): WebSocket.Builder =
            throw UnsupportedOperationException("no websockets")
    }

    private val request = HttpRequestData(
        "POST", "https://example.com/graphql", emptyMap(), body = "{}",
    )

    @Test
    fun executeCancellationCancelsFuture() = runBlocking {
        val future = CompletableFuture<HttpResponse<String>>()
        val client = FakeHttpClient { future }
        val transport = JdkHttpTransport(client)
        val job = async(Dispatchers.Default) { transport.execute(request) }
        // Wait until sendAsync was invoked.
        withTimeout(5_000) { while (client.lastRequest == null) Thread.sleep(1) }
        job.cancel()
        assertFailsWith<CancellationException> { withTimeout(5_000) { job.await() } }
        assertTrue(future.isCancelled, "cancelling the coroutine must cancel the future")
    }

    @Test
    fun executeUnwrapsCompletionException() = runBlocking {
        val future = CompletableFuture<HttpResponse<String>>()
        future.completeExceptionally(CompletionException(IOException("boom")))
        val transport = JdkHttpTransport(FakeHttpClient { future })
        val error = assertFailsWith<IOException> { transport.execute(request) }
        assertEquals("boom", error.message)
    }

    @Test
    fun requestTimeoutAppliedWhenConfigured() = runBlocking {
        val client = FakeHttpClient { req ->
            CompletableFuture.completedFuture(FakeResponse(req, """{"data":{}}"""))
        }
        JdkHttpTransport(client, requestTimeoutMs = 1_234).execute(request)
        assertEquals(Duration.ofMillis(1_234), client.lastRequest!!.timeout().orElse(null))

        JdkHttpTransport(client).execute(request)
        assertTrue(client.lastRequest!!.timeout().isEmpty, "no timeout by default")
    }

    @Test
    fun streamingReadCancellationClosesStream() = runBlocking {
        val readEntered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val blockingStream = object : InputStream() {
            override fun read(): Int = read(ByteArray(1), 0, 1)
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                readEntered.countDown()
                // Block until close() releases us, like a slow socket.
                closed.await(10, TimeUnit.SECONDS)
                throw IOException("stream closed")
            }
            override fun close() {
                closed.countDown()
            }
        }
        val client = FakeHttpClient { req ->
            CompletableFuture.completedFuture(FakeResponse(req, blockingStream))
        }
        val transport = JdkHttpTransport(client)
        val streaming = transport.executeStreaming(request)
        val job = async(Dispatchers.Default) { streaming.body.toList() }
        assertTrue(readEntered.await(5, TimeUnit.SECONDS), "read must start")
        job.cancel()
        assertFailsWith<CancellationException> { withTimeout(5_000) { job.await() } }
        assertEquals(0L, closed.count, "cancellation must close the body stream")
    }
}
