package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.RefetchController
import io.github.palindrom615.relay.runtime.environment.RefetchOptions
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.query.RelayVariables

public typealias RefetchFn = (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit

@Stable
public data class RefetchableResult<out TData>(
    val data: TData,
    val refetch: RefetchFn,
    val isRefetching: Boolean,
    /**
     * Callback/cancellation variant mirroring react-relay's
     * `refetch(variables, {fetchPolicy, onComplete}): Disposable`.
     * Disposing the handle cancels the refetch; `onComplete` is then not
     * invoked. Plain [refetch] delegates with no callback.
     */
    val refetchWithCallback: (
        variables: Map<String, Any?>,
        fetchPolicy: FetchPolicy,
        onComplete: ((Throwable?) -> Unit)?,
    ) -> Disposable,
)

/**
 * Relay `useRefetchableFragment` hook for `@refetchable` fragments, with
 * refetching state and callback/cancellation support. `refetch` honors its
 * [FetchPolicy]: `STORE_OR_NETWORK` skips the network when the refetch
 * operation is already available, `STORE_ONLY` never fetches. In-flight
 * refetches are cancelled on unmount or fragment-ref change.
 */
@Composable
public fun <TKey : FragmentRef<TData>, TData> useRefetchableFragmentState(
    fragment: RelayRefetchableFragment<TKey, TData>,
    fragmentRef: TKey,
): RefetchableResult<TData> {
    val result = useRefetchableFragmentStateOrNull(fragment, fragmentRef)
    val data = result.data
        ?: throw io.github.palindrom615.relay.runtime.store.MissingFragmentDataException(
            fragment.fragment.name,
            fragmentRef.__id,
        )
    return RefetchableResult(
        data = data,
        refetch = result.refetch,
        isRefetching = result.isRefetching,
        refetchWithCallback = result.refetchWithCallback,
    )
}

/**
 * Nullable-ref variant: a null [fragmentRef] yields null data and a no-op
 * refetch that completes with `null`, mirroring React Relay.
 */
@Composable
public fun <TKey : FragmentRef<TData>, TData> useRefetchableFragmentStateOrNull(
    fragment: RelayRefetchableFragment<TKey, TData>,
    fragmentRef: TKey?,
): RefetchableResult<TData?> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val data = useFragmentOrNull(fragment, fragmentRef)
    val baseVariables = fragmentRef?.__fragments?.get(fragment.fragment.name) ?: emptyMap()

    val controller = remember(environment, fragment, fragmentRef?.__id, baseVariables) {
        fragmentRef?.let { RefetchController(environment, scope.supervisorChildScope(), fragment, it) }
    }
    DisposableEffect(controller) {
        onDispose { controller?.dispose() }
    }
    val idle = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    val isRefetching by (controller?.isRefetching ?: idle).collectAsState()

    val refetchWithCallback: (Map<String, Any?>, FetchPolicy, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { vars, policy, onComplete ->
                controller?.refetch(vars, RefetchOptions(fetchPolicy = policy, onComplete = guardedOnComplete(onComplete)))
                    ?: run { onComplete?.invoke(null); Disposable { } }
            }
        }
    val refetch: RefetchFn = remember(refetchWithCallback) {
        { vars, policy -> refetchWithCallback(vars, policy, null) }
    }
    return RefetchableResult(
        data = data,
        refetch = refetch,
        isRefetching = isRefetching,
        refetchWithCallback = refetchWithCallback,
    )
}

/** Pair-returning variant kept for compatibility; see [useRefetchableFragmentState]. */
@Composable
public fun <TKey : FragmentRef<TData>, TData> useRefetchableFragment(
    fragment: RelayRefetchableFragment<TKey, TData>,
    fragmentRef: TKey,
): Pair<TData, RefetchFn> {
    val result = useRefetchableFragmentState(fragment, fragmentRef)
    return result.data to result.refetch
}

/**
 * Typed-variables refetch (loop6 L6-2):
 * `result.refetch(RefetchQuery.Variables(...))` — pass the refetch
 * query's generated `Variables` (its fields are compile-checked; the
 * result type does not carry the refetch query type, so ownership is
 * by convention here, unlike the bound `loadQuery`/`fetchQuery`
 * overloads). Merged over the fragment's base variables exactly like
 * the Map form.
 */
public fun <TData> RefetchableResult<TData>.refetch(
    variables: RelayVariables<*>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
): Unit = refetch(variables.toVariablesMap(), fetchPolicy)
