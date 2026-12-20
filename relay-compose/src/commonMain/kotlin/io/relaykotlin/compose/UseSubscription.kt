package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.query.RelayVariables
import io.relaykotlin.runtime.store.RecordSourceProxy
import io.relaykotlin.runtime.network.GraphQLErrorPolicy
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
 * disposal, and never after [onError] (loop5 L5-1). A payload carrying
 * GraphQL `errors` with partial data invokes [onNext] with that data
 * under [GraphQLErrorPolicy.DELIVER] (the default since loop6 L6-10);
 * under opt-in [GraphQLErrorPolicy.THROW] it terminates via [onError]
 * instead (partial data is still published to the store first).
 * Errors without data terminate via [onError] either way.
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
            var failed = false
            try {
                environment.executeSubscription(
                    request = subscription.request,
                    variables = variables,
                    updater = { proxy, raw ->
                        currentUpdater?.invoke(
                            proxy,
                            raw?.let { subscription.parseData(it) },
                        )
                    },
                ).collect { response ->
                    val data = response.data
                    // DELIVER: errors accompanying partial data do not
                    // suppress onNext (the errors stay on the response /
                    // stored __errors). THROW: the flow is about to
                    // terminate with GraphQLResponseException, so the
                    // partial payload is not delivered as a success.
                    if (data != null &&
                        (response.errors.isNullOrEmpty() ||
                            environment.graphQLErrorPolicy == GraphQLErrorPolicy.DELIVER)
                    ) {
                        currentOnNext?.invoke(subscription.parseData(data))
                    }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                failed = true
                currentOnError?.invoke(t)
            }
            if (!failed) {
                currentOnCompleted?.invoke()
            }
        }
        onDispose { job.cancel() }
    }
}

/** Typed-variables [useSubscription] (loop6 L6-2); see [RelayVariables]. */
@Composable
public fun <TData, TSubscription : RelaySubscription<TData>> useSubscription(
    subscription: TSubscription,
    variables: RelayVariables<TSubscription>,
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    onNext: ((TData) -> Unit)? = null,
    onError: ((Throwable) -> Unit)? = null,
    onCompleted: (() -> Unit)? = null,
) {
    useSubscription(
        subscription = subscription,
        variables = variables.toVariablesMap(),
        updater = updater,
        onNext = onNext,
        onError = onError,
        onCompleted = onCompleted,
    )
}
