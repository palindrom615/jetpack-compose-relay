package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.query.RelayVariables
import kotlinx.coroutines.CoroutineScope

/**
 * Handle returned by [loadQuery] for Relay Render-as-You-Fetch
 * (`usePreloadedQuery`). The implementation lives in the runtime
 * (`io.relaykotlin.runtime.environment.PreloadedQuery`, parity item 17) so
 * entrypoint preloading needs no Compose dependency.
 */
public typealias PreloadedQuery<TData> = io.relaykotlin.runtime.environment.PreloadedQuery<TData>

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
    io.relaykotlin.runtime.environment.loadQuery(
        environment, scope, query, variables, fetchPolicy,
        enableDirectiveLivePolling, onDirectiveError,
    )

/**
 * Consumes a [PreloadedQuery] started by [loadQuery] and subscribes to store updates.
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

    DisposableEffect(preloadedQuery) {
        val snap = env.store.lookup(op.root)
        val sub = env.store.subscribe(snap) { updated ->
            val updatedData = updated.data
            if (!updated.isMissingData && updatedData != null) {
                val currentErrors = (result as? QueryResult.Success)?.errors.orEmpty()
                result = QueryResult.Success(parseCache.parse(updatedData), currentErrors)
            }
        }
        onDispose { sub.dispose() }
    }

    LaunchedEffect(preloadedQuery) {
        run {
            try {
                val fetchErrors = preloadedQuery.awaitFetch()
                val snap = env.store.lookup(op.root)
                val snapData = snap.data
                if (snapData != null) {
                    result = QueryResult.Success(
                        parseCache.parse(snapData),
                        fetchErrors,
                    )
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                // Disposed/unmounted while fetching: not an error state.
                if (!preloadedQuery.isDisposed) throw t
            } catch (t: Throwable) {
                val partial = env.store.lookup(op.root).data
                    ?.let { runCatching { parseCache.parse(it) }.getOrNull() }
                val cached = partial ?: (result as? QueryResult.Success)?.data
                result = QueryResult.Error(t, cached)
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
