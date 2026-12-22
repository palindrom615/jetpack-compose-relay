package io.github.palindrom615.relay.runtime.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletionStage
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Zero-dependency JVM/Android [WebSocketConnector] backed by `java.net.http.WebSocket`.
 *
 * Sends are serialized internally (loop8): `WebSocket.sendText`
 * throws IllegalStateException when a previous send is still in
 * flight, so concurrent [WebSocketSession.send] calls (and a racing
 * [WebSocketSession.close]) queue on a mutex instead of killing the
 * socket. Incoming buffering is bounded: at most
 * [MAX_BUFFERED_FRAMES] undelivered frames and
 * [MAX_FRAME_CHARS] chars in one (fragmented) frame; exceeding
 * either, or receiving a binary frame (graphql-ws is text-only),
 * aborts the socket and completes [WebSocketSession.incoming]
 * exceptionally instead of buffering without bound / silently
 * dropping. Cancelling [connect] cancels the handshake future, and
 * a socket that completes after cancellation is aborted rather
 * than leaked.
 */
public class JdkWebSocketConnector(
    private val client: HttpClient = HttpClient.newHttpClient(),
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val incomingChannel = Channel<String>(MAX_BUFFERED_FRAMES)
        val buffer = StringBuilder()
        val selfClosed = java.util.concurrent.atomic.AtomicBoolean(false)

        fun failIncoming(error: Throwable, webSocket: WebSocket) {
            if (!selfClosed.get()) {
                incomingChannel.close(error)
            } else {
                incomingChannel.close()
            }
            runCatching { webSocket.abort() }
        }

        val listener = object : WebSocket.Listener {
            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                if (buffer.length + data.length > MAX_FRAME_CHARS) {
                    buffer.clear()
                    failIncoming(
                        IllegalStateException(
                            "WebSocket text frame exceeds $MAX_FRAME_CHARS chars",
                        ),
                        webSocket,
                    )
                    return null
                }
                buffer.append(data)
                if (last) {
                    val frame = buffer.toString()
                    buffer.clear()
                    if (incomingChannel.trySend(frame).isFailure && !selfClosed.get()) {
                        failIncoming(
                            IllegalStateException(
                                "WebSocket incoming buffer full " +
                                    "($MAX_BUFFERED_FRAMES frames, slow consumer)",
                            ),
                            webSocket,
                        )
                        return null
                    }
                }
                webSocket.request(1)
                return null
            }

            override fun onBinary(
                webSocket: WebSocket,
                data: ByteBuffer,
                last: Boolean,
            ): CompletionStage<*>? {
                failIncoming(
                    IllegalStateException("Binary WebSocket frame received; graphql-ws is text-only"),
                    webSocket,
                )
                return null
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String?): CompletionStage<*>? {
                // Propagate the peer close code (loop5 L5-12).
                if (!selfClosed.get()) {
                    incomingChannel.close(WebSocketClosedException(statusCode, reason))
                } else {
                    incomingChannel.close()
                }
                return null
            }

            override fun onError(webSocket: WebSocket, error: Throwable) {
                if (!selfClosed.get()) {
                    incomingChannel.close(error)
                } else {
                    incomingChannel.close()
                }
            }
        }

        val builder = client.newWebSocketBuilder()
        for ((k, v) in headers) {
            if (k.equals("Sec-WebSocket-Protocol", ignoreCase = true)) {
                builder.subprotocols(v)
            } else {
                builder.header(k, v)
            }
        }

        val ws: WebSocket = suspendCancellableCoroutine { cont ->
            val future = builder.buildAsync(URI.create(url), listener)
            cont.invokeOnCancellation { future.cancel(true) }
            future.whenComplete { socket, err ->
                when {
                    err != null -> if (cont.isActive) cont.resumeWithException(err)
                    !cont.isActive -> {
                        // Cancelled while the handshake completed: the
                        // caller will never see this socket, abort it
                        // instead of leaking a live connection (loop8).
                        selfClosed.set(true)
                        runCatching { socket.abort() }
                        incomingChannel.close()
                    }
                    else -> cont.resume(socket)
                }
            }
        }

        val sendMutex = Mutex()
        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()

            override suspend fun send(text: String) {
                sendMutex.withLock {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val future = ws.sendText(text, true)
                        cont.invokeOnCancellation { future.cancel(true) }
                        future.whenComplete { _, err ->
                            if (!cont.isActive) return@whenComplete
                            if (err != null) cont.resumeWithException(err) else cont.resume(Unit)
                        }
                    }
                }
            }

            override suspend fun close() {
                selfClosed.set(true)
                // sendClose races an in-flight sendText the same way
                // a second sendText does. Queue behind it only if it
                // is already done; a stuck send must not hang close(),
                // so abort instead in that case.
                if (sendMutex.tryLock()) {
                    try {
                        runCatching {
                            ws.sendClose(WebSocket.NORMAL_CLOSURE, "done")
                        }
                    } finally {
                        sendMutex.unlock()
                    }
                } else {
                    runCatching { ws.abort() }
                }
                incomingChannel.close()
            }
        }
    }

    private companion object {
        private const val MAX_BUFFERED_FRAMES: Int = 256
        private const val MAX_FRAME_CHARS: Int = 16 * 1024 * 1024
    }
}
