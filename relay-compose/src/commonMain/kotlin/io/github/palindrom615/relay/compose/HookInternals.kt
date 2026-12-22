@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay

/**
 * Atomically registers a store subscription for [selector] with no
 * missed-update window (loop8): the candidate snapshot is subscribed
 * via [RelayStore.subscribeIfUnchanged], which registers only if the
 * store has not changed since the snapshot was read. On a version
 * mismatch the selector is re-read, [onCurrent] receives the fresh
 * snapshot (so the caller can reconcile state that was initialized
 * from an older composition-time read), and registration retries.
 * A publish therefore either lands before registration (and is in
 * the re-read snapshot) or after it (and notifies [callback]) —
 * never in between. [initial] is the composition-time
 * `lookupWithVersion` result when the caller already has one; when
 * it is accepted as-is [onCurrent] is not invoked, since the caller
 * already rendered from it.
 */
internal fun RelayStore.subscribeCurrent(
    selector: SingularReaderSelector,
    initial: Pair<Snapshot, Long>?,
    onCurrent: (Snapshot, Long) -> Unit,
    callback: (Snapshot, Long) -> Unit,
): Disposable {
    var lastAppliedVersion = initial?.second ?: Long.MIN_VALUE
    var candidate = initial ?: lookupWithVersion(selector).also { (snapshot, version) ->
        lastAppliedVersion = version
        onCurrent(snapshot, version)
    }
    val guardedCallback: (Snapshot, Long) -> Unit = { next, version ->
        if (version >= lastAppliedVersion) {
            lastAppliedVersion = version
            callback(next, version)
        }
    }
    while (true) {
        subscribeIfUnchangedWithVersion(
            candidate.first,
            candidate.second,
            guardedCallback,
        )?.let { return it }
        candidate = lookupWithVersion(selector)
        if (candidate.second >= lastAppliedVersion) {
            lastAppliedVersion = candidate.second
            onCurrent(candidate.first, candidate.second)
        }
    }
}

/** Stable key for a snapshot's missing client edges; empty when none. */
internal fun Snapshot.missingClientEdgeKey(): String =
    missingClientEdges.joinToString(",") { "${it.operationName}:${it.targetID}" }

/**
 * Client-edge fetch with bounded retry (loop8): a transient failure
 * (network blip, 5xx) must not become a permanent composition throw.
 * Up to [MAX_CLIENT_EDGE_ATTEMPTS] attempts with short backoff; the
 * last failure propagates. Callers additionally clear their error
 * state on a new fetch trigger (selector/environment/missing-edge
 * change) and when the edges become satisfied, so a later trigger
 * always retries from a clean slate.
 */
internal suspend fun fetchClientEdgesWithRetry(fetch: suspend () -> Unit) {
    var attempt = 0
    while (true) {
        try {
            fetch()
            return
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            attempt++
            if (attempt >= MAX_CLIENT_EDGE_ATTEMPTS) throw t
            delay(CLIENT_EDGE_RETRY_BASE_DELAY_MS * attempt)
        }
    }
}

internal const val MAX_CLIENT_EDGE_ATTEMPTS: Int = 3
internal const val CLIENT_EDGE_RETRY_BASE_DELAY_MS: Long = 250L

/**
 * Isolates user-callback exceptions from hook error channels (loop8):
 * when a user callback (`onNext`, `onCompleted`, `onComplete`, ...)
 * throws inside a runtime try/catch that routes failures to an error
 * callback, the callback's own exception must not be reported back
 * as if the operation failed. [invoke] records the failure before
 * rethrowing; the error-channel wrapper checks [isOwnFailure] and
 * rethrows instead of invoking the user's error callback, so the
 * exception surfaces as uncaught (a programming error) rather than
 * polluting `onError`/`onComplete`.
 */
internal class CallbackGuard {
    private var failure: Throwable? = null

    fun invoke(block: () -> Unit) {
        try {
            block()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            failure = t
            throw t
        }
    }

    fun isOwnFailure(t: Throwable): Boolean = failure === t
}

/**
 * Wraps a pagination/refetch `onComplete` so an exception thrown by
 * the callback itself is not delivered back to it as the operation's
 * error by the runtime controller's catch block (loop8).
 */
internal fun guardedOnComplete(
    onComplete: ((Throwable?) -> Unit)?,
): ((Throwable?) -> Unit)? {
    if (onComplete == null) return null
    val guard = CallbackGuard()
    return { error ->
        if (error != null && guard.isOwnFailure(error)) throw error
        guard.invoke { onComplete(error) }
    }
}

/**
 * Child scope whose job is a supervisor under this scope's job
 * (loop8): unmount/parent cancellation still cancels work launched
 * in it, but an uncaught exception from a user callback is delivered
 * to the context's `CoroutineExceptionHandler` instead of cancelling
 * the composition scope's parent.
 */
internal fun CoroutineScope.supervisorChildScope(): CoroutineScope =
    CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
