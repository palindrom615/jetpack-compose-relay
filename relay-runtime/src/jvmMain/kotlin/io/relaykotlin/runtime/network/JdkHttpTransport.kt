package io.relaykotlin.runtime.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Zero-dependency JVM/Android [HttpTransport] backed by `java.net.http.HttpClient`.
 */
class JdkHttpTransport(
    private val client: HttpClient = HttpClient.newHttpClient(),
) : HttpTransport {
    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String = withContext(Dispatchers.IO) {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .POST(HttpRequest.BodyPublishers.ofString(body))
        for ((k, v) in headers) {
            builder.header(k, v)
        }
        val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw RuntimeException("GraphQL HTTP ${response.statusCode()}: ${response.body()}")
        }
        response.body()
    }
}
