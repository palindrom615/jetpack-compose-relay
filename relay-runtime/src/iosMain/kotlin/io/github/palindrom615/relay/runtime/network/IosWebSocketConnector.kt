package io.github.palindrom615.relay.runtime.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionWebSocketCloseCodeInvalid
import platform.Foundation.NSURLSessionWebSocketCloseCodeNormalClosure
import platform.Foundation.NSURLSessionWebSocketMessage
import platform.Foundation.setValue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Built-in iOS [WebSocketConnector] backed by
 * `NSURLSessionWebSocketTask` (loop7, iOS phase 2; requires
 * iOS 13+), the counterpart of `JdkWebSocketConnector` (JVM) and
 * `AndroidOkHttpWebSocketConnector` (Android).
 *
 * [connect] resumes once the task is resumed; `NSURLSession` has no
 * open callback, so a handshake failure surfaces as the first
 * [WebSocketSession.incoming] error instead of failing [connect] —
 * `GraphQLWsSubscriptionClient` treats both as a dropped socket and
 * reconnects. A peer close completes [WebSocketSession.incoming]
 * exceptionally with [WebSocketClosedException] carrying the close
 * code (loop5 L5-12 semantics) when `NSURLSession` reports one;
 * other failures complete it with the underlying error.
 * [WebSocketSession.close] sends a normal-closure frame. Incoming
 * buffering is bounded (loop8): at most 256 undelivered frames; a
 * slow consumer beyond that, or a binary frame (graphql-ws is
 * text-only, previously silently ignored), cancels the task and
 * completes [WebSocketSession.incoming] exceptionally. Sends are
 * serialized with a mutex.
 *
 * Verification status: Kotlin/Native iOS targets compile only on
 * macOS, so this file is type-checked by the macOS CI job, not in
 * the Linux development VM.
 */
public class IosWebSocketConnector(
    private val session: NSURLSession = NSURLSession.sharedSession,
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val nsUrl = NSURL.URLWithString(url)
            ?: throw IllegalArgumentException("Invalid URL: $url")
        val request = NSMutableURLRequest.requestWithURL(nsUrl)
        for ((name, value) in headers) {
            request.setValue(value, forHTTPHeaderField = name)
        }
        val task = session.webSocketTaskWithRequest(request)
        val incomingChannel = Channel<String>(MAX_BUFFERED_FRAMES)
        // Written by close() on the caller's thread, read in the
        // receive completion handler on NSURLSession's queue (loop8):
        // volatile holder, not a plain captured var.
        val selfClosed = VolatileBoolean()

        fun receiveNext() {
            task.receiveMessageWithCompletionHandler { message, error ->
                when {
                    error != null -> {
                        if (selfClosed.value) {
                            incomingChannel.close()
                        } else {
                            val code = task.closeCode.toInt()
                            if (code != NSURLSessionWebSocketCloseCodeInvalid.toInt()) {
                                incomingChannel.close(
                                    WebSocketClosedException(
                                        code,
                                        task.closeReason?.toByteArray()?.decodeToString(),
                                    ),
                                )
                            } else {
                                incomingChannel.close(error.toException())
                            }
                        }
                    }
                    message?.string != null -> {
                        if (incomingChannel.trySend(message.string!!).isFailure &&
                            !selfClosed.value
                        ) {
                            incomingChannel.close(
                                IllegalStateException(
                                    "WebSocket incoming buffer full (slow consumer)",
                                ),
                            )
                            task.cancel()
                        } else {
                            receiveNext()
                        }
                    }
                    else -> {
                        // Binary frame: graphql-ws is text-only.
                        // Surface it instead of silently ignoring
                        // (loop8), matching the JDK/OkHttp connectors.
                        if (!selfClosed.value) {
                            incomingChannel.close(
                                IllegalStateException(
                                    "Binary WebSocket frame received; " +
                                        "graphql-ws is text-only",
                                ),
                            )
                        } else {
                            incomingChannel.close()
                        }
                        task.cancelWithCloseCode(
                            NSURLSessionWebSocketCloseCodeNormalClosure,
                            reason = null,
                        )
                    }
                }
            }
        }

        task.resume()
        receiveNext()

        val sendMutex = Mutex()
        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()

            override suspend fun send(text: String) {
                sendMutex.withLock {
                    suspendCancellableCoroutine<Unit> { cont ->
                        task.sendMessage(NSURLSessionWebSocketMessage(string = text)) { error ->
                            if (!cont.isActive) return@sendMessage
                            if (error != null) {
                                cont.resumeWithException(error.toException())
                            } else {
                                cont.resume(Unit)
                            }
                        }
                    }
                }
            }

            override suspend fun close() {
                selfClosed.value = true
                task.cancelWithCloseCode(
                    NSURLSessionWebSocketCloseCodeNormalClosure,
                    reason = null,
                )
                incomingChannel.close()
            }
        }
    }

    private companion object {
        private const val MAX_BUFFERED_FRAMES: Int = 256
    }
}

/** Volatile boolean holder for cross-queue state (loop8). */
private class VolatileBoolean {
    @kotlin.concurrent.Volatile
    var value: Boolean = false
}
