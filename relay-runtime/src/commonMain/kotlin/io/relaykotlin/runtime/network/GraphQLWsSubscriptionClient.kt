package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.min
import kotlin.math.pow

interface WebSocketSession {
    val incoming: Flow<String>
    suspend fun send(text: String)
    suspend fun close()
}

fun interface WebSocketConnector {
    suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession
}

/** Operation-level `error` frame from a graphql-ws server. [payload] is the raw JSON payload. */
class GraphQLWsException(val payload: String?) :
    RuntimeException("GraphQL-WS subscription error: $payload")

/** The socket dropped (or never acked) and reconnect attempts were exhausted / disabled. */
class GraphQLWsConnectionException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/**
 * Standard `graphql-ws` (`graphql-transport-ws`) subscription client returning a [SubscribeFunction]
 * compatible with [Network] and `useSubscription`.
 *
 * Semantics (parity item 15):
 * - **Multiplexing**: all concurrent subscriptions share one socket. The socket
 *   opens lazily on the first subscription and closes when the last one ends
 *   (server `complete`/`error`, or collector cancellation, which sends a
 *   client `complete` frame for that operation only).
 * - **connectionParams**: [connectionParams] merged with
 *   [connectionParamsProvider] (evaluated on every (re)connect, for rotating
 *   auth tokens) is sent as the `connection_init` payload; omitted when empty.
 * - **Ack timeout**: if no `connection_ack` arrives within
 *   [connectionAckTimeoutMs] (0 disables), the socket is closed and treated
 *   as a dropped connection.
 * - **Reconnect**: a dropped socket / failed connect / ack timeout reconnects
 *   with exponential backoff ([initialReconnectDelayMs] ×
 *   [reconnectBackoffMultiplier]^attempt, capped at [maxReconnectDelayMs])
 *   up to [maxReconnectAttempts] times (default 5, matching graphql-ws;
 *   0 disables), then re-subscribes every still-active operation on the new
 *   socket. The attempt counter resets after a successful ack. Operation
 *   `error` frames are terminal for that operation only and never reconnect.
 *   There is no jitter and no client keep-alive ping (server `ping` is
 *   answered with `pong`, echoing its payload).
 *
 * The connection loop runs in [scope] if given, else an internal supervisor
 * scope; call [close] to tear the client down permanently.
 */
class GraphQLWsSubscriptionClient(
    private val url: String,
    private val connector: WebSocketConnector,
    private val headers: Map<String, String> = emptyMap(),
    /** Evaluated at connect time (dynamic auth), merged over [headers]. */
    private val headerProvider: (suspend () -> Map<String, String>)? = null,
    private val persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
    /** Static `connection_init` payload entries. */
    private val connectionParams: Map<String, Any?> = emptyMap(),
    /** Evaluated per (re)connect, merged over [connectionParams]. */
    private val connectionParamsProvider: (suspend () -> Map<String, Any?>)? = null,
    private val connectionAckTimeoutMs: Long = 10_000,
    private val maxReconnectAttempts: Int = 5,
    private val initialReconnectDelayMs: Long = 1_000,
    private val maxReconnectDelayMs: Long = 30_000,
    private val reconnectBackoffMultiplier: Double = 2.0,
    scope: CoroutineScope? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val clientScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ownsScope = scope == null

    private class Op(
        val id: String,
        val params: RequestParameters,
        val variables: Map<String, Any?>,
    ) {
        val channel = Channel<GraphQLResponse>(Channel.UNLIMITED)
        var subscribedOnSocket = false
    }

    private val mutex = Mutex()
    private val ops = LinkedHashMap<String, Op>()
    private var nextOpId = 1
    private var connectionJob: Job? = null
    private var session: WebSocketSession? = null
    private var acked = false
    private var closed = false

    fun asSubscribeFunction(): SubscribeFunction = SubscribeFunction { params, variables ->
        subscribe(params, variables)
    }

    fun subscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> = flow {
        val op = mutex.withLock {
            check(!closed) { "GraphQLWsSubscriptionClient is closed" }
            Op((nextOpId++).toString(), params, variables).also {
                ops[it.id] = it
                ensureConnectionLocked()
            }
        }
        // If the socket is already acked, subscribe immediately; otherwise the
        // connection loop subscribes every pending op on ack.
        subscribeIfAcked(op)
        try {
            op.channel.receiveAsFlow().collect { emit(it) }
        } finally {
            withContext(NonCancellable) { unregister(op) }
        }
    }

    /** Permanently closes the socket and ends every active subscription. */
    suspend fun close() {
        val (job, sess, active) = mutex.withLock {
            closed = true
            val snapshot = Triple(connectionJob, session, ops.values.toList())
            ops.clear()
            connectionJob = null
            session = null
            acked = false
            snapshot
        }
        active.forEach { it.channel.close() }
        job?.cancel()
        runCatching { sess?.close() }
        if (ownsScope) clientScope.coroutineContext[Job]?.cancel()
    }

    private fun ensureConnectionLocked() {
        if (connectionJob?.isActive == true) return
        connectionJob = clientScope.launch { connectionLoop() }
    }

    private suspend fun subscribeIfAcked(op: Op) {
        val sess = mutex.withLock {
            if (acked && !op.subscribedOnSocket && ops.containsKey(op.id)) {
                op.subscribedOnSocket = true
                session
            } else {
                null
            }
        } ?: return
        runCatching { sess.send(subscribeFrame(op)) }
            .onFailure {
                // Socket is dying; the loop will reconnect and resubscribe.
                mutex.withLock { op.subscribedOnSocket = false }
            }
    }

    private suspend fun unregister(op: Op) {
        var sessToComplete: WebSocketSession? = null
        var sessToClose: WebSocketSession? = null
        var jobToCancel: Job? = null
        mutex.withLock {
            val removed = ops.remove(op.id) != null
            if (removed && op.subscribedOnSocket && acked) sessToComplete = session
            if (ops.isEmpty()) {
                sessToClose = session
                jobToCancel = connectionJob
                session = null
                connectionJob = null
                acked = false
            }
        }
        if (sessToComplete != null && sessToClose == null) {
            runCatching { sessToComplete!!.send("""{"id":"${op.id}","type":"complete"}""") }
        }
        if (sessToClose != null) {
            jobToCancel?.cancel()
            runCatching { sessToClose!!.close() }
        }
    }

    private fun subscribeFrame(op: Op): String {
        val payloadJson = GraphQLJsonCodec.encodeRequest(op.params, op.variables, persistedQueryMode)
        return """{"id":"${op.id}","type":"subscribe","payload":$payloadJson}"""
    }

    private suspend fun connectionLoop() {
        var attempt = 0
        while (true) {
            if (mutex.withLock { ops.isEmpty() || closed }) return
            var failure: Throwable? = null
            try {
                runSocket { attempt = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e
            }
            // Socket ended (cleanly or not). Nothing left to serve -> done.
            val remaining = mutex.withLock {
                session = null
                acked = false
                ops.values.forEach { it.subscribedOnSocket = false }
                if (closed) emptyList() else ops.values.toList()
            }
            if (remaining.isEmpty()) return
            attempt++
            if (attempt > maxReconnectAttempts) {
                val error = GraphQLWsConnectionException(
                    "GraphQL-WS connection lost and reconnect attempts exhausted " +
                        "($maxReconnectAttempts)",
                    failure,
                )
                mutex.withLock { ops.clear() }
                remaining.forEach { it.channel.close(error) }
                return
            }
            delay(backoffMs(attempt))
        }
    }

    private fun backoffMs(attempt: Int): Long {
        val raw = initialReconnectDelayMs * reconnectBackoffMultiplier.pow(attempt - 1)
        return min(raw.toLong(), maxReconnectDelayMs).coerceAtLeast(0)
    }

    /** One socket lifetime: connect, init, ack, dispatch until close/drop. */
    private suspend fun runSocket(onAck: () -> Unit) {
        val sess = connector.connect(
            url,
            mapOf("Sec-WebSocket-Protocol" to "graphql-transport-ws") + headers +
                (headerProvider?.invoke() ?: emptyMap()),
        )
        mutex.withLock { session = sess; acked = false }
        try {
            val params = connectionParams + (connectionParamsProvider?.invoke() ?: emptyMap())
            val initFrame = if (params.isEmpty()) {
                """{"type":"connection_init"}"""
            } else {
                val payload = json.encodeToString(
                    JsonObject.serializer(),
                    GraphQLJsonCodec.toJsonElement(params) as JsonObject,
                )
                """{"type":"connection_init","payload":$payload}"""
            }
            sess.send(initFrame)

            var ackSeen = false
            val ackSignal = CompletableDeferred<Unit>()
            coroutineScope {
                val collectJob = launch {
                    try {
                        sess.incoming.collect { frame ->
                            val obj = runCatching { json.parseToJsonElement(frame).jsonObject }
                                .getOrNull() ?: return@collect
                            when (obj["type"]?.jsonPrimitive?.content) {
                                "connection_ack" -> {
                                    if (!ackSeen) {
                                        ackSeen = true
                                        onAck()
                                        val pending = mutex.withLock {
                                            acked = true
                                            ops.values.filter { !it.subscribedOnSocket }
                                                .onEach { it.subscribedOnSocket = true }
                                        }
                                        pending.forEach { sess.send(subscribeFrame(it)) }
                                        ackSignal.complete(Unit)
                                    }
                                }
                                "ping" -> {
                                    val payload = obj["payload"]
                                    sess.send(
                                        if (payload != null) {
                                            """{"type":"pong","payload":$payload}"""
                                        } else {
                                            """{"type":"pong"}"""
                                        },
                                    )
                                }
                                "next" -> {
                                    val op = lookup(obj)
                                    val payloadObj = obj["payload"]?.let {
                                        runCatching { it.jsonObject }.getOrNull()
                                    }
                                    if (op != null && payloadObj != null) {
                                        op.channel.trySend(
                                            GraphQLJsonCodec.decodeResponse(payloadObj.toString()),
                                        )
                                    }
                                }
                                "error" -> {
                                    val op = lookup(obj)
                                    if (op != null) {
                                        mutex.withLock { ops.remove(op.id) }
                                        op.channel.close(
                                            GraphQLWsException(obj["payload"]?.toString()),
                                        )
                                    }
                                }
                                "complete" -> {
                                    val op = lookup(obj)
                                    if (op != null) {
                                        mutex.withLock { ops.remove(op.id) }
                                        op.channel.close()
                                    }
                                }
                            }
                        }
                    } finally {
                        ackSignal.complete(Unit)
                    }
                }
                if (connectionAckTimeoutMs > 0) {
                    val ackedInTime = withTimeoutOrNull(connectionAckTimeoutMs) {
                        ackSignal.await()
                        true
                    }
                    if (ackedInTime == null || !ackSeen) {
                        collectJob.cancel()
                        throw GraphQLWsConnectionException(
                            if (ackedInTime == null) {
                                "GraphQL-WS connection_ack not received within " +
                                    "${connectionAckTimeoutMs}ms"
                            } else {
                                "GraphQL-WS socket closed before connection_ack"
                            },
                        )
                    }
                }
                collectJob.join()
            }
        } finally {
            runCatching { sess.close() }
        }
    }

    private suspend fun lookup(obj: JsonObject): Op? {
        val id = obj["id"]?.jsonPrimitive?.content ?: return null
        return mutex.withLock { ops[id] }
    }
}
