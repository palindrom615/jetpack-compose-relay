package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.store.RecordSourceProxy
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * Subscribes to a [RelaySubscription] for the lifetime of the Composable, automatically
 * normalizing incoming payloads into the store and cancelling on disposal.
 *
 * The subscription restarts only when [subscription] or [variables] change.
 * [updater]/[onNext]/[onError]/[onCompleted] are always invoked at their
 * latest composition values (no stale closures, no resubscription when only
 * a callback identity changes). Data-less payloads (keepalives) do not invoke
 * [onNext]; use the runtime `requestSubscriptionDisposable` to observe them.
 * [onCompleted] fires when the subscription completes normally, not on
 * disposal.
 */
@Composable
public fun <TData> useSubscription(
    subscription: RelaySubscription<TData>,
    variables: Map<String, Any?> = emptyMap(),
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    onNext: ((TData) -> Unit)? = null,
    onError: ((Throwable) -> Unit)? = null,
    onCompleted: (() -> Unit)? = null,
) {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val currentUpdater by rememberUpdatedState(updater)
    val currentOnNext by rememberUpdatedState(onNext)
    val currentOnError by rememberUpdatedState(onError)
    val currentOnCompleted by rememberUpdatedState(onCompleted)

    DisposableEffect(environment, subscription, variables) {
        val job = scope.launch {
            environment.executeSubscription(
                request = subscription.request,
                variables = variables,
                updater = { proxy, raw ->
                    currentUpdater?.invoke(
                        proxy,
                        raw?.let { subscription.parseData(it) },
                    )
                },
            )
                .catch { t -> currentOnError?.invoke(t) }
                .collect { response ->
                    val data = response.data
                    if (data != null && response.errors.isNullOrEmpty()) {
                        currentOnNext?.invoke(subscription.parseData(data))
                    }
                }
            currentOnCompleted?.invoke()
        }
        onDispose { job.cancel() }
    }
}
