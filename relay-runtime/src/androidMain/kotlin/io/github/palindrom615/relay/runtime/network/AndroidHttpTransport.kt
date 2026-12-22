package io.github.palindrom615.relay.runtime.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-dependency Android [HttpTransport] backed by `java.net.HttpURLConnection`
 * (compatible with Android API 24+ without requiring `java.net.http`).
 * Reports status/headers via [execute]; [post] keeps the legacy
 * throw-on-non-2xx behavior for direct callers.
 *
 * Cancellation (loop5 L5-5): cancelling the calling coroutine
 * disconnects the connection and closes the response stream (both in
 * [execute] and while streaming), so a blocked connect/read exits
 * instead of waiting for [readTimeoutMs]. Closing the stream matters:
 * `disconnect()` alone is not guaranteed to unblock a thread already
 * parked in a body read. Timeouts: [connectTimeoutMs] /
 * [readTimeoutMs] map to `HttpURLConnection` connect/read timeouts
 * (read applies per read, so a slow incremental stream must deliver
 * chunks within it).
 *
 * For OkHttp on Android use `OkHttpTransport` /
 * `OkHttpRelayNetwork.create` from `:relay-network-okhttp` (loop7;
 * relay-runtime itself carries no OkHttp dependency).
 *
 * Test coverage / device-only remainder (loop7 item 6): the
 * `invokeOnCancellation` wiring (cancel -> stream close +
 * disconnect, incl. cancel during the initial connect and during a
 * streaming body read) is unit-tested socket-free against a fake
 * [HttpURLConnection] in `AndroidHttpTransportCancellationTest`
 * (androidUnitTest, host JVM). What host tests cannot prove is the
 * platform behavior underneath: whether Android's
 * `HttpURLConnection` implementation actually tears the socket down
 * promptly on `disconnect()`/stream-close mid-read or mid-TLS-
 * handshake, and OkHttp's Android dispatcher/socket behavior for the
 * `:relay-network-okhttp` variant. Those remain device/emulator-only
 * checks; the read/connect timeouts above are the backstop if a
 * platform teardown stalls.
 */
public class AndroidHttpTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
) : HttpTransport {
    /**
     * Test seam (loop7 item 6): lets androidUnitTest substitute a
     * fake [HttpURLConnection] so cancellation wiring is testable
     * socket-free on the host JVM. Internal, not public API.
     */
    internal var connectionOpener: (String) -> HttpURLConnection =
        { url -> URL(url).openConnection() as HttpURLConnection }

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String {
        val response = execute(HttpRequestData("POST", url, headers, body = body))
        val status = response.status
        if (status != null && status !in 200..299) {
            throw GraphQLHttpException(status, response.headers, response.body)
        }
        return response.body
    }

    private fun openConnection(request: HttpRequestData): HttpURLConnection =
        connectionOpener(request.url).apply {
            requestMethod = request.method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            for ((k, v) in request.headers) {
                setRequestProperty(k, v)
            }
            request.multipartContentType?.let { setRequestProperty("Content-Type", it) }
        }

    private fun writePayload(conn: HttpURLConnection, request: HttpRequestData) {
        val payload = request.multipartBody ?: request.body?.toByteArray(Charsets.UTF_8)
        if (payload != null) {
            conn.doOutput = true
            conn.outputStream.use { os -> os.write(payload) }
        }
    }

    private fun responseStream(conn: HttpURLConnection, code: Int): InputStream? =
        if (code in 200..299) conn.inputStream else conn.errorStream

    private fun responseHeaders(conn: HttpURLConnection): Map<String, List<String>> =
        conn.headerFields
            .filterKeys { it != null }
            .mapKeys { it.key!! }

    override suspend fun execute(request: HttpRequestData): HttpResponseData {
        val conn = openConnection(request)
        // Loop7 item 6: track the response stream so cancellation can
        // close it, not just disconnect (disconnect alone may leave a
        // parked body read blocked until readTimeoutMs). The
        // cancelled flag closes the race where cancellation lands
        // between obtaining the stream and publishing it here.
        val activeStream = AtomicReference<InputStream?>(null)
        val cancelled = AtomicBoolean(false)
        return try {
            runBlockingCancellable(
                Dispatchers.IO,
                onCancel = {
                    cancelled.set(true)
                    runCatching { activeStream.get()?.close() }
                    conn.disconnect()
                },
            ) {
                writePayload(conn, request)
                val code = conn.responseCode
                val stream = responseStream(conn, code)
                activeStream.set(stream)
                if (cancelled.get()) {
                    runCatching { stream?.close() }
                }
                val text = stream
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpResponseData(status = code, headers = responseHeaders(conn), body = text)
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * True streaming (parity item 23): headers return immediately; body
     * bytes are emitted in chunks as they arrive. Cancelling the
     * initial request or collection disconnects and closes the stream,
     * unblocking a pending read (loop5 L5-5).
     */
    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        class Opened(
            val connection: HttpURLConnection,
            val code: Int,
            val headers: Map<String, List<String>>,
            val stream: InputStream?,
        )
        val conn = openConnection(request)
        val cancelled = AtomicBoolean(false)
        val opened = try {
            runBlockingCancellable(
                Dispatchers.IO,
                onCancel = {
                    cancelled.set(true)
                    conn.disconnect()
                },
            ) {
                writePayload(conn, request)
                val code = conn.responseCode
                val stream = responseStream(conn, code)
                if (cancelled.get()) {
                    // Caller already cancelled (its continuation threw
                    // CancellationException); don't leak the stream
                    // from this detached block.
                    runCatching { stream?.close() }
                    conn.disconnect()
                }
                Opened(conn, code, responseHeaders(conn), stream)
            }
        } catch (e: Throwable) {
            conn.disconnect()
            throw e
        }
        if (cancelled.get()) {
            // Cancellation landed while the initial request was in
            // flight but disconnect() did not stop it completing:
            // do not hand a live stream to a cancelled caller.
            runCatching { opened.stream?.close() }
            conn.disconnect()
            throw CancellationException("executeStreaming cancelled during connect")
        }
        val connection = opened.connection
        val input = opened.stream
        val body = flow {
            try {
                if (input != null) {
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read: Int = runBlockingCancellable(
                            Dispatchers.IO,
                            onCancel = {
                                runCatching { input.close() }
                                connection.disconnect()
                            },
                        ) {
                            input.read(buffer)
                        }
                        if (read < 0) break
                        if (read > 0) emit(buffer.copyOf(read))
                    }
                }
            } finally {
                runCatching { input?.close() }
                connection.disconnect()
            }
        }
        return HttpStreamingResponse(
            status = opened.code,
            headers = opened.headers,
            body = body,
            close = {
                runCatching { input?.close() }
                connection.disconnect()
            },
        )
    }
}
