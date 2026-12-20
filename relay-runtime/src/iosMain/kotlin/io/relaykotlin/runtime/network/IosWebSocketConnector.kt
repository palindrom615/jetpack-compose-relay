package io.relaykotlin.runtime.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionWebSocketCloseCode
import platform.Foundation.NSURLSessionWebSocketMessage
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
 * [WebSocketSession.close] sends a normal-closure frame.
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
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        var selfClosed = false

        fun receiveNext() {
            task.receiveMessageWithCompletionHandler { message, error ->
                when {
                    error != null -> {
                        if (selfClosed) {
                            incomingChannel.close()
                        } else {
                            val code = task.closeCode.value.toInt()
                            if (code != NSURLSessionWebSocketCloseCode
                                    .NSURLSessionWebSocketCloseCodeInvalid.value.toInt()
                            ) {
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
                        incomingChannel.trySend(message.string!!)
                        receiveNext()
                    }
                    else -> {
                        // Binary frame: graphql-ws is text-only; keep
                        // receiving rather than tearing down.
                        receiveNext()
                    }
                }
            }
        }

        task.resume()
        receiveNext()

        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()

            override suspend fun send(text: String) {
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

            override suspend fun close() {
                selfClosed = true
                task.cancelWithCloseCode(
                    NSURLSessionWebSocketCloseCode
                        .NSURLSessionWebSocketCloseCodeNormalClosure,
                    reason = null,
                )
                incomingChannel.close()
            }
        }
    }
}
