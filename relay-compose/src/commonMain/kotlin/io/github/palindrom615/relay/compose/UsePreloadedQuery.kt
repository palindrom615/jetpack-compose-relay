@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables
import kotlinx.coroutines.CoroutineScope

/**
 * Handle returned by [loadQuery] for Relay Render-as-You-Fetch
 * (`usePreloadedQuery`). The implementation lives in the runtime
 * (`io.github.palindrom615.relay.runtime.environment.PreloadedQuery`, parity item 17) so
 * entrypoint preloading needs no Compose dependency.
 */
public typealias PreloadedQuery<TData> = io.github.palindrom615.relay.runtime.environment.PreloadedQuery<TData>

/**
 * Starts fetching a [RelayQuery] outside of composition (Render-as-You-Fetch).
 * `@live`/`@client_polling` document directives auto-start alongside the
 * preload (loop5 L5-3) unless [enableDirectiveLivePolling] is false;
 * poll/live failures report to [onDirectiveError]. See the runtime
 * `loadQuery` for the full semantics.
 */
public fun <TData> loadQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    enableDirectiveLivePolling: Boolean = true,
    onDirectiveError: ((Throwable) -> Unit)? = null,
): PreloadedQuery<TData> =
    io.github.palindrom615.relay.runtime.environment.loadQuery(
        environment, scope, query, variables, fetchPolicy,
        enableDirectiveLivePolling, onDirectiveError,
    )

/**
 * Consumes a [PreloadedQuery] started by [loadQuery] and subscribes to store updates.
 *
 * Missing/deleted data surfaces as [QueryResult.Error] with a
 * `MissingFragmentDataException` (loop8) instead of being ignored:
 * if the preload settles without complete data, or a later store
 * update deletes/makes-missing data that was rendered, the result
 * becomes Error carrying the last rendered data as cached. While the
 * preload is still in flight, missing data stays [QueryResult.Loading].
 * DELIVER errors from the preload clear on the next store update, as
 * in [useLazyLoadQuery]. A client edge that goes missing after the
 * preload settled is fetched (bounded retry) like in
 * [useLazyLoadQuery].
 */
@Composable
public fun <TData> usePreloadedQuery(
    query: RelayQuery<TData>,
    preloadedQuery: PreloadedQuery<TData>,
): QueryResult<TData> {
    require(query.request.params.name == preloadedQuery.query.request.params.name) {
        "usePreloadedQuery query '${query.request.params.name}' does not match " +
            "preloaded query '${preloadedQuery.query.request.params.name}'"
    }
    val env = preloadedQuery.environment
    val op = preloadedQuery.operation

    // Dispose the preloaded query (cancel fetch, release retain) on unmount,
    // as in React Relay. Already-available store data remains readable if the
    // same handle is composed again; a disposed in-flight fetch is not
    // reported as an error below.
    DisposableEffect(preloadedQuery) {
        onDispose { preloadedQuery.dispose() }
    }

    // Parity item 26: shared parseData cache across initial render,
    // subscription callback, and post-fetch lookup.
    val parseCache = remember(query) { ParsedDataCache<TData> { query.parseData(it) } }
    var result by remember(preloadedQuery) {
        val snap = env.store.lookup(op.root)
        val snapData = snap.data
        val init: QueryResult<TData> = if (!snap.isMissingData && snapData != null) {
            QueryResult.Success(parseCache.parse(snapData))
        } else {
            QueryResult.Loading()
        }
        mutableStateOf(init)
    }
    var missingEdgeKey by remember(preloadedQuery) {
        mutableStateOf(env.store.lookup(op.root).missingClientEdgeKey())
    }
    var fetchSettled by remember(preloadedQuery) { mutableStateOf(false) }
    val edgeFetchTracker = remember(preloadedQuery) {
        object { var attemptedKey: String? = null }
    }

    fun cachedData(): TData? = (result as? QueryResult.Success)?.data
        ?: (result as? QueryResult.Loading)?.data
        ?: (result as? QueryResult.Error)?.data

    // Loop8: missing/deleted is surfaced, not ignored. While the
    // preload may still fill the data (not settled, nothing rendered
    // yet) missing stays Loading; once data was rendered or the
    // preload settled, missing/deleted becomes Error with cached.
    fun applyStoreSnapshot(updated: io.github.palindrom615.relay.runtime.store.Snapshot) {
        missingEdgeKey = updated.missingClientEdgeKey()
        val updatedData = updated.data
        if (!updated.isMissingData && updatedData != null) {
            // DELIVER errors clear on store update (loop8), as in
            // useLazyLoadQuery; awaitFetch re-applies the preload's
            // own errors when it settles after this.
            result = QueryResult.Success(parseCache.parse(updatedData))
        } else if (updated.isMissingOnlyClientEdges) {
            result = QueryResult.Loading(cachedData())
        } else {
            val cached = cachedData()
            if (result is QueryResult.Success || cached != null || fetchSettled) {
                result = QueryResult.Error(
                    io.github.palindrom615.relay.runtime.store.MissingFragmentDataException(
                        query.request.params.name,
                        op.root.dataID,
                    ),
                    cached,
                )
            }
        }
    }

    DisposableEffect(preloadedQuery) {
        // Loop8: atomic registration; a publish between composition
        // and effect reconciles result instead of being lost.
        val sub = env.store.subscribeCurrent(
            selector = op.root,
            initial = null,
            onCurrent = { fresh, _ -> applyStoreSnapshot(fresh) },
        ) { updated, _ ->
            applyStoreSnapshot(updated)
        }
        onDispose { sub.dispose() }
    }

    LaunchedEffect(preloadedQuery) {
        try {
            val fetchErrors = preloadedQuery.awaitFetch()
            fetchSettled = true
            val snap = env.store.lookup(op.root)
            missingEdgeKey = snap.missingClientEdgeKey()
            edgeFetchTracker.attemptedKey = missingEdgeKey
            val snapData = snap.data
            if (!snap.isMissingData && snapData != null) {
                result = QueryResult.Success(
                    parseCache.parse(snapData),
                    fetchErrors,
                )
            } else if (snap.isMissingOnlyClientEdges) {
                // The preload already attempted the edge fetch; the
                // target is still missing (e.g. node(id:) returned
                // null): Error, not permanent Loading. A later store
                // update changing the missing-edge set re-triggers
                // the edge effect below.
                result = QueryResult.Error(
                    IllegalStateException(
                        "Client edge target still missing for query " +
                            query.request.params.name,
                    ),
                    cachedData(),
                )
            } else {
                // Settled without complete data (missing fields or a
                // deleted root): Error, not permanent Loading (loop8).
                result = QueryResult.Error(
                    io.github.palindrom615.relay.runtime.store.MissingFragmentDataException(
                        query.request.params.name,
                        op.root.dataID,
                    ),
                    cachedData(),
                )
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            // Disposed/unmounted while fetching: not an error state.
            if (!preloadedQuery.isDisposed) throw t
        } catch (t: Throwable) {
            fetchSettled = true
            val partial = env.store.lookup(op.root).data
                ?.let { runCatching { parseCache.parse(it) }.getOrNull() }
            val cached = partial ?: cachedData()
            result = QueryResult.Error(t, cached)
        }
    }

    // Client edge missing after the preload settled (loop8): fetch
    // just the edge, bounded retry, as in useLazyLoadQuery.
    LaunchedEffect(preloadedQuery, missingEdgeKey, fetchSettled) {
        if (fetchSettled &&
            missingEdgeKey.isNotEmpty() &&
            edgeFetchTracker.attemptedKey != missingEdgeKey &&
            result !is QueryResult.Error
        ) {
            edgeFetchTracker.attemptedKey = missingEdgeKey
            try {
                var finalSnapshot: io.github.palindrom615.relay.runtime.store.Snapshot? = null
                fetchClientEdgesWithRetry {
                    finalSnapshot = env.fetchMissingClientEdges(op)
                }
                val snap = finalSnapshot ?: env.store.lookup(op.root)
                missingEdgeKey = snap.missingClientEdgeKey()
                val snapData = snap.data
                if (!snap.isMissingData && snapData != null) {
                    result = QueryResult.Success(parseCache.parse(snapData))
                } else if (snap.isMissingOnlyClientEdges) {
                    result = QueryResult.Error(
                        IllegalStateException(
                            "Client edge target still missing for query " +
                                query.request.params.name,
                        ),
                        cachedData(),
                    )
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                result = QueryResult.Error(t, cachedData())
            }
        }
    }

    return result
}

/** Typed-variables [loadQuery] (loop6 L6-2); see [RelayVariables]. */
public fun <TData, TQuery : RelayQuery<TData>> loadQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: TQuery,
    variables: RelayVariables<TQuery>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    enableDirectiveLivePolling: Boolean = true,
    onDirectiveError: ((Throwable) -> Unit)? = null,
): PreloadedQuery<TData> = loadQuery(
    environment, scope, query, variables.toVariablesMap(), fetchPolicy,
    enableDirectiveLivePolling, onDirectiveError,
)
