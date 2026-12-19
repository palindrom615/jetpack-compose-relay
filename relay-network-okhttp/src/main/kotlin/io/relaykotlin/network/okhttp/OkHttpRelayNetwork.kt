package io.relaykotlin.network.okhttp

import io.relaykotlin.runtime.network.GraphQLHttpException
import io.relaykotlin.runtime.network.GraphQLWsSubscriptionClient
import io.relaykotlin.runtime.network.HttpGraphQLNetwork
import io.relaykotlin.runtime.network.HttpRequestData
import io.relaykotlin.runtime.network.HttpResponseData
import io.relaykotlin.runtime.network.HttpStreamingResponse
import io.relaykotlin.runtime.network.HttpTransport
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.network.PersistedQueryMode
import io.relaykotlin.runtime.network.WebSocketConnector
import io.relaykotlin.runtime.network.WebSocketSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * OkHttp-backed [HttpTransport] for Android and JVM GraphQL HTTP requests.
 * Reports status/headers via [execute] (GET and multipart upload included);
 * [post] keeps the legacy throw-on-non-2xx behavior for direct callers.
 */
public class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient(),
) : HttpTransport {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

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

    override suspend fun execute(request: HttpRequestData): HttpResponseData =
        withContext(Dispatchers.IO) {
            client.newCall(buildRequest(request)).execute().use { resp ->
                HttpResponseData(
                    status = resp.code,
                    headers = resp.headers.toMultimap(),
                    body = resp.body?.string().orEmpty(),
                )
            }
        }

    /**
     * True streaming (parity item 23): returns as soon as response headers
     * arrive; body bytes are read and emitted in chunks as they download,
     * so incremental `multipart/mixed` parts publish before the whole
     * body arrives. Cancelling collection closes the response.
     */
    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        val resp = withContext(Dispatchers.IO) {
            client.newCall(buildRequest(request)).execute()
        }
        val body = flow {
            try {
                val source = resp.body?.source()
                if (source != null) {
                    val buf = ByteArray(8192)
                    while (true) {
                        val chunk = withContext(Dispatchers.IO) {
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
            close = { resp.close() },
        )
    }
}

/**
 * OkHttp-backed [WebSocketConnector] for `graphql-ws` subscriptions on Android and JVM.
 */
public class OkHttpWebSocketConnector(
    private val client: OkHttpClient = OkHttpClient(),
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val socket = client.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    incomingChannel.trySend(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    incomingChannel.close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    incomingChannel.close(t)
                }
            },
        )
        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
            override suspend fun send(text: String) {
                check(socket.send(text)) { "WebSocket send failed (socket closing/closed)" }
            }
            override suspend fun close() {
                socket.close(1000, "done")
                incomingChannel.close()
            }
        }
    }
}

/**
 * 1-line factory creating a production [Network] backed by OkHttp for:
 * - GraphQL HTTP POST (GET for queries, opt-in batching, multipart upload)
 * - `graphql-ws` WebSocket subscriptions (Android + JVM)
 * - `multipart/mixed` `@defer` / `@stream` incremental delivery
 *
 * [headerProvider] is evaluated per HTTP request and per WebSocket
 * connect (dynamic auth). See [HttpGraphQLNetwork.create] for the
 * GET/batch/upload/persisted-query decisions.
 */
public object OkHttpRelayNetwork {
    public fun create(
        url: String,
        wsUrl: String? = null,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = OkHttpClient(),
        headerProvider: (suspend () -> Map<String, String>)? = null,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        getForQueries: Boolean = false,
        batchWindowMs: Long = 0,
        maxBatchSize: Int = 10,
        connectionParams: Map<String, Any?> = emptyMap(),
        connectionParamsProvider: (suspend () -> Map<String, Any?>)? = null,
        connectionAckTimeoutMs: Long = 10_000,
        maxReconnectAttempts: Int = 5,
        initialReconnectDelayMs: Long = 1_000,
        maxReconnectDelayMs: Long = 30_000,
    ): Network {
        val transport = OkHttpTransport(client)
        val httpNet = HttpGraphQLNetwork.create(
            url = url,
            headers = headers,
            transport = transport,
            headerProvider = headerProvider,
            persistedQueryMode = persistedQueryMode,
            getForQueries = getForQueries,
            batchWindowMs = batchWindowMs,
            maxBatchSize = maxBatchSize,
            incrementalMultipart = true,
        )
        val subFn = wsUrl?.let {
            GraphQLWsSubscriptionClient(
                url = it,
                connector = OkHttpWebSocketConnector(client),
                headers = headers,
                headerProvider = headerProvider,
                persistedQueryMode = persistedQueryMode,
                connectionParams = connectionParams,
                connectionParamsProvider = connectionParamsProvider,
                connectionAckTimeoutMs = connectionAckTimeoutMs,
                maxReconnectAttempts = maxReconnectAttempts,
                initialReconnectDelayMs = initialReconnectDelayMs,
                maxReconnectDelayMs = maxReconnectDelayMs,
            ).asSubscribeFunction()
        }
        return Network.create(
            fetchFn = httpNet::execute,
            subscribeFn = subFn,
            streamFetchFn = { params, variables -> httpNet.executeStream(params, variables) },
        )
    }
}
