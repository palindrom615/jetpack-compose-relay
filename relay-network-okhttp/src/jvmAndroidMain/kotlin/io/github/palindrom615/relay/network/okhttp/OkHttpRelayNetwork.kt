package io.github.palindrom615.relay.network.okhttp

import io.github.palindrom615.relay.runtime.network.GraphQLHttpException
import io.github.palindrom615.relay.runtime.network.GraphQLWsSubscriptionClient
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRetryPolicy
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpResponseData
import io.github.palindrom615.relay.runtime.network.HttpStreamingResponse
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.PersistedQueryManifest
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.network.WebSocketClosedException
import io.github.palindrom615.relay.runtime.network.WebSocketConnector
import io.github.palindrom615.relay.runtime.network.WebSocketSession
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * OkHttp-backed [HttpTransport] for Android and JVM GraphQL HTTP requests.
 * Reports status/headers via [execute] (GET and multipart upload included);
 * [post] keeps the legacy throw-on-non-2xx behavior for direct callers.
 *
 * This module (`:relay-network-okhttp`, JVM + Android variants sharing
 * one `jvmAndroidMain` implementation) is the single home of the
 * OkHttp transport/connector/factory since loop7: the former
 * `AndroidOkHttpTransport` / `AndroidOkHttpWebSocketConnector` /
 * `AndroidOkHttpRelayNetwork` copies in relay-runtime's androidMain
 * were removed so relay-runtime carries no OkHttp dependency and its
 * public API exposes no okhttp3 types. Android consumers add this
 * module and use these same entry points.
 */
public class OkHttpTransport(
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
        // Honor the requested method (loop8): a non-GET/POST method
        // was silently sent as POST before.
        val method = request.method.uppercase()
        when {
            method == "GET" -> reqBuilder.get()
            request.multipartBody != null -> reqBuilder.method(
                method,
                request.multipartBody!!.toRequestBody(
                    (request.multipartContentType ?: "multipart/form-data").toMediaType(),
                ),
            )
            request.body != null || method == "POST" -> reqBuilder.method(
                method,
                request.body.orEmpty().toRequestBody(jsonMediaType),
            )
            else -> reqBuilder.method(method, null)
        }
        for ((k, v) in request.headers) {
            // The multipart body's media type (with its boundary) must
            // win over any Content-Type header (loop8): header() would
            // otherwise replace it, e.g. with application/json from a
            // user header, and the server could not split the parts.
            if (request.multipartBody != null && k.equals("Content-Type", ignoreCase = true)) {
                continue
            }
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
        // Initial-response cancel race (loop8, mirroring the Android
        // transport's guard): if the caller cancels just as execute()
        // returns, resuming the cancelled continuation is a no-op and
        // nobody owns the response. Publish it atomically; whichever
        // side observes the cancellation closes it.
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val published = java.util.concurrent.atomic.AtomicReference<Response?>(null)
        val resp = runBlockingCancellable(
            Dispatchers.IO,
            onCancel = {
                cancelled.set(true)
                call.cancel()
                published.get()?.close()
            },
        ) {
            val response = call.execute()
            published.set(response)
            if (cancelled.get()) response.close()
            response
        }
        if (cancelled.get()) {
            resp.close()
            throw kotlinx.coroutines.CancellationException(
                "executeStreaming cancelled during connect",
            )
        }
        val body = flow {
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

/**
 * OkHttp-backed [WebSocketConnector] for `graphql-ws` subscriptions on Android and JVM.
 *
 * Incoming buffering is bounded (loop8): at most
 * [MAX_BUFFERED_FRAMES] undelivered frames; a slow consumer beyond
 * that, or a binary frame (graphql-ws is text-only, previously
 * silently dropped), closes the socket and completes
 * [WebSocketSession.incoming] exceptionally. Outgoing sends use
 * OkHttp's own bounded queue; [WebSocketSession.send] throws when
 * the socket is closing/closed or that queue is full.
 */
public class OkHttpWebSocketConnector(
    private val client: OkHttpClient = OkHttpClient(),
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val incomingChannel = Channel<String>(MAX_BUFFERED_FRAMES)
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val selfClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val socket = client.newWebSocket(
            reqBuilder.build(),
            OkHttpWsListener(incomingChannel, selfClosed),
        )
        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
            override suspend fun send(text: String) {
                check(socket.send(text)) { "WebSocket send failed (socket closing/closed or queue full)" }
            }
            override suspend fun close() {
                selfClosed.set(true)
                socket.close(1000, "done")
                incomingChannel.close()
            }
        }
    }

    private companion object {
        private const val MAX_BUFFERED_FRAMES: Int = 256
    }
}

/**
 * Listener half of [OkHttpWebSocketConnector], split out (internal)
 * so the bounded-buffer / binary-frame / close-code behavior is
 * unit-testable with a fake [WebSocket] and no socket (loop8).
 */
internal class OkHttpWsListener(
    private val incomingChannel: Channel<String>,
    private val selfClosed: java.util.concurrent.atomic.AtomicBoolean,
) : WebSocketListener() {

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (incomingChannel.trySend(text).isFailure && !selfClosed.get()) {
            incomingChannel.close(
                IllegalStateException(
                    "WebSocket incoming buffer full (slow consumer)",
                ),
            )
            webSocket.cancel()
        }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (!selfClosed.get()) {
            incomingChannel.close(
                IllegalStateException(
                    "Binary WebSocket frame received; graphql-ws is text-only",
                ),
            )
        } else {
            incomingChannel.close()
        }
        webSocket.close(1003, "binary frames not supported")
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        // Propagate the peer close code (loop5 L5-12) so
        // fatal graphql-ws codes (4401/4403) stop reconnects.
        if (!selfClosed.get()) {
            incomingChannel.close(WebSocketClosedException(code, reason))
        } else {
            incomingChannel.close()
        }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        response?.close()
        if (!selfClosed.get()) {
            incomingChannel.close(t)
        } else {
            incomingChannel.close()
        }
    }
}

/**
 * 1-line factory creating a production [Network] backed by OkHttp for:
 * - GraphQL HTTP POST (GET for queries, opt-in batching, multipart upload)
 * - `graphql-ws` WebSocket subscriptions (Android + JVM)
 * - `multipart/mixed` `@defer` / `@stream` incremental delivery
 *
 * This is the Android entry point as well as the JVM one (loop7;
 * replaces the removed `AndroidOkHttpRelayNetwork.create` from
 * relay-runtime's androidMain, with the same options).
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
        keepAlivePingIntervalMs: Long = 30_000,
        pongTimeoutMs: Long = 10_000,
        reconnectJitterRatio: Double = 0.2,
        minConnectionLifetimeMs: Long = 10_000,
        fatalCloseCodes: Set<Int> = setOf(4401, 4403),
        /** Single-flight 401 auth refresh hook; see [HttpGraphQLNetwork.create]. */
        authRefresh: (suspend () -> Unit)? = null,
        /** Opt-in 429/5xx retry; null (default) disables it. */
        retryPolicy: HttpRetryPolicy? = null,
        /** relay-compiler persisted query manifest; see [PersistedQueryManifest]. */
        persistedQueryManifest: PersistedQueryManifest? = null,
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
            authRefresh = authRefresh,
            retryPolicy = retryPolicy,
            persistedQueryManifest = persistedQueryManifest,
        )
        val subFn = wsUrl?.let {
            GraphQLWsSubscriptionClient(
                url = it,
                connector = OkHttpWebSocketConnector(client),
                headers = headers,
                headerProvider = headerProvider,
                persistedQueryMode = persistedQueryMode,
                persistedQueryManifest = persistedQueryManifest,
                connectionParams = connectionParams,
                connectionParamsProvider = connectionParamsProvider,
                connectionAckTimeoutMs = connectionAckTimeoutMs,
                maxReconnectAttempts = maxReconnectAttempts,
                initialReconnectDelayMs = initialReconnectDelayMs,
                maxReconnectDelayMs = maxReconnectDelayMs,
                keepAlivePingIntervalMs = keepAlivePingIntervalMs,
                pongTimeoutMs = pongTimeoutMs,
                reconnectJitterRatio = reconnectJitterRatio,
                minConnectionLifetimeMs = minConnectionLifetimeMs,
                fatalCloseCodes = fatalCloseCodes,
            ).asSubscribeFunction()
        }
        return Network.create(
            fetchFn = httpNet::execute,
            subscribeFn = subFn,
            streamFetchFn = { params, variables -> httpNet.executeStream(params, variables) },
        )
    }
}

/**
 * Blocking-call cancellation bridge (loop5 L5-5), mirroring the
 * internal `runBlockingCancellable` in relay-runtime (internal
 * visibility does not cross modules): `withContext(IO)` cannot
 * interrupt a blocked `Call.execute()`, and `Job.invokeOnCompletion`
 * fires only after the blocked block returns, so cancellation goes
 * through `invokeOnCancellation` -> `Call.cancel()`.
 */
private suspend fun <T> runBlockingCancellable(
    dispatcher: CoroutineDispatcher,
    onCancel: () -> Unit,
    block: () -> T,
): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { onCancel() }
    CoroutineScope(dispatcher + SupervisorJob()).launch {
        try {
            cont.resume(block())
        } catch (e: Throwable) {
            cont.resumeWithException(e)
        }
    }
}
