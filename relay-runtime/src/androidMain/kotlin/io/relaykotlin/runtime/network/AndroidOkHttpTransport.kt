package io.relaykotlin.runtime.network

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * OkHttp-backed [HttpTransport] for Android (loop5 L5-4). Mirrors
 * `OkHttpTransport` in the `relay-network-okhttp` module, which is a
 * JVM artifact (`kotlin("jvm")`) an Android app cannot depend on for
 * its Android variant, so the Android transport lives in `androidMain`
 * next to [AndroidOkHttpWebSocketConnector] with an `androidMain`-only
 * OkHttp dependency. Reports status/headers via [execute] (GET and
 * multipart upload included); [post] keeps the legacy
 * throw-on-non-2xx behavior for direct callers.
 */
public class AndroidOkHttpTransport(
    client: OkHttpClient = OkHttpClient(),
    connectTimeoutMs: Long? = null,
    readTimeoutMs: Long? = null,
    private val callTimeoutMs: Long? = null,
) : HttpTransport {
    /**
     * [connectTimeoutMs]/[readTimeoutMs], when set, override the
     * supplied client's timeouts on a derived client (shared pool and
     * dispatcher); [callTimeoutMs] caps the whole exchange including
     * streaming body download, per call. Null keeps the client's own
     * configuration (OkHttp defaults: 10s connect/read/write, no call
     * timeout). Cancelling the calling coroutine cancels the OkHttp
     * call, including during streaming body reads (loop5 L5-5).
     */
    private val client: OkHttpClient =
        if (connectTimeoutMs == null && readTimeoutMs == null) {
            client
        } else {
            client.newBuilder().apply {
                connectTimeoutMs?.let { connectTimeout(it, TimeUnit.MILLISECONDS) }
                readTimeoutMs?.let { readTimeout(it, TimeUnit.MILLISECONDS) }
            }.build()
        }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun newCall(request: HttpRequestData): okhttp3.Call =
        client.newCall(buildRequest(request)).also { call ->
            callTimeoutMs?.let { call.timeout().timeout(it, TimeUnit.MILLISECONDS) }
        }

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

    private fun buildRequest(request: HttpRequestData): Request {
        val reqBuilder = Request.Builder().url(request.url)
        when {
            request.method == "GET" -> reqBuilder.get()
            request.multipartBody != null -> reqBuilder.post(
                request.multipartBody!!.toRequestBody(
                    (request.multipartContentType ?: "multipart/form-data").toMediaType(),
                ),
            )
            else -> reqBuilder.post(request.body.orEmpty().toRequestBody(jsonMediaType))
        }
        for ((k, v) in request.headers) {
            reqBuilder.header(k, v)
        }
        return reqBuilder.build()
    }

    override suspend fun execute(request: HttpRequestData): HttpResponseData {
        val call = newCall(request)
        return runBlockingCancellable(Dispatchers.IO, onCancel = { call.cancel() }) {
            call.execute().use { resp ->
                HttpResponseData(
                    status = resp.code,
                    headers = resp.headers.toMultimap(),
                    body = resp.body?.string().orEmpty(),
                )
            }
        }
    }

    /**
     * True streaming (parity item 23): returns as soon as response headers
     * arrive; body bytes are read and emitted in chunks as they download,
     * so incremental `multipart/mixed` parts publish before the whole
     * body arrives. Cancelling the initial request cancels the call;
     * cancelling collection cancels the call and closes the response,
     * unblocking a pending body read (loop5 L5-5).
     */
    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        val call = newCall(request)
        val resp = runBlockingCancellable(Dispatchers.IO, onCancel = { call.cancel() }) {
            call.execute()
        }
        val body: Flow<ByteArray> = flow {
            try {
                val source = resp.body?.source()
                if (source != null) {
                    val buf = ByteArray(8192)
                    while (true) {
                        val chunk = runBlockingCancellable(
                            Dispatchers.IO,
                            onCancel = {
                                call.cancel()
                                resp.close()
                            },
                        ) {
                            val n = source.read(buf)
                            if (n < 0) null else buf.copyOf(n)
                        } ?: break
                        if (chunk.isNotEmpty()) emit(chunk)
                    }
                }
            } finally {
                resp.close()
            }
        }
        return HttpStreamingResponse(
            status = resp.code,
            headers = resp.headers.toMultimap(),
            body = body,
            close = {
                call.cancel()
                resp.close()
            },
        )
    }
}
