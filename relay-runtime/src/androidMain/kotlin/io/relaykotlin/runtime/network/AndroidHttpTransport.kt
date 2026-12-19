package io.relaykotlin.runtime.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Zero-dependency Android [HttpTransport] backed by `java.net.HttpURLConnection`
 * (compatible with Android API 24+ without requiring `java.net.http`).
 * Reports status/headers via [execute]; [post] keeps the legacy
 * throw-on-non-2xx behavior for direct callers.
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

    override suspend fun execute(request: HttpRequestData): HttpResponseData =
        withContext(Dispatchers.IO) {
            val conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
                requestMethod = request.method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                for ((k, v) in request.headers) {
                    setRequestProperty(k, v)
                }
                request.multipartContentType?.let { setRequestProperty("Content-Type", it) }
            }
            try {
                val payload = request.multipartBody ?: request.body?.toByteArray(Charsets.UTF_8)
                if (payload != null) {
                    conn.doOutput = true
                    conn.outputStream.use { os -> os.write(payload) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val headers = conn.headerFields
                    .filterKeys { it != null }
                    .mapKeys { it.key!! }
                HttpResponseData(status = code, headers = headers, body = text)
            } finally {
                conn.disconnect()
            }
        }

    /**
     * True streaming (parity item 23): headers return immediately; body
     * bytes are emitted in chunks as they arrive. Cancelling collection
     * disconnects. Note the read timeout applies per read, so a slow
     * incremental stream must deliver chunks within [readTimeoutMs].
     */
    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        class Opened(
            val connection: HttpURLConnection,
            val code: Int,
            val headers: Map<String, List<String>>,
            val stream: java.io.InputStream?,
        )
        val opened = withContext(Dispatchers.IO) {
            val conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
                requestMethod = request.method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                for ((k, v) in request.headers) {
                    setRequestProperty(k, v)
                }
                request.multipartContentType?.let { setRequestProperty("Content-Type", it) }
            }
            val payload = request.multipartBody ?: request.body?.toByteArray(Charsets.UTF_8)
            if (payload != null) {
                conn.doOutput = true
                conn.outputStream.use { os -> os.write(payload) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val headers = conn.headerFields
                .filterKeys { it != null }
                .mapKeys { it.key!! }
            Opened(conn, code, headers, stream)
        }
        val connection = opened.connection
        val input = opened.stream
        val body = flow {
            try {
                if (input != null) {
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = withContext(Dispatchers.IO) { input.read(buffer) }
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
