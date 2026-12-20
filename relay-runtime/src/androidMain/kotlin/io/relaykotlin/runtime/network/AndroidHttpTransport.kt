package io.relaykotlin.runtime.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Zero-dependency Android [HttpTransport] backed by `java.net.HttpURLConnection`
 * (compatible with Android API 24+ without requiring `java.net.http`).
 * Reports status/headers via [execute]; [post] keeps the legacy
 * throw-on-non-2xx behavior for direct callers.
 *
 * Cancellation (loop5 L5-5): cancelling the calling coroutine
 * disconnects the connection (and closes the response stream while
 * streaming), so a blocked connect/read exits instead of waiting for
 * [readTimeoutMs]. Timeouts: [connectTimeoutMs] / [readTimeoutMs] map
 * to `HttpURLConnection` connect/read timeouts (read applies per read,
 * so a slow incremental stream must deliver chunks within it).
 */
public class AndroidHttpTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
) : HttpTransport {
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
        (URL(request.url).openConnection() as HttpURLConnection).apply {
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
        return try {
            runBlockingCancellable(Dispatchers.IO, onCancel = { conn.disconnect() }) {
                writePayload(conn, request)
                val code = conn.responseCode
                val text = responseStream(conn, code)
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
        val opened = try {
            runBlockingCancellable(Dispatchers.IO, onCancel = { conn.disconnect() }) {
                writePayload(conn, request)
                val code = conn.responseCode
                Opened(conn, code, responseHeaders(conn), responseStream(conn, code))
            }
        } catch (e: Throwable) {
            conn.disconnect()
            throw e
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
