package io.relaykotlin.runtime.network

import kotlinx.coroutines.Dispatchers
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
class JdkHttpTransport(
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

    override suspend fun execute(request: HttpRequestData): HttpResponseData =
        withContext(Dispatchers.IO) {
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
            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            HttpResponseData(
                status = response.statusCode(),
                headers = response.headers().map(),
                body = response.body(),
            )
        }
}
