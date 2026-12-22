package io.github.palindrom615.relay.runtime.network

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.HTTPBody
import platform.Foundation.HTTPMethod
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Built-in iOS [HttpTransport] backed by `NSURLSession` (loop7, iOS
 * phase 2), the counterpart of `JdkHttpTransport` (JVM) and
 * `AndroidOkHttpTransport` (Android). Reports status/headers via
 * [execute]; [post] keeps the legacy throw-on-non-2xx behavior for
 * direct callers. Non-2xx bodies are returned by [execute], not
 * thrown (the network layer decides).
 *
 * Cancellation cancels the underlying data task. [executeStreaming]
 * uses a delegate-backed session per request so status/headers are
 * known before body chunks are emitted (`multipart/mixed`
 * incremental delivery); cancelling collection or calling
 * [HttpStreamingResponse.close] cancels the task and invalidates
 * that session. [requestTimeoutMs], when set, is the per-request
 * `timeoutInterval`; otherwise the session configuration's timeouts
 * apply (60s request / 7d resource for the shared session).
 *
 * Verification status: Kotlin/Native iOS targets compile only on
 * macOS, so this file is type-checked by the macOS CI job, not in
 * the Linux development VM.
 */
@OptIn(ExperimentalForeignApi::class)
public class IosHttpTransport(
    private val session: NSURLSession = NSURLSession.sharedSession,
    private val requestTimeoutMs: Long? = null,
) : HttpTransport {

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

    override suspend fun execute(request: HttpRequestData): HttpResponseData =
        suspendCancellableCoroutine { cont ->
            val task = session.dataTaskWithRequest(buildRequest(request)) { data, response, error ->
                if (!cont.isActive) return@dataTaskWithRequest
                when {
                    error != null -> cont.resumeWithException(error.toException())
                    else -> cont.resume(
                        HttpResponseData(
                            status = (response as? NSHTTPURLResponse)?.statusCode?.toInt(),
                            headers = response.headersMap(),
                            body = data?.toByteArray()?.decodeToString().orEmpty(),
                        ),
                    )
                }
            }
            cont.invokeOnCancellation { task.cancel() }
            task.resume()
        }

    override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse {
        val delegate = StreamingDelegate()
        // A dedicated session per streaming request: the delegate is
        // per-session in NSURLSession, and invalidating it on
        // completion/close releases the delegate. Configuration is
        // copied from the supplied session so caller timeouts/cookies
        // still apply.
        val streamingSession = NSURLSession.sessionWithConfiguration(
            configuration = session.configuration,
            delegate = delegate,
            delegateQueue = null,
        )
        val task = streamingSession.dataTaskWithRequest(buildRequest(request))
        delegate.task = task
        delegate.onFinish = { streamingSession.finishTasksAndInvalidate() }
        val head = try {
            suspendCancellableCoroutine<Pair<Int?, Map<String, List<String>>>> { cont ->
                delegate.headContinuation = cont
                cont.invokeOnCancellation {
                    task.cancel()
                    streamingSession.invalidateAndCancel()
                }
                task.resume()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            streamingSession.invalidateAndCancel()
            throw e
        }
        // Cancelled just as the head arrived (loop8): the
        // invokeOnCancellation handler is disposed once the head
        // resumes, so without this check the task would keep
        // downloading into the chunk channel for a caller that is
        // already gone (the Android/JDK/OkHttp initial-response
        // guard, iOS form).
        try {
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            task.cancel()
            streamingSession.invalidateAndCancel()
            throw e
        }
        val body: Flow<ByteArray> = flow {
            try {
                for (chunk in delegate.chunks) emit(chunk)
                delegate.failure?.let { throw it }
            } finally {
                task.cancel()
                streamingSession.invalidateAndCancel()
            }
        }
        return HttpStreamingResponse(
            status = head.first,
            headers = head.second,
            body = body,
            close = {
                // Referencing the delegate here also keeps it
                // retained until close() is called, not only via
                // the session (loop8 delegate-loss guard).
                delegate.chunks.close()
                task.cancel()
                streamingSession.invalidateAndCancel()
            },
        )
    }

    private fun buildRequest(request: HttpRequestData): NSMutableURLRequest {
        val url = NSURL.URLWithString(request.url)
            ?: throw IllegalArgumentException("Invalid URL: ${request.url}")
        val mutable = NSMutableURLRequest.requestWithURL(url)
        mutable.HTTPMethod = request.method
        for ((name, value) in request.headers) {
            mutable.setValue(value, forHTTPHeaderField = name)
        }
        request.multipartContentType?.let {
            mutable.setValue(it, forHTTPHeaderField = "Content-Type")
        }
        val bodyBytes = request.multipartBody ?: request.body?.encodeToByteArray()
        if (bodyBytes != null) {
            mutable.HTTPBody = bodyBytes.toNSData()
        }
        requestTimeoutMs?.let { mutable.setTimeoutInterval(it / 1_000.0) }
        return mutable
    }

    /**
     * Delegate bridging one data task to a head continuation
     * (status/headers at `didReceiveResponse`) plus a chunk channel.
     * Callbacks arrive on the session's serial delegate queue.
     */
    private class StreamingDelegate : NSObject(), NSURLSessionDataDelegateProtocol {
        // Bounded (loop8): a consumer that stops collecting must not
        // let the task buffer the whole body in memory; overflow
        // fails the body flow and cancels the task.
        val chunks = Channel<ByteArray>(256)

        // Written on the caller's thread, read on the session's
        // delegate queue (and vice versa for failure/headDelivered).
        @kotlin.concurrent.Volatile
        var task: NSURLSessionDataTask? = null

        @kotlin.concurrent.Volatile
        var onFinish: (() -> Unit)? = null

        @kotlin.concurrent.Volatile
        var headContinuation: kotlinx.coroutines.CancellableContinuation<
            Pair<Int?, Map<String, List<String>>>,
            >? = null

        @kotlin.concurrent.Volatile
        var failure: Throwable? = null

        @kotlin.concurrent.Volatile
        private var headDelivered = false

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveResponse: NSURLResponse,
            completionHandler: (NSURLSessionResponseDisposition) -> Unit,
        ) {
            deliverHead(didReceiveResponse, null)
            completionHandler(NSURLSessionResponseAllow)
        }

        override fun URLSession(
            session: NSURLSession,
            dataTask: NSURLSessionDataTask,
            didReceiveData: NSData,
        ) {
            val bytes = didReceiveData.toByteArray()
            if (bytes.isNotEmpty() && chunks.trySend(bytes).isFailure) {
                failure = IllegalStateException(
                    "Streaming response buffer full (slow consumer)",
                )
                chunks.close()
                task?.cancel()
            }
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?,
        ) {
            val error = didCompleteWithError?.toException()
            if (!headDelivered) {
                // Failed before any response (connect/TLS/timeout):
                // surface through executeStreaming itself, like the
                // other built-in transports.
                deliverHead(task.response, error ?: IllegalStateException("No response"))
            } else {
                failure = error
            }
            chunks.close()
            onFinish?.invoke()
        }

        private fun deliverHead(response: NSURLResponse?, error: Throwable?) {
            if (headDelivered) return
            headDelivered = true
            val cont = headContinuation ?: return
            headContinuation = null
            if (!cont.isActive) return
            if (error != null) {
                cont.resumeWithException(error)
            } else {
                cont.resume(
                    (response as? NSHTTPURLResponse)?.statusCode?.toInt() to
                        response.headersMap(),
                )
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val pointer = bytes?.reinterpret<ByteVar>() ?: return ByteArray(0)
    return pointer.readBytes(size)
}

internal fun NSURLResponse?.headersMap(): Map<String, List<String>> {
    val http = this as? NSHTTPURLResponse ?: return emptyMap()
    val result = linkedMapOf<String, List<String>>()
    for ((name, value) in http.allHeaderFields) {
        result[name.toString()] = listOf(value.toString())
    }
    return result
}

internal fun NSError.toException(): RuntimeException =
    RuntimeException("NSURLSession error $domain/$code: $localizedDescription")
