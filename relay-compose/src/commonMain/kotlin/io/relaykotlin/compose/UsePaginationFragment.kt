package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.environment.LoadMoreOptions
import io.relaykotlin.runtime.environment.PaginationController
import io.relaykotlin.runtime.environment.RefetchOptions
import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.RelayPaginationFragment
import io.relaykotlin.runtime.store.Disposable
import io.relaykotlin.runtime.query.RelayVariables

@Stable
public data class PaginationResult<out TData>(
    val data: TData,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    val isLoadingNext: Boolean,
    val isLoadingPrevious: Boolean,
    val loadNext: (count: Int) -> Unit,
    val loadPrevious: (count: Int) -> Unit,
    val refetch: (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit,
    /** True while a [refetch] network request is in flight. */
    val isRefetching: Boolean = false,
    /**
     * Callback/cancellation variants mirroring react-relay's
     * `loadNext(count, {onComplete}): Disposable`. Disposing the returned
     * handle cancels the load; `onComplete` is then not invoked. The plain
     * [loadNext]/[loadPrevious]/[refetch] above delegate to these with no
     * callback, so errors are only observable through these variants.
     */
    val loadNextWithCallback: (count: Int, onComplete: ((Throwable?) -> Unit)?) -> Disposable =
        { _, _ -> Disposable { } },
    val loadPreviousWithCallback: (count: Int, onComplete: ((Throwable?) -> Unit)?) -> Disposable =
        { _, _ -> Disposable { } },
    val refetchWithCallback: (
        variables: Map<String, Any?>,
        fetchPolicy: FetchPolicy,
        onComplete: ((Throwable?) -> Unit)?,
    ) -> Disposable = { _, _, _ -> Disposable { } },
)

/**
 * Relay `usePaginationFragment` hook. Pagination state (`hasNext`,
 * `hasPrevious`, cursors) is read from the normalized store, so it is
 * correct even when the fragment does not select `pageInfo`. In-flight
 * loads/refetches are cancelled when the composable leaves composition or
 * the fragment ref changes.
 */
@Composable
public fun <TKey : FragmentRef<TData>, TData> usePaginationFragment(
    fragment: RelayPaginationFragment<TKey, TData>,
    fragmentRef: TKey,
): PaginationResult<TData> {
    val result = usePaginationFragmentOrNull(fragment, fragmentRef)
    val data = result.data
        ?: throw io.relaykotlin.runtime.store.MissingFragmentDataException(
            fragment.fragment.name,
            fragmentRef.__id,
        )
    return PaginationResult(
        data = data,
        hasNext = result.hasNext,
        hasPrevious = result.hasPrevious,
        isLoadingNext = result.isLoadingNext,
        isLoadingPrevious = result.isLoadingPrevious,
        loadNext = result.loadNext,
        loadPrevious = result.loadPrevious,
        refetch = result.refetch,
        isRefetching = result.isRefetching,
        loadNextWithCallback = result.loadNextWithCallback,
        loadPreviousWithCallback = result.loadPreviousWithCallback,
        refetchWithCallback = result.refetchWithCallback,
    )
}

/**
 * Nullable-ref variant: a null [fragmentRef] yields null data,
 * `hasNext`/`hasPrevious` false, and no-op load/refetch functions that
 * complete with `null`, mirroring React Relay.
 */
@Composable
public fun <TKey : FragmentRef<TData>, TData> usePaginationFragmentOrNull(
    fragment: RelayPaginationFragment<TKey, TData>,
    fragmentRef: TKey?,
): PaginationResult<TData?> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val data = useFragmentOrNull(fragment, fragmentRef)
    val baseVariables = fragmentRef?.__fragments?.get(fragment.fragment.name) ?: emptyMap()

    val controller = remember(environment, fragment, fragmentRef?.__id, baseVariables) {
        fragmentRef?.let { PaginationController(environment, scope, fragment, it) }
    }
    DisposableEffect(controller) {
        onDispose { controller?.dispose() }
    }

    val idle = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    val isLoadingNext by (controller?.isLoadingNext ?: idle).collectAsState()
    val isLoadingPrevious by (controller?.isLoadingPrevious ?: idle).collectAsState()
    val isRefetching by (controller?.isRefetching ?: idle).collectAsState()
    val stateVersion by (controller?.stateVersion
        ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0) }).collectAsState()
    // Re-read store pagination state when data changes or an operation settles.
    val state = remember(data, stateVersion, controller) {
        controller?.state()
            ?: io.relaykotlin.runtime.environment.PaginationState(false, false, null, null)
    }

    val loadNextWithCallback: (Int, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { count, onComplete ->
                controller?.loadNext(count, LoadMoreOptions(onComplete))
                    ?: run { onComplete?.invoke(null); Disposable { } }
            }
        }
    val loadPreviousWithCallback: (Int, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { count, onComplete ->
                controller?.loadPrevious(count, LoadMoreOptions(onComplete))
                    ?: run { onComplete?.invoke(null); Disposable { } }
            }
        }
    val refetchWithCallback: (Map<String, Any?>, FetchPolicy, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { vars, policy, onComplete ->
                controller?.refetch(vars, RefetchOptions(fetchPolicy = policy, onComplete = onComplete))
                    ?: run { onComplete?.invoke(null); Disposable { } }
            }
        }

    return PaginationResult(
        data = data,
        hasNext = state.hasNext,
        hasPrevious = state.hasPrevious,
        isLoadingNext = isLoadingNext,
        isLoadingPrevious = isLoadingPrevious,
        loadNext = remember(loadNextWithCallback) { { count: Int -> loadNextWithCallback(count, null) } },
        loadPrevious = remember(loadPreviousWithCallback) {
            { count: Int -> loadPreviousWithCallback(count, null) }
        },
        refetch = remember(refetchWithCallback) {
            { vars: Map<String, Any?>, policy: FetchPolicy -> refetchWithCallback(vars, policy, null) }
        },
        isRefetching = isRefetching,
        loadNextWithCallback = loadNextWithCallback,
        loadPreviousWithCallback = loadPreviousWithCallback,
        refetchWithCallback = refetchWithCallback,
    )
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
public fun <TData> PaginationResult<TData>.refetch(
    variables: RelayVariables<*>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
): Unit = refetch(variables.toVariablesMap(), fetchPolicy)
