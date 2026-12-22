package io.github.palindrom615.relay.network.okhttp

import io.github.palindrom615.relay.runtime.network.HttpRequestData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop5 L5-5: OkHttp transport cancellation/timeout propagation,
 * socket-free via interceptors that block until the call is cancelled
 * (the local-HTTP-server test in [OkHttpRelayNetworkTest] cannot run
 * where loopback TCP is blocked).
 *
 * Loop7 item 6: this file lives in `jvmAndroidTest`, so the same
 * tests run on the JVM test task and the Android host unit-test task
 * against the one shared `jvmAndroidMain` implementation -- that is
 * the unit-level coverage for the Android variant's
 * `invokeOnCancellation` -> `Call.cancel()` wiring. Device-only
 * remainder: actual socket teardown timing through OkHttp's Android
 * dispatcher/platform (and Android `HttpURLConnection` behavior for
 * `AndroidHttpTransport`, covered socket-free in relay-runtime's
 * `AndroidHttpTransportCancellationTest`) needs a device/emulator.
 */
class OkHttpTransportCancellationTest {

    private val request = HttpRequestData(
        "POST", "http://localhost/graphql", emptyMap(), body = "{}",
    )

    @Test
    fun executeCancellationCancelsCall() = runBlocking {
        val entered = CountDownLatch(1)
        val sawCancel = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                entered.countDown()
                while (!chain.call().isCanceled()) {
                    Thread.sleep(5)
                }
                sawCancel.set(true)
                throw IOException("Canceled")
            }
            .build()
        val job = async(Dispatchers.Default) { OkHttpTransport(client).execute(request) }
        assertTrue(entered.await(5, TimeUnit.SECONDS), "interceptor must run")
        job.cancel()
        assertFailsWith<CancellationException> { withTimeout(5_000) { job.await() } }
        // The caller resumes as soon as cancellation is delivered; the
        // interceptor thread observes the cancelled call asynchronously.
        withTimeout(5_000) { while (!sawCancel.get()) Thread.sleep(5) }
        assertTrue(sawCancel.get(), "cancelling the coroutine must cancel the call")
    }

    @Test
    fun streamingReadCancellationCancelsCallAndClosesBody() = runBlocking {
        val readEntered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val blockingSource = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                readEntered.countDown()
                closed.await(10, TimeUnit.SECONDS)
                throw IOException("source closed")
            }
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() {
                closed.countDown()
            }
        }
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        blockingSource.buffer()
                            .asResponseBody("application/json".toMediaType(), -1),
                    )
                    .build()
            }
            .build()
        val streaming = OkHttpTransport(client).executeStreaming(request)
        val job = async(Dispatchers.Default) { streaming.body.toList() }
        assertTrue(readEntered.await(5, TimeUnit.SECONDS), "read must start")
        job.cancel()
        assertFailsWith<CancellationException> { withTimeout(5_000) { job.await() } }
        assertEquals(0L, closed.count, "cancellation must close the response body")
    }

    @Test
    fun timeoutsOverrideClientConfiguration() = runBlocking {
        var connectMs = -1
        var readMs = -1
        var callTimeoutNanos = -1L
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                connectMs = chain.connectTimeoutMillis()
                readMs = chain.readTimeoutMillis()
                callTimeoutNanos = chain.call().timeout().timeoutNanos()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        Buffer().writeUtf8("""{"data":{}}""")
                            .asResponseBody("application/json".toMediaType(), -1),
                    )
                    .build()
            }
            .build()
        val transport = OkHttpTransport(
            client,
            connectTimeoutMs = 111,
            readTimeoutMs = 222,
            callTimeoutMs = 333,
        )
        val response = transport.execute(request)
        assertEquals(200, response.status)
        assertEquals(111, connectMs)
        assertEquals(222, readMs)
        assertEquals(333_000_000L, callTimeoutNanos)
    }
}
