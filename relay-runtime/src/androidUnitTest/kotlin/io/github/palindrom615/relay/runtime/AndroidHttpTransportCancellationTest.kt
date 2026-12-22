package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.AndroidHttpTransport
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop7 item 6 (loop5 L5-5 remainder): Android transport cancellation
 * wiring, unit-level and socket-free. A fake [HttpURLConnection]
 * (injected via the internal `connectionOpener` seam) blocks in
 * `getResponseCode()` / body `read()` until the transport's
 * `invokeOnCancellation` handler disconnects / closes the stream, so
 * these tests prove the wiring on the host JVM (androidUnitTest).
 *
 * Note the fake's `disconnect()` deliberately does NOT close the body
 * stream: the execute/streaming-read tests therefore also prove the
 * transport closes the stream itself, since `disconnect()` alone is
 * not guaranteed to unblock a parked read.
 *
 * Device-only remainder (not provable here): whether Android's
 * `HttpURLConnection` implementation actually tears the socket down
 * promptly on `disconnect()`/stream-close mid-read or mid-TLS-
 * handshake, and OkHttp's Android dispatcher/socket behavior (the
 * shared OkHttp cancellation tests in `:relay-network-okhttp`
 * jvmAndroidTest cover the same wiring for both variants). Those
 * need a device/emulator run; connect/read timeouts are the backstop.
 */
class AndroidHttpTransportCancellationTest {

    private val request = HttpRequestData(
        "POST", "http://localhost/graphql", emptyMap(), body = "{}",
    )

    /** Body stream whose read blocks until [close] is called. */
    private class BlockingInputStream : InputStream() {
        val readEntered = CountDownLatch(1)
        private val closedLatch = CountDownLatch(1)
        val closeCount = AtomicInteger(0)

        override fun read(): Int = read(ByteArray(1), 0, 1)

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            readEntered.countDown()
            if (!closedLatch.await(10, TimeUnit.SECONDS)) {
                throw IOException("read was not unblocked by stream close")
            }
            throw IOException("stream closed")
        }

        override fun close() {
            closeCount.incrementAndGet()
            closedLatch.countDown()
        }
    }

    private class FakeConnection(
        url: URL,
        val stream: BlockingInputStream,
        private val blockResponseCode: Boolean = false,
    ) : HttpURLConnection(url) {
        val disconnectCount = AtomicInteger(0)
        val responseCodeEntered = CountDownLatch(1)
        private val disconnectLatch = CountDownLatch(1)

        override fun connect() = Unit

        override fun disconnect() {
            disconnectCount.incrementAndGet()
            disconnectLatch.countDown()
            // Deliberately does not close [stream] (see class doc).
        }

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int {
            responseCodeEntered.countDown()
            if (blockResponseCode) {
                if (!disconnectLatch.await(10, TimeUnit.SECONDS)) {
                    throw IOException("connect was not unblocked by disconnect")
                }
                throw IOException("disconnected")
            }
            return 200
        }

        override fun getInputStream(): InputStream = stream

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

        override fun getHeaderFields(): Map<String, List<String>> =
            mapOf("Content-Type" to listOf("application/json"))
    }

    private fun transportWith(conn: FakeConnection): AndroidHttpTransport =
        AndroidHttpTransport().apply {
            connectionOpener = { conn }
        }

    private suspend fun awaitCondition(description: String, condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) {
                Thread.sleep(5)
            }
        }
        assertTrue(condition(), description)
    }

    @Test
    fun executeCancellationClosesStreamAndDisconnects() = runBlocking {
        val stream = BlockingInputStream()
        val conn = FakeConnection(URL(request.url), stream)
        val job = async(Dispatchers.Default) {
            transportWith(conn).execute(request)
        }
        assertTrue(
            stream.readEntered.await(5, TimeUnit.SECONDS),
            "body read must start",
        )
        job.cancel()
        assertFailsWith<CancellationException> {
            withTimeout(5_000) { job.await() }
        }
        // The caller resumes as soon as cancellation is delivered; the
        // invokeOnCancellation handler runs on the cancelling thread,
        // so close/disconnect must be observed promptly after.
        awaitCondition("cancellation must close the response stream") {
            stream.closeCount.get() > 0
        }
        awaitCondition("cancellation must disconnect the connection") {
            conn.disconnectCount.get() > 0
        }
    }

    @Test
    fun executeCancellationDuringConnectDisconnects() = runBlocking {
        val stream = BlockingInputStream()
        val conn = FakeConnection(URL(request.url), stream, blockResponseCode = true)
        val job = async(Dispatchers.Default) {
            transportWith(conn).execute(request)
        }
        assertTrue(
            conn.responseCodeEntered.await(5, TimeUnit.SECONDS),
            "connect must start",
        )
        job.cancel()
        assertFailsWith<CancellationException> {
            withTimeout(5_000) { job.await() }
        }
        awaitCondition("cancellation during connect must disconnect") {
            conn.disconnectCount.get() > 0
        }
    }

    @Test
    fun streamingReadCancellationClosesStreamAndDisconnects() = runBlocking {
        val stream = BlockingInputStream()
        val conn = FakeConnection(URL(request.url), stream)
        val streaming = transportWith(conn).executeStreaming(request)
        val job = async(Dispatchers.Default) { streaming.body.toList() }
        assertTrue(
            stream.readEntered.await(5, TimeUnit.SECONDS),
            "streaming read must start",
        )
        job.cancel()
        assertFailsWith<CancellationException> {
            withTimeout(5_000) { job.await() }
        }
        // The flow's finally block cannot run until the blocked read
        // returns, and the read only returns once the stream is
        // closed -- so observing the close proves the cancellation
        // handler (not just cleanup) fired.
        awaitCondition("cancelling collection must close the stream") {
            stream.closeCount.get() > 0
        }
        awaitCondition("cancelling collection must disconnect") {
            conn.disconnectCount.get() > 0
        }
    }

    @Test
    fun streamingCancellationDuringConnectDisconnects() = runBlocking {
        val stream = BlockingInputStream()
        val conn = FakeConnection(URL(request.url), stream, blockResponseCode = true)
        val job = async(Dispatchers.Default) {
            transportWith(conn).executeStreaming(request)
        }
        assertTrue(
            conn.responseCodeEntered.await(5, TimeUnit.SECONDS),
            "connect must start",
        )
        job.cancel()
        assertFailsWith<CancellationException> {
            withTimeout(5_000) { job.await() }
        }
        awaitCondition("cancellation during connect must disconnect") {
            conn.disconnectCount.get() > 0
        }
    }
}
