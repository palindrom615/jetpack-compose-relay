package io.relaykotlin.runtime.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Zero-dependency JVM/Android [WebSocketConnector] backed by `java.net.http.WebSocket`.
 */
public class JdkWebSocketConnector(
    private val client: HttpClient = HttpClient.newHttpClient(),
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        val buffer = StringBuilder()
        val selfClosed = java.util.concurrent.atomic.AtomicBoolean(false)

        val listener = object : WebSocket.Listener {
            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                buffer.append(data)
                if (last) {
                    incomingChannel.trySend(buffer.toString())
                    buffer.clear()
                }
                webSocket.request(1)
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
            builder.buildAsync(URI.create(url), listener).whenComplete { socket, err ->
                if (err != null) {
                    cont.resumeWithException(err)
                } else {
                    cont.resume(socket)
                }
            }
        }

        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()

            override suspend fun send(text: String) {
                suspendCancellableCoroutine<Unit> { cont ->
                    ws.sendText(text, true).whenComplete { _, err ->
                        if (err != null) cont.resumeWithException(err) else cont.resume(Unit)
                    }
                }
            }

            override suspend fun close() {
                selfClosed.set(true)
                runCatching {
                    ws.sendClose(WebSocket.NORMAL_CLOSURE, "done")
                }
                incomingChannel.close()
            }
        }
    }
}
