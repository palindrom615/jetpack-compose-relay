package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.StorageKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Options for `refetch`, mirroring react-relay's `{fetchPolicy, onComplete}`.
 * Default [fetchPolicy] is [FetchPolicy.STORE_OR_NETWORK]: if the refetch
 * operation's data is already available (fresh) in the store, no network
 * request is made and [onComplete] is invoked with `null`.
 * [FetchPolicy.STORE_ONLY] never fetches and reports an error via
 * [onComplete] if data is missing. [onComplete] is invoked exactly once on
 * success (`null`) or failure (the throwable); it is NOT invoked if the
 * returned [Disposable] is disposed (cancellation) before completion.
 */
public data class RefetchOptions(
    val fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    val onComplete: ((Throwable?) -> Unit)? = null,
)

/** Options for `loadNext`/`loadPrevious`; see [RefetchOptions.onComplete]. */
public data class LoadMoreOptions(
    val onComplete: ((Throwable?) -> Unit)? = null,
)

/** Handle for an in-flight refetch/load; [dispose] cancels it silently. */
public class RefetchDisposable internal constructor(private val job: Job?) : Disposable {
    public val isDisposed: Boolean get() = job?.isCancelled == true || job == null
    override fun dispose() {
        job?.cancel()
    }
}

/**
 * Derives the refetch-query variable that carries the fragment owner's ID.
 * The variable name is NOT hardcoded to `"id"`: an explicit
 * [PaginationMetadata.idVariable] wins; otherwise the refetch operation's
 * argument definitions are inspected — `"id"` if declared, else the single
 * declared variable that is not a pagination variable and not already
 * supplied by fragment/override variables. Returns `null` for root (`Query`)
 * fragments and when no candidate exists, in which case no ID variable is set.
 */
internal fun deriveIdVariable(
    refetchQuery: io.github.palindrom615.relay.runtime.query.RelayQuery<*>,
    fragmentRefId: DataID,
    metadata: PaginationMetadata?,
    suppliedVariables: Set<String>,
): String? {
    if (fragmentRefId == ROOT_ID) return null
    metadata?.idVariable?.let { return it }
    val declared = refetchQuery.request.operation.argumentDefinitions.map { it.name }
    if ("id" in declared) return "id"
    val paginationVars = setOfNotNull(
        metadata?.countVariable,
        metadata?.cursorVariable,
        metadata?.backwardCountVariable,
        metadata?.backwardCursorVariable,
    )
    val candidates = declared.filter { it !in paginationVars && it !in suppliedVariables }
    return candidates.singleOrNull()
}

internal fun buildRefetchVariables(
    refetchQuery: io.github.palindrom615.relay.runtime.query.RelayQuery<*>,
    fragmentRef: FragmentRef<*>,
    baseVariables: Map<String, Any?>,
    metadata: PaginationMetadata?,
    overrides: Map<String, Any?> = emptyMap(),
): MutableMap<String, Any?> {
    val vars = baseVariables.toMutableMap()
    val idVariable = deriveIdVariable(
        refetchQuery,
        fragmentRef.__id,
        metadata,
        suppliedVariables = baseVariables.keys + overrides.keys,
    )
    if (idVariable != null && idVariable !in overrides) {
        vars[idVariable] = fragmentRef.__id
    }
    vars.putAll(overrides)
    return vars
}

/** Connection pagination state read directly from the store. */
public data class PaginationState(
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    val endCursor: String?,
    val startCursor: String?,
)

/**
 * Reads pagination state from the normalized store records, NOT from the
 * fragment's reader snapshot: `hasNext`/`hasPrevious`/cursors are correct
 * even when the fragment does not select `pageInfo`, as long as some query
 * fetched it. If `pageInfo` (or its `hasNextPage`/`hasPreviousPage` fields)
 * was never fetched, direction availability falls back to cursor presence
 * (`endCursor`/last edge cursor, `startCursor`/first edge cursor); a
 * subsequent load whose response includes `pageInfo` then settles it.
 * [PaginationState.hasPrevious] is additionally `false` when no backward
 * pagination variables are configured, since `loadPrevious` cannot run.
 */
public fun paginationState(
    environment: RelayEnvironment,
    fragment: RelayPaginationFragment<*, *>,
    fragmentRef: FragmentRef<*>,
): PaginationState = environment.store.readCurrentSource { source ->
    paginationStateFrom(source, fragment, fragmentRef)
}

private fun paginationStateFrom(
    source: io.github.palindrom615.relay.runtime.store.RecordSource,
    fragment: RelayPaginationFragment<*, *>,
    fragmentRef: FragmentRef<*>,
): PaginationState {
    val meta = fragment.paginationMetadata
    val parent = source.get(fragmentRef.__id)
    val connection = parent?.let { findConnectionRecord(source::get, it, meta) }
        ?: return PaginationState(false, false, null, null)

    val pageInfo = connection.getLinkedRecordId("pageInfo")?.let { source.get(it) }
    // No filtered copy of the accumulated edge list per state read
    // (parity item 26): first/last non-null IDs in place.
    val edgeIds = connection.getLinkedRecordIds("edges").orEmpty()
    val firstEdgeCursor = edgeIds.firstOrNull { it != null }
        ?.let { source.get(it)?.getScalar("cursor") as? String }
    val lastEdgeCursor = edgeIds.lastOrNull { it != null }
        ?.let { source.get(it)?.getScalar("cursor") as? String }

    val endCursor = (pageInfo?.getScalar("endCursor") as? String) ?: lastEdgeCursor
    val startCursor = (pageInfo?.getScalar("startCursor") as? String) ?: firstEdgeCursor
    // The connection handler clones pageInfo with hasNextPage=false /
    // endCursor=null defaults (relay-runtime behavior), so "pageInfo never
    // fetched" is indistinguishable from those defaults except that edges
    // exist while endCursor is still null; only then fall back to cursors.
    val pageInfoFetched = pageInfo?.getScalar("endCursor") != null ||
        pageInfo?.getScalar("startCursor") != null ||
        edgeIds.isEmpty()
    val hasNext = if (pageInfoFetched) {
        (pageInfo?.getScalar("hasNextPage") as? Boolean) ?: (endCursor != null)
    } else {
        endCursor != null
    }
    val hasPreviousRaw = if (pageInfoFetched) {
        (pageInfo?.getScalar("hasPreviousPage") as? Boolean) ?: (startCursor != null)
    } else {
        startCursor != null
    }
    val hasPrevious = hasPreviousRaw &&
        meta.backwardCountVariable != null && meta.backwardCursorVariable != null
    return PaginationState(hasNext, hasPrevious, endCursor, startCursor)
}

private fun findConnectionRecord(
    get: (DataID) -> Record?,
    parent: Record,
    meta: PaginationMetadata,
): Record? {
    // Client connection record written by ConnectionHandler under the handle key
    // (exact, or with filter arguments: "__key(filter:...)").
    val handleBase = StorageKey.formatHandle(meta.connectionKey, ConnectionHandler.HANDLE_NAME)
    // Exact handle key first (the common case); only scan field keys
    // for a filter-argument variant when it misses (parity item 26).
    parent.getLinkedRecordId(handleBase)?.let { id -> get(id)?.let { return it } }
    for (key in parent.fields.keys) {
        if (key.startsWith("$handleBase(")) {
            parent.getLinkedRecordId(key)?.let { id -> get(id)?.let { return it } }
        }
    }
    // Fallback: walk the connection path through linked records.
    var current: Record = parent
    for (segment in meta.connectionPath) {
        val nextId = current.getLinkedRecordId(segment)
            ?: current.getLinkedRecordId(StorageKey.formatHandle(meta.connectionKey, ConnectionHandler.HANDLE_NAME))
            ?: return null
        current = get(nextId) ?: return null
    }
    return current
}

/**
 * Imperative refetch/pagination controller backing the Compose
 * `useRefetchableFragment`/`usePaginationFragment` hooks; usable directly
 * from ViewModels with any [CoroutineScope].
 *
 * Concurrency rules (documented decisions where react-relay leaves the
 * equivalent to React transitions):
 * - `loadNext`/`loadPrevious` while that direction (or a refetch) is already
 *   in flight, or when there is no next/previous page, is a no-op that
 *   invokes `onComplete(null)` immediately and returns a disposed handle.
 * - `refetch` supersedes any in-flight load/refetch: the superseded job is
 *   cancelled and its `onComplete` is not invoked.
 * - Disposing a returned handle cancels that operation; `onComplete` is not
 *   invoked. [dispose] cancels everything owned by this controller.
 */
public class PaginationController<TKey : FragmentRef<TData>, TData>(
    private val environment: RelayEnvironment,
    private val scope: CoroutineScope,
    private val fragment: RelayPaginationFragment<TKey, TData>,
    private val fragmentRef: TKey,
) : Disposable {
    private val baseVariables: Map<String, Any?> =
        fragmentRef.__fragments[fragment.fragment.name] ?: emptyMap()

    private val _isLoadingNext = MutableStateFlow(false)
    public val isLoadingNext: StateFlow<Boolean> = _isLoadingNext
    private val _isLoadingPrevious = MutableStateFlow(false)
    public val isLoadingPrevious: StateFlow<Boolean> = _isLoadingPrevious
    private val _isRefetching = MutableStateFlow(false)
    public val isRefetching: StateFlow<Boolean> = _isRefetching

    /** Bumped after every completed operation so observers can re-read [state]. */
    private val _stateVersion = MutableStateFlow(0)
    public val stateVersion: StateFlow<Int> = _stateVersion

    private var loadNextJob: Job? = null
    private var loadPreviousJob: Job? = null
    private var refetchJob: Job? = null

    public fun state(): PaginationState = paginationState(environment, fragment, fragmentRef)

    public fun loadNext(count: Int, options: LoadMoreOptions = LoadMoreOptions()): Disposable {
        val state = state()
        if (_isLoadingNext.value || _isRefetching.value || !state.hasNext) {
            options.onComplete?.invoke(null)
            return RefetchDisposable(null)
        }
        val meta = fragment.paginationMetadata
        val vars = buildRefetchVariables(fragment.refetchQuery, fragmentRef, baseVariables, meta)
        vars[meta.countVariable] = count
        vars[meta.cursorVariable] = state.endCursor
        // A forward load must not carry a stale backward cursor.
        meta.backwardCursorVariable?.let { vars.remove(it) }
        meta.backwardCountVariable?.let { vars.remove(it) }
        _isLoadingNext.value = true
        val job = launchOperation(options.onComplete) {
            environment.execute(fragment.refetchQuery.request, vars)
        }
        loadNextJob = job
        job.invokeOnCompletion {
            if (loadNextJob === job) {
                _isLoadingNext.value = false
                _stateVersion.value++
            }
        }
        return RefetchDisposable(job)
    }

    public fun loadPrevious(count: Int, options: LoadMoreOptions = LoadMoreOptions()): Disposable {
        val meta = fragment.paginationMetadata
        val backwardCount = meta.backwardCountVariable
        val backwardCursor = meta.backwardCursorVariable
        val state = state()
        if (_isLoadingPrevious.value || _isRefetching.value || !state.hasPrevious ||
            backwardCount == null || backwardCursor == null
        ) {
            options.onComplete?.invoke(null)
            return RefetchDisposable(null)
        }
        val vars = buildRefetchVariables(fragment.refetchQuery, fragmentRef, baseVariables, meta)
        vars[backwardCount] = count
        vars[backwardCursor] = state.startCursor
        vars.remove(meta.countVariable)
        vars.remove(meta.cursorVariable)
        _isLoadingPrevious.value = true
        val job = launchOperation(options.onComplete) {
            environment.execute(fragment.refetchQuery.request, vars)
        }
        loadPreviousJob = job
        job.invokeOnCompletion {
            if (loadPreviousJob === job) {
                _isLoadingPrevious.value = false
                _stateVersion.value++
            }
        }
        return RefetchDisposable(job)
    }

    public fun refetch(
        variables: Map<String, Any?> = emptyMap(),
        options: RefetchOptions = RefetchOptions(),
    ): Disposable {
        // Refetch supersedes in-flight loads and any previous refetch.
        loadNextJob?.cancel()
        loadPreviousJob?.cancel()
        refetchJob?.cancel()
        val meta = fragment.paginationMetadata
        val vars = buildRefetchVariables(fragment.refetchQuery, fragmentRef, baseVariables, meta, variables)
        val job = launchRefetchJob(environment, scope, fragment, vars, options)
        refetchJob = job
        if (job == null) {
            _stateVersion.value++
            return RefetchDisposable(null)
        }
        _isRefetching.value = true
        job.invokeOnCompletion {
            if (refetchJob === job) {
                _isRefetching.value = false
                _stateVersion.value++
            }
        }
        return RefetchDisposable(job)
    }

    private fun launchOperation(
        onComplete: ((Throwable?) -> Unit)?,
        block: suspend () -> Unit,
    ): Job = scope.launch {
        try {
            block()
            onComplete?.invoke(null)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            onComplete?.invoke(t)
        }
    }

    override fun dispose() {
        loadNextJob?.cancel()
        loadPreviousJob?.cancel()
        refetchJob?.cancel()
    }
}

/** Refetch-only controller backing `useRefetchableFragment`. */
public class RefetchController<TKey : FragmentRef<TData>, TData>(
    private val environment: RelayEnvironment,
    private val scope: CoroutineScope,
    private val fragment: RelayRefetchableFragment<TKey, TData>,
    private val fragmentRef: TKey,
) : Disposable {
    private val baseVariables: Map<String, Any?> =
        fragmentRef.__fragments[fragment.fragment.name] ?: emptyMap()

    private val _isRefetching = MutableStateFlow(false)
    public val isRefetching: StateFlow<Boolean> = _isRefetching

    private var refetchJob: Job? = null

    public fun refetch(
        variables: Map<String, Any?> = emptyMap(),
        options: RefetchOptions = RefetchOptions(),
    ): Disposable {
        refetchJob?.cancel()
        val vars = buildRefetchVariables(fragment.refetchQuery, fragmentRef, baseVariables, null, variables)
        val job = launchRefetchJob(environment, scope, fragment, vars, options)
        refetchJob = job
        if (job == null) return RefetchDisposable(null)
        _isRefetching.value = true
        job.invokeOnCompletion {
            if (refetchJob === job) _isRefetching.value = false
        }
        return RefetchDisposable(job)
    }

    override fun dispose() {
        refetchJob?.cancel()
    }
}

/**
 * Returns the fetch job, or `null` when the fetch policy is satisfied from
 * the store (onComplete already invoked synchronously in that case).
 */
private fun launchRefetchJob(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    fragment: RelayRefetchableFragment<*, *>,
    vars: Map<String, Any?>,
    options: RefetchOptions,
): Job? {
    val operation = OperationDescriptor(fragment.refetchQuery.request, vars)
    val availability = environment.store.check(operation)
    val shouldFetch = when (options.fetchPolicy) {
        FetchPolicy.STORE_OR_NETWORK -> availability != Availability.AVAILABLE
        FetchPolicy.STORE_AND_NETWORK, FetchPolicy.NETWORK_ONLY -> true
        FetchPolicy.STORE_ONLY -> false
    }
    if (!shouldFetch) {
        if (options.fetchPolicy == FetchPolicy.STORE_ONLY && availability == Availability.MISSING) {
            options.onComplete?.invoke(
                IllegalStateException(
                    "Data not available in store for STORE_ONLY refetch of ${fragment.fragment.name}",
                ),
            )
        } else {
            options.onComplete?.invoke(null)
        }
        return null
    }
    return scope.launch {
        try {
            environment.execute(fragment.refetchQuery.request, vars)
            options.onComplete?.invoke(null)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            options.onComplete?.invoke(t)
        }
    }
}
