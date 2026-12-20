package io.relaykotlin.runtime.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * OkHttp-backed [WebSocketConnector] for `graphql-ws` subscriptions on Android
 * (parity item 15). `java.net.http.WebSocket` ([JdkWebSocketConnector]) does
 * not exist on Android, and the `relay-network-okhttp` module is a JVM
 * artifact, so the Android connector lives in `androidMain` with an
 * `androidMain`-only OkHttp dependency. Behavior mirrors
 * `OkHttpWebSocketConnector` in `relay-network-okhttp`: text frames are
 * delivered in order, peer close completes [WebSocketSession.incoming], and
 * transport failure completes it exceptionally (which
 * [GraphQLWsSubscriptionClient] treats as a drop and reconnects).
 *
 * Compile-checked against okhttp 4.12.0 in this environment; no Android SDK /
 * device run was available (see docs/parity-fix-loop.md item 15).
 */
public class AndroidOkHttpWebSocketConnector(
    private val client: OkHttpClient = OkHttpClient(),
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val selfClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val socket = client.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    incomingChannel.trySend(text)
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
                    if (!selfClosed.get()) {
                        incomingChannel.close(t)
                    } else {
                        incomingChannel.close()
                    }
                }
            },
        )
        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
            override suspend fun send(text: String) {
                check(socket.send(text)) { "WebSocket send failed (socket closing/closed)" }
            }
            override suspend fun close() {
                selfClosed.set(true)
                socket.close(1000, "done")
                incomingChannel.close()
            }
        }
    }
}
