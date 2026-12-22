package io.github.palindrom615.relay.runtime.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Zero-dependency JVM [HttpTransport] backed by `java.net.http.HttpClient`.
 * Reports status/headers via [execute]; [post] keeps the legacy
 * throw-on-non-2xx behavior for direct callers.
 *
 * Cancellation (loop5 L5-5): requests run via `sendAsync`; cancelling
 * the calling coroutine cancels the underlying future, and cancelling
 * streaming collection closes the body stream so a blocked read exits
 * instead of waiting for the next chunk. [requestTimeoutMs], when set,
 * is passed to `HttpRequest.timeout` (the JDK client otherwise has no
 * request timeout; connect timeout stays a `HttpClient.Builder`
 * setting on the supplied [client]).
 */
public class JdkHttpTransport(
    private val client: HttpClient = HttpClient.newHttpClient(),
    private val requestTimeoutMs: Long? = null,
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
        // Honor the requested method (loop8): a non-GET/POST method
        // was silently sent as POST before.
        val method = request.method.uppercase()
        when {
            method == "GET" -> builder.GET()
            request.multipartBody != null -> builder.method(
                method,
                HttpRequest.BodyPublishers.ofByteArray(request.multipartBody),
            )
            request.body != null || method == "POST" -> builder.method(
                method,
                HttpRequest.BodyPublishers.ofString(request.body.orEmpty()),
            )
            else -> builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        for ((k, v) in request.headers) {
            // The multipart content type (with boundary) is set after
            // the headers and must be the only Content-Type (loop8):
            // builder.header appends, so a user "content-type" would
            // otherwise ride along as a second value.
            if (request.multipartBody != null && k.equals("Content-Type", ignoreCase = true)) {
                continue
            }
            builder.header(k, v)
        }
        request.multipartContentType?.let { builder.header("Content-Type", it) }
        requestTimeoutMs?.let { builder.timeout(Duration.ofMillis(it)) }
        return builder.build()
    }

    private suspend fun <T> sendCancellable(
        request: HttpRequestData,
        handler: HttpResponse.BodyHandler<T>,
        onAbandoned: (T) -> Unit = {},
    ): HttpResponse<T> = suspendCancellableCoroutine { cont ->
        val future = client.sendAsync(buildRequest(request), handler)
        cont.invokeOnCancellation { future.cancel(true) }
        future.whenComplete { response, error ->
            if (error != null) {
                // Preserve the blocking-send exception shape (IOException,
                // HttpTimeoutException) instead of CompletionException.
                val cause = (error as? java.util.concurrent.CompletionException)?.cause
                if (cont.isActive) cont.resumeWithException(cause ?: error)
            } else if (!cont.isActive) {
                // Cancelled just as the response arrived (loop8):
                // resuming would be a no-op and the body (a live
                // stream for executeStreaming) would leak. Dispose
                // of it here, mirroring the Android transport guard.
                runCatching { onAbandoned(response.body()) }
            } else {
                cont.resume(response)
            }
        }
    }

    override suspend fun execute(request: HttpRequestData): HttpResponseData {
        val response = sendCancellable(request, HttpResponse.BodyHandlers.ofString())
        return HttpResponseData(
            status = response.statusCode(),
            headers = response.headers().map(),
            body = response.body(),
        )
    }

    /**
     * True streaming (parity item 23): headers return immediately; body
     * bytes are emitted in chunks as they arrive. Cancelling the
     * initial request cancels the future; cancelling collection
     * closes the body stream, unblocking a pending read (loop5 L5-5).
     */
    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        val response = sendCancellable(
            request,
            HttpResponse.BodyHandlers.ofInputStream(),
            onAbandoned = { stream -> runCatching { stream.close() } },
        )
        val stream = response.body()
        val body = flow {
            try {
                val buffer = ByteArray(8192)
                while (true) {
                    val read: Int = runBlockingCancellable(
                        Dispatchers.IO,
                        onCancel = { runCatching { stream.close() } },
                    ) {
                        stream.read(buffer)
                    }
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
