@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.LoadMoreOptions
import io.github.palindrom615.relay.runtime.environment.PaginationController
import io.github.palindrom615.relay.runtime.environment.RefetchOptions
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.query.RelayVariables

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
        ?: throw io.github.palindrom615.relay.runtime.store.MissingFragmentDataException(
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
        fragmentRef?.let { PaginationController(environment, scope.supervisorChildScope(), fragment, it) }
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
    // Loop8: hasNext/hasPrevious/cursors live on the connection's
    // pageInfo record, which the fragment may not select — an
    // external publish touching only pageInfo then neither notifies
    // useFragment's subscription nor changes `data`, leaving hasNext
    // stale. Subscribe to a synthetic selector over the connection
    // path selecting pageInfo + edge cursors; any change bumps
    // paginationTick and the state below is re-read from the store.
    var paginationTick by remember(environment, fragment, fragmentRef?.__id, baseVariables) {
        mutableIntStateOf(0)
    }
    DisposableEffect(environment, fragment, fragmentRef?.__id, baseVariables) {
        val selector = fragmentRef?.let {
            paginationStateSelector(fragment, it.__id, baseVariables)
        }
        val sub = selector?.let { sel ->
            environment.store.subscribeCurrent(
                selector = sel,
                initial = null,
                onCurrent = { _, _ -> paginationTick++ },
            ) { _, _ -> paginationTick++ }
        }
        onDispose { sub?.dispose() }
    }
    // Re-read store pagination state when data changes, an operation
    // settles, or the connection/pageInfo records change externally.
    val state = remember(data, stateVersion, controller, paginationTick) {
        controller?.state()
            ?: io.github.palindrom615.relay.runtime.environment.PaginationState(false, false, null, null)
    }

    val loadNextWithCallback: (Int, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { count, onComplete ->
                controller?.loadNext(count, LoadMoreOptions(guardedOnComplete(onComplete)))
                    ?: run { onComplete?.invoke(null); Disposable { } }
            }
        }
    val loadPreviousWithCallback: (Int, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { count, onComplete ->
                controller?.loadPrevious(count, LoadMoreOptions(guardedOnComplete(onComplete)))
                    ?: run { onComplete?.invoke(null); Disposable { } }
            }
        }
    val refetchWithCallback: (Map<String, Any?>, FetchPolicy, ((Throwable?) -> Unit)?) -> Disposable =
        remember(controller) {
            { vars, policy, onComplete ->
                controller?.refetch(vars, RefetchOptions(fetchPolicy = policy, onComplete = guardedOnComplete(onComplete)))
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

/**
 * Synthetic selector reading exactly what `PaginationController.state()`
 * derives hasNext/hasPrevious/cursors from (loop8): the connection
 * record at the end of `paginationMetadata.connectionPath`, its
 * `pageInfo` scalars, and edge cursors. The connection field reuses
 * the fragment's own reader selection when present (preserving the
 * compiler-emitted handle name/args/storageKey, e.g.
 * `__User_posts_connection`); otherwise the handle name is derived
 * from the connection key. Filter-argument connection variants whose
 * handle key carries `(filter:...)` are only matched when the
 * fragment selection carries that storageKey.
 */
internal fun <TKey : FragmentRef<TData>, TData> paginationStateSelector(
    fragment: RelayPaginationFragment<TKey, TData>,
    dataID: io.github.palindrom615.relay.runtime.store.DataID,
    variables: Map<String, Any?>,
): io.github.palindrom615.relay.runtime.store.SingularReaderSelector {
    val meta = fragment.paginationMetadata
    val pageInfoAndEdges = listOf(
        io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField(
            name = "pageInfo",
            selections = listOf(
                io.github.palindrom615.relay.runtime.query.ReaderSelection.ScalarField("hasNextPage"),
                io.github.palindrom615.relay.runtime.query.ReaderSelection.ScalarField("hasPreviousPage"),
                io.github.palindrom615.relay.runtime.query.ReaderSelection.ScalarField("startCursor"),
                io.github.palindrom615.relay.runtime.query.ReaderSelection.ScalarField("endCursor"),
            ),
        ),
        io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField(
            name = "edges",
            plural = true,
            selections = listOf(
                io.github.palindrom615.relay.runtime.query.ReaderSelection.ScalarField("cursor"),
            ),
        ),
    )
    val handleName = "__${meta.connectionKey}_connection"
    val fragmentConnectionField = findReaderLinkedField(fragment.fragment.selections, handleName)
    var selections: List<io.github.palindrom615.relay.runtime.query.ReaderSelection> = pageInfoAndEdges
    val path = meta.connectionPath.ifEmpty { listOf(handleName) }
    for ((index, segment) in path.withIndex().reversed()) {
        val isConnectionSegment = index == path.lastIndex
        selections = listOf(
            if (isConnectionSegment && fragmentConnectionField != null) {
                fragmentConnectionField.copy(selections = selections)
            } else {
                io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField(
                    name = if (isConnectionSegment) handleName else segment,
                    selections = selections,
                )
            },
        )
    }
    return io.github.palindrom615.relay.runtime.store.SingularReaderSelector(
        dataID = dataID,
        node = io.github.palindrom615.relay.runtime.query.ReaderFragment(
            name = "${fragment.fragment.name}__paginationState",
            type = fragment.fragment.type,
            selections = selections,
        ),
        variables = variables,
    )
}

private fun findReaderLinkedField(
    selections: List<io.github.palindrom615.relay.runtime.query.ReaderSelection>,
    name: String,
): io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField? {
    for (selection in selections) {
        when (selection) {
            is io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField -> {
                if (selection.name == name) return selection
                findReaderLinkedField(selection.selections, name)?.let { return it }
            }
            is io.github.palindrom615.relay.runtime.query.ReaderSelection.InlineFragment ->
                findReaderLinkedField(selection.selections, name)?.let { return it }
            is io.github.palindrom615.relay.runtime.query.ReaderSelection.Condition ->
                findReaderLinkedField(selection.selections, name)?.let { return it }
            is io.github.palindrom615.relay.runtime.query.ReaderSelection.ClientExtension ->
                findReaderLinkedField(selection.selections, name)?.let { return it }
            else -> Unit
        }
    }
    return null
}
