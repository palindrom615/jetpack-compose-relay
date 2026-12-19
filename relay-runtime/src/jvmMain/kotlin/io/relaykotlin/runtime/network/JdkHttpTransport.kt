package io.relaykotlin.runtime.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Zero-dependency JVM [HttpTransport] backed by `java.net.http.HttpClient`.
 * Reports status/headers via [execute]; [post] keeps the legacy
 * throw-on-non-2xx behavior for direct callers.
 */
public class JdkHttpTransport(
    private val client: HttpClient = HttpClient.newHttpClient(),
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

    private fun buildRequest(request: HttpRequestData): HttpRequest {
        val builder = HttpRequest.newBuilder().uri(URI.create(request.url))
        when {
            request.method == "GET" -> builder.GET()
            request.multipartBody != null -> builder.POST(
                HttpRequest.BodyPublishers.ofByteArray(request.multipartBody),
            )
            else -> builder.POST(
                HttpRequest.BodyPublishers.ofString(request.body.orEmpty()),
            )
        }
        for ((k, v) in request.headers) {
            builder.header(k, v)
        }
        request.multipartContentType?.let { builder.header("Content-Type", it) }
        return builder.build()
    }

    override suspend fun execute(request: HttpRequestData): HttpResponseData =
        withContext(Dispatchers.IO) {
            val response = client.send(buildRequest(request), HttpResponse.BodyHandlers.ofString())
            HttpResponseData(
                status = response.statusCode(),
                headers = response.headers().map(),
                body = response.body(),
            )
        }

    /**
     * True streaming (parity item 23): headers return immediately; body
     * bytes are emitted in chunks as they arrive. Cancelling collection
     * closes the body stream.
     */
    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        val response = withContext(Dispatchers.IO) {
            client.send(buildRequest(request), HttpResponse.BodyHandlers.ofInputStream())
        }
        val stream = response.body()
        val body = flow {
            try {
                val buffer = ByteArray(8192)
                while (true) {
                    val read = withContext(Dispatchers.IO) { stream.read(buffer) }
                    if (read < 0) break
                    if (read > 0) emit(buffer.copyOf(read))
                }
            } finally {
                runCatching { stream.close() }
            }
        }
        return HttpStreamingResponse(
            status = response.statusCode(),
            headers = response.headers().map(),
            body = body,
            close = { runCatching { stream.close() } },
        )
    }
}
