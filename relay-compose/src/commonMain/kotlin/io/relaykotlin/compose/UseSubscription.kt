package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.store.RecordSourceProxy
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * Subscribes to a [RelaySubscription] for the lifetime of the Composable, automatically
 * normalizing incoming payloads into [RelayStore] and cancelling on disposal.
 */
@Composable
fun <TData> useSubscription(
    subscription: RelaySubscription<TData>,
    variables: Map<String, Any?> = emptyMap(),
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    onNext: ((TData) -> Unit)? = null,
    onError: ((Throwable) -> Unit)? = null,
) {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()

    DisposableEffect(environment, subscription, variables) {
        val job = scope.launch {
            environment.executeSubscription(
                request = subscription.request,
                variables = variables,
                updater = updater?.let { userUpdater ->
                    { proxy, raw ->
                        val parsed = raw?.let { subscription.parseData(it) }
                        userUpdater(proxy, parsed)
                    }
                },
            )
                .catch { t -> onError?.invoke(t) }
                .collect { response ->
                    val data = response.data
                    if (data != null) {
                        onNext?.invoke(subscription.parseData(data))
                    }
                }
        }
        onDispose { job.cancel() }
    }
}
