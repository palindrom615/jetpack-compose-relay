package io.github.palindrom615.relay.runtime.network

import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.FastJsonReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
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
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

public interface WebSocketSession {
    public val incoming: Flow<String>

    /**
     * Sends one text frame. [GraphQLWsSubscriptionClient] serializes
     * its own sends per socket (loop8), so implementations never see
     * concurrent `send` calls from the client; direct users sharing a
     * session between coroutines must serialize themselves unless the
     * implementation documents otherwise (the JDK connector does).
     * [close] may race a `send`.
     */
    public suspend fun send(text: String)
    public suspend fun close()
}

/**
 * Per-socket send serializer (loop8): subscribe frames (collector
 * coroutines), `complete` frames (unregister), `pong` replies and
 * APQ re-subscribes (collect loop), and keep-alive `ping`s otherwise
 * race into the connector — `java.net.http.WebSocket.sendText`
 * throws IllegalStateException on a concurrent send, which killed
 * the socket. Every client send goes through one of these.
 */
private class SerializedSender(val session: WebSocketSession) {
    private val mutex = Mutex()
    suspend fun send(text: String) {
        mutex.withLock { session.send(text) }
    }
}

public fun interface WebSocketConnector {
    public suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession
}

/** Operation-level `error` frame from a graphql-ws server. [payload] is the raw JSON payload. */
public class GraphQLWsException(public val payload: String?) :
    RuntimeException("GraphQL-WS subscription error: $payload")

/**
 * The peer closed the WebSocket with [code]/[reason] (loop5 L5-12).
 * Built-in connectors complete [WebSocketSession.incoming]
 * exceptionally with this instead of closing it normally, so the
 * client can distinguish fatal graphql-ws close codes (4401
 * Unauthorized, 4403 Forbidden) from transient drops. Custom
 * connectors should do the same to get fatal-code handling.
 */
public class WebSocketClosedException(
    public val code: Int,
    public val reason: String? = null,
) : RuntimeException("WebSocket closed by peer: $code${reason?.let { " $it" } ?: ""}")

/**
 * The socket dropped (or never acked) and reconnect attempts were
 * exhausted / disabled, or the peer closed with a fatal code.
 * [closeCode] carries the peer's WebSocket close code when known
 * (e.g. 4401, so callers can route to re-authentication).
 */
public class GraphQLWsConnectionException(
    message: String,
    cause: Throwable? = null,
    public val closeCode: Int? = null,
) : RuntimeException(message, cause)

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
 *   [reconnectBackoffMultiplier]^attempt, capped at [maxReconnectDelayMs],
 *   ±[reconnectJitterRatio] jitter) up to [maxReconnectAttempts] times
 *   (default 5, matching graphql-ws; 0 disables), then re-subscribes
 *   every still-active operation on the new socket. The attempt counter
 *   resets only after a *healthy* connection — acked and either alive
 *   for [minConnectionLifetimeMs] or having delivered an operation
 *   frame — so an ack-then-immediate-drop loop still exhausts attempts
 *   instead of reconnecting forever at the initial delay. Operation
 *   `error` frames are terminal for that operation only and never reconnect.
 * - **Fatal close codes**: a peer close with a code in [fatalCloseCodes]
 *   (default 4401 Unauthorized / 4403 Forbidden) never reconnects;
 *   active operations fail with [GraphQLWsConnectionException] carrying
 *   the code. Requires the connector to surface
 *   [WebSocketClosedException] (built-ins do).
 * - **APQ**: with [PersistedQueryMode.APQ] the subscribe payload
 *   carries the computed SHA-256 hash only; a `PersistedQueryNotFound`
 *   operation `error` frame re-sends the subscribe once (same id, same
 *   socket) with the query text instead of failing the operation
 *   (loop6 L6-7). After a reconnect the hash-only form is tried again.
 * - **Keep-alive**: after ack, a client `ping` is sent every
 *   [keepAlivePingIntervalMs] (default 30s, 0 disables; server `ping`
 *   is still answered with `pong` echoing its payload). If no `pong`
 *   arrives within [pongTimeoutMs] (default 10s, 0 disables the check),
 *   the socket is treated as dropped and reconnects.
 *
 * The connection loop runs in [scope] if given, else an internal supervisor
 * scope; call [close] to tear the client down permanently.
 */
public class GraphQLWsSubscriptionClient(
    private val url: String,
    private val connector: WebSocketConnector,
    private val headers: Map<String, String> = emptyMap(),
    /** Evaluated at connect time (dynamic auth), merged over [headers]. */
    private val headerProvider: (suspend () -> Map<String, String>)? = null,
    private val persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
    /** relay-compiler persisted query manifest; see [PersistedQueryManifest]. */
    private val persistedQueryManifest: PersistedQueryManifest? = null,
    /** Static `connection_init` payload entries. */
    private val connectionParams: Map<String, Any?> = emptyMap(),
    /** Evaluated per (re)connect, merged over [connectionParams]. */
    private val connectionParamsProvider: (suspend () -> Map<String, Any?>)? = null,
    private val connectionAckTimeoutMs: Long = 10_000,
    private val maxReconnectAttempts: Int = 5,
    private val initialReconnectDelayMs: Long = 1_000,
    private val maxReconnectDelayMs: Long = 30_000,
    private val reconnectBackoffMultiplier: Double = 2.0,
    /** Client keep-alive `ping` interval after ack; 0 disables. */
    private val keepAlivePingIntervalMs: Long = 30_000,
    /** Max wait for `pong` after a keep-alive ping; 0 disables the check. */
    private val pongTimeoutMs: Long = 10_000,
    /** Backoff jitter as a fraction of the delay, in `0.0..1.0`. */
    private val reconnectJitterRatio: Double = 0.2,
    /**
     * Minimum acked lifetime for the reconnect attempt counter to
     * reset (a delivered operation frame also resets it).
     */
    private val minConnectionLifetimeMs: Long = 10_000,
    /** Peer close codes that must not reconnect (graphql-ws 4401/4403). */
    private val fatalCloseCodes: Set<Int> = setOf(4401, 4403),
    scope: CoroutineScope? = null,
) {
    init {
        require(keepAlivePingIntervalMs >= 0) { "keepAlivePingIntervalMs must be >= 0" }
        require(pongTimeoutMs >= 0) { "pongTimeoutMs must be >= 0" }
        require(reconnectJitterRatio in 0.0..1.0) {
            "reconnectJitterRatio must be in 0.0..1.0, was $reconnectJitterRatio"
        }
        require(minConnectionLifetimeMs >= 0) { "minConnectionLifetimeMs must be >= 0" }
    }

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

        /** A `next` frame was delivered; an APQ miss after data must not re-subscribe. */
        var receivedNext = false

        /** APQ: this socket's subscribe already carries the query text. */
        var apqSentWithText = false
    }

    private val mutex = Mutex()
    private val ops = LinkedHashMap<String, Op>()
    private var nextOpId = 1
    private var connectionJob: Job? = null
    private var session: WebSocketSession? = null
    private var sessionSender: SerializedSender? = null
    private var acked = false
    private var closed = false

    public fun asSubscribeFunction(): SubscribeFunction = SubscribeFunction { params, variables ->
        subscribe(params, variables)
    }

    public fun subscribe(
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
    public suspend fun close() {
        val (job, sess, active) = mutex.withLock {
            closed = true
            val snapshot = Triple(connectionJob, session, ops.values.toList())
            ops.clear()
            connectionJob = null
            session = null
            sessionSender = null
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
        val sender = mutex.withLock {
            if (acked && !op.subscribedOnSocket && ops.containsKey(op.id)) {
                op.subscribedOnSocket = true
                sessionSender
            } else {
                null
            }
        } ?: return
        runCatching { sender.send(subscribeFrame(op)) }
            .onFailure {
                // Socket is dying; the loop will reconnect and resubscribe.
                // Only clear the flag if this socket is still current: a
                // reconnect may already have re-subscribed the op.
                mutex.withLock {
                    if (sessionSender === sender) op.subscribedOnSocket = false
                }
            }
    }

    private suspend fun unregister(op: Op) {
        var senderToComplete: SerializedSender? = null
        var sessToClose: WebSocketSession? = null
        var jobToCancel: Job? = null
        mutex.withLock {
            val removed = ops.remove(op.id) != null
            if (removed && op.subscribedOnSocket && acked) senderToComplete = sessionSender
            if (ops.isEmpty()) {
                sessToClose = session
                jobToCancel = connectionJob
                session = null
                sessionSender = null
                connectionJob = null
                acked = false
            }
        }
        if (senderToComplete != null && sessToClose == null) {
            runCatching { senderToComplete!!.send("""{"id":"${op.id}","type":"complete"}""") }
        }
        if (sessToClose != null) {
            jobToCancel?.cancel()
            runCatching { sessToClose!!.close() }
        }
    }

    private fun subscribeFrame(op: Op): String {
        val payloadJson = GraphQLJsonCodec.encodeRequest(
            op.params,
            op.variables,
            persistedQueryMode,
            includeQueryText = if (op.apqSentWithText) true else null,
            persistedQueryManifest = persistedQueryManifest,
        )
        return """{"id":"${op.id}","type":"subscribe","payload":$payloadJson}"""
    }

    /**
     * True when an operation `error` frame payload is exactly an APQ
     * `PersistedQueryNotFound` miss (loop8): every error in the array
     * has that exact message or the `PERSISTED_QUERY_NOT_FOUND`
     * extensions code. A substring match (previous behavior) also
     * fired on unrelated errors merely mentioning the string, and
     * re-subscribing then could re-execute an operation that had
     * already run. Callers additionally require that no `next` frame
     * was delivered for the operation.
     */
    private fun isApqMiss(payloadJson: String?): Boolean {
        if (payloadJson == null) return false
        val errors = runCatching {
            GraphQLJsonCodec.decodeResponse("{\"errors\":$payloadJson}").errors
        }.getOrNull() ?: return false
        return errors.isNotEmpty() && errors.all { error ->
            error.message == "PersistedQueryNotFound" ||
                error.extensions?.get("code") == "PERSISTED_QUERY_NOT_FOUND"
        }
    }

    /** Per-socket health signals for the reconnect-reset rule (L5-12). */
    private class SocketOutcome {
        var ackedAtMs: Long? = null
        var receivedOperationFrame: Boolean = false
        var session: WebSocketSession? = null
    }

    private suspend fun connectionLoop() {
        val selfJob = currentCoroutineContext()[Job]
        var attempt = 0
        while (true) {
            // Loop-exit decisions and clearing connectionJob happen in
            // the same mutex section (loop8): subscribe() registers and
            // calls ensureConnectionLocked() under the same mutex, so a
            // subscription either lands before the decision (and is
            // seen in ops) or after it (and sees connectionJob == null,
            // starting a fresh loop). Previously an op registered just
            // after the exit check saw the still-active job, started
            // nothing, and hung forever when this loop returned.
            val shouldRun = mutex.withLock {
                if (ops.isEmpty() || closed) {
                    if (connectionJob === selfJob) connectionJob = null
                    session = null
                    sessionSender = null
                    acked = false
                    false
                } else {
                    true
                }
            }
            if (!shouldRun) return
            var failure: Throwable? = null
            val outcome = SocketOutcome()
            try {
                runSocket(outcome)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (connectionJob === selfJob) {
                            connectionJob = null
                            session = null
                            sessionSender = null
                            acked = false
                        }
                    }
                }
                throw e
            } catch (e: Throwable) {
                failure = e
            }
            // Socket ended (cleanly or not). Nothing left to serve -> done,
            // decided atomically with clearing connectionJob (see above).
            val remaining = mutex.withLock {
                if (session === outcome.session) {
                    session = null
                    sessionSender = null
                }
                acked = false
                ops.values.forEach { it.subscribedOnSocket = false; it.apqSentWithText = false }
                val rest = if (closed) emptyList() else ops.values.toList()
                if (rest.isEmpty() && connectionJob === selfJob) connectionJob = null
                rest
            }
            if (remaining.isEmpty()) return
            val closeCode = (failure as? WebSocketClosedException)?.code
            // Reset the attempt counter only for a healthy connection:
            // acked and (lived long enough or delivered a frame). An
            // ack-then-immediate-drop loop therefore still exhausts
            // maxReconnectAttempts (loop5 L5-12).
            val ackedAtMs = outcome.ackedAtMs
            val healthy = ackedAtMs != null &&
                (outcome.receivedOperationFrame ||
                    currentTimeMillis() - ackedAtMs >= minConnectionLifetimeMs)
            if (healthy) attempt = 0
            attempt++
            val terminalError: GraphQLWsConnectionException? = when {
                closeCode != null && closeCode in fatalCloseCodes ->
                    // 4401/4403: retrying with the same credentials cannot
                    // succeed; fail fast instead of burning reconnects.
                    GraphQLWsConnectionException(
                        "GraphQL-WS connection closed by peer with fatal code $closeCode" +
                            ((failure as WebSocketClosedException).reason?.let { ": $it" } ?: "") +
                            "; not reconnecting",
                        failure,
                        closeCode,
                    )
                attempt > maxReconnectAttempts ->
                    GraphQLWsConnectionException(
                        "GraphQL-WS connection lost and reconnect attempts exhausted " +
                            "($maxReconnectAttempts)",
                        failure,
                        closeCode,
                    )
                else -> null
            }
            if (terminalError != null) {
                // Fail only the ops that were active on the dead socket.
                // An op registered after the snapshot is a fresh request:
                // it gets a fresh loop (attempt reset) instead of being
                // cleared with the old ops and hanging / failing unseen.
                val exit = mutex.withLock {
                    remaining.forEach { ops.remove(it.id) }
                    val done = ops.isEmpty() || closed
                    if (done && connectionJob === selfJob) connectionJob = null
                    done
                }
                remaining.forEach { it.channel.close(terminalError) }
                if (exit) return
                attempt = 0
                continue
            }
            delay(backoffMs(attempt))
        }
    }

    private fun backoffMs(attempt: Int): Long {
        val raw = initialReconnectDelayMs * reconnectBackoffMultiplier.pow(attempt - 1)
        val capped = min(raw.toLong(), maxReconnectDelayMs).coerceAtLeast(0)
        if (reconnectJitterRatio <= 0.0) return capped
        // ±ratio jitter around the capped delay, so a fleet of clients
        // dropped together does not reconnect in lockstep.
        val factor = 1.0 + reconnectJitterRatio * (Random.nextDouble() * 2.0 - 1.0)
        return (capped * factor).toLong().coerceAtLeast(0)
    }

    /** One socket lifetime: connect, init, ack, dispatch until close/drop. */
    private suspend fun runSocket(outcome: SocketOutcome) {
        val sess = connector.connect(
            url,
            mapOf("Sec-WebSocket-Protocol" to "graphql-transport-ws") + headers +
                (headerProvider?.invoke() ?: emptyMap()),
        )
        outcome.session = sess
        val sender = SerializedSender(sess)
        val publish = mutex.withLock {
            if (closed || ops.isEmpty()) {
                false
            } else {
                session = sess
                sessionSender = sender
                acked = false
                true
            }
        }
        if (!publish) {
            // Last op unregistered (or client closed) while connecting:
            // do not publish a socket nobody owns.
            runCatching { sess.close() }
            return
        }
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
            sender.send(initFrame)

            var ackSeen = false
            val ackSignal = CompletableDeferred<Unit>()
            val pongSignal = PongSignalRef()
            var collectFailure: Throwable? = null
            coroutineScope {
                val collectJob = launch {
                    try {
                        sess.incoming.collect { frame ->
                            // Loop4 L4-2: scan the frame envelope and carry
                            // the `payload` as its raw JSON slice, so
                            // subscription payloads stream into records
                            // without a frame tree decode. Malformed
                            // frames are ignored, as before.
                            val parsed = runCatching { parseFrame(frame) }
                                .getOrNull() ?: return@collect
                            when (parsed.type) {
                                "connection_ack" -> {
                                    if (!ackSeen) {
                                        ackSeen = true
                                        outcome.ackedAtMs = currentTimeMillis()
                                        val pending = mutex.withLock {
                                            acked = true
                                            ops.values.filter { !it.subscribedOnSocket }
                                                .onEach { it.subscribedOnSocket = true }
                                        }
                                        pending.forEach { sender.send(subscribeFrame(it)) }
                                        ackSignal.complete(Unit)
                                    }
                                }
                                "ping" -> {
                                    val payload = parsed.payloadJson
                                    sender.send(
                                        if (payload != null) {
                                            """{"type":"pong","payload":$payload}"""
                                        } else {
                                            """{"type":"pong"}"""
                                        },
                                    )
                                }
                                "pong" -> pongSignal.current?.complete(Unit)
                                "next" -> {
                                    outcome.receivedOperationFrame = true
                                    val op = lookup(parsed.id)
                                    val payloadJson = parsed.payloadJson
                                    if (op != null && payloadJson != null &&
                                        payloadJson.startsWith("{")
                                    ) {
                                        op.receivedNext = true
                                        op.channel.trySend(
                                            GraphQLResponse(rawJson = payloadJson),
                                        )
                                    }
                                }
                                "error" -> {
                                    outcome.receivedOperationFrame = true
                                    val op = lookup(parsed.id)
                                    if (op != null) {
                                        // APQ registration retry (loop6
                                        // L6-7): a hash-only subscribe
                                        // the server does not know is
                                        // re-sent once on the same
                                        // socket/id with the query text
                                        // instead of failing the op.
                                        val apqRetry = mutex.withLock {
                                            if (persistedQueryMode == PersistedQueryMode.APQ &&
                                                !op.apqSentWithText && !op.receivedNext &&
                                                // Manifest-resolved text counts:
                                                // an id-only persisted artifact
                                                // can still register via APQ.
                                                (op.params.text != null ||
                                                    (op.params.id != null &&
                                                        persistedQueryManifest
                                                            ?.textForId(op.params.id) != null)) &&
                                                isApqMiss(parsed.payloadJson) &&
                                                ops.containsKey(op.id)
                                            ) {
                                                op.apqSentWithText = true
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        if (apqRetry) {
                                            sender.send(subscribeFrame(op))
                                        } else {
                                            mutex.withLock { ops.remove(op.id) }
                                            op.channel.close(
                                                GraphQLWsException(parsed.payloadJson),
                                            )
                                        }
                                    }
                                }
                                "complete" -> {
                                    outcome.receivedOperationFrame = true
                                    val op = lookup(parsed.id)
                                    if (op != null) {
                                        mutex.withLock { ops.remove(op.id) }
                                        op.channel.close()
                                    }
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // Preserve e.g. WebSocketClosedException(4401)
                        // racing the ack check below.
                        collectFailure = e
                        throw e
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
                        if (ackedInTime != null) {
                            collectFailure?.let { throw it }
                        }
                        throw GraphQLWsConnectionException(
                            if (ackedInTime == null) {
                                "GraphQL-WS connection_ack not received within " +
                                    "${connectionAckTimeoutMs}ms"
                            } else {
                                "GraphQL-WS socket closed before connection_ack"
                            },
                        )
                    }
                } else {
                    ackSignal.await()
                    if (!ackSeen) {
                        // Socket ended before ack; surface collectJob's
                        // failure (e.g. fatal close code) if it had one.
                        collectJob.join()
                        collectFailure?.let { throw it }
                        throw GraphQLWsConnectionException(
                            "GraphQL-WS socket closed before connection_ack",
                        )
                    }
                }
                // Client keep-alive (loop5 L5-12): ping on an interval,
                // drop the socket if pong does not arrive in time. A
                // throw here cancels collectJob via coroutineScope and
                // the connection loop reconnects.
                val keepAliveJob = if (keepAlivePingIntervalMs > 0) {
                    launch {
                        while (true) {
                            delay(keepAlivePingIntervalMs)
                            val signal = CompletableDeferred<Unit>()
                            pongSignal.current = signal
                            sender.send("""{"type":"ping"}""")
                            if (pongTimeoutMs > 0) {
                                val ponged = withTimeoutOrNull(pongTimeoutMs) {
                                    signal.await()
                                    true
                                }
                                if (ponged == null) {
                                    throw GraphQLWsConnectionException(
                                        "GraphQL-WS pong not received within " +
                                            "${pongTimeoutMs}ms of keep-alive ping",
                                    )
                                }
                            }
                        }
                    }
                } else {
                    null
                }
                try {
                    collectJob.join()
                } finally {
                    keepAliveJob?.cancel()
                }
            }
        } finally {
            runCatching { sess.close() }
        }
    }

    private suspend fun lookup(id: String?): Op? {
        if (id == null) return null
        return mutex.withLock { ops[id] }
    }

    /** Frame envelope fields; [payloadJson] is the raw payload slice. */
    private class ParsedFrame(
        val type: String?,
        val id: String?,
        val payloadJson: String?,
    )

    /**
     * Scans one graphql-ws frame: `type`/`id` as scalars (numbers and
     * booleans stringify, matching the previous JsonPrimitive.content
     * read), `payload` captured as its exact raw slice (grammar-validated
     * by the skip, tree never built). Duplicate keys are last-wins.
     * Throws [IllegalArgumentException] on malformed frames; the caller
     * ignores those.
     */
    private fun parseFrame(frame: String): ParsedFrame {
        val reader = FastJsonReader(frame)
        reader.skipWhitespace()
        var type: String? = null
        var id: String? = null
        var payloadJson: String? = null
        reader.readObjectEntries { key ->
            when (key) {
                "type" -> type = scalarString(reader)
                "id" -> id = scalarString(reader)
                "payload" -> {
                    reader.skipWhitespace()
                    val start = reader.pos
                    reader.skipValue()
                    payloadJson = frame.substring(start, reader.pos)
                }
                else -> reader.skipValue()
            }
        }
        reader.expectEnd()
        return ParsedFrame(type, id, payloadJson)
    }

    private fun scalarString(reader: FastJsonReader): String? =
        when (val value = reader.readAnyValue()) {
            is String -> value
            is Number, is Boolean -> value.toString()
            else -> null
        }
}

/** Volatile holder for the in-flight keep-alive pong signal (L5-12). */
private class PongSignalRef {
    @kotlin.concurrent.Volatile
    var current: CompletableDeferred<Unit>? = null
}
