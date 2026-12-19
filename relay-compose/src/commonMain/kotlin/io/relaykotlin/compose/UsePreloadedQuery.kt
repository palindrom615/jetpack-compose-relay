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
import io.relaykotlin.runtime.store.Availability
import io.relaykotlin.runtime.store.Disposable
import io.relaykotlin.runtime.store.OperationDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Handle returned by [loadQuery] for Relay Render-as-You-Fetch (`usePreloadedQuery`).
 */
class PreloadedQuery<TData>(
    val environment: RelayEnvironment,
    val query: RelayQuery<TData>,
    val variables: Map<String, Any?>,
    val fetchPolicy: FetchPolicy,
    val operation: OperationDescriptor,
    internal val deferred: Deferred<Unit>?,
    private val retainDisposable: Disposable,
) : Disposable {
    var isDisposed: Boolean = false
        private set

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        deferred?.cancel()
        retainDisposable.dispose()
    }
}

/**
 * Starts fetching a [RelayQuery] outside of composition (Render-as-You-Fetch).
 */
fun <TData> loadQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
): PreloadedQuery<TData> {
    val operation = OperationDescriptor(query.request, variables)
    val retain = environment.store.retain(operation)
    val shouldFetch = when (fetchPolicy) {
        FetchPolicy.STORE_OR_NETWORK -> environment.store.check(operation) != Availability.AVAILABLE // missing or stale
        FetchPolicy.STORE_AND_NETWORK -> true
        FetchPolicy.NETWORK_ONLY -> true
        FetchPolicy.STORE_ONLY -> false
    }
    val deferred = if (shouldFetch) {
        scope.async {
            environment.execute(query.request, variables)
            Unit
        }
    } else {
        null
    }
    return PreloadedQuery(
        environment = environment,
        query = query,
        variables = variables,
        fetchPolicy = fetchPolicy,
        operation = operation,
        deferred = deferred,
        retainDisposable = retain,
    )
}

/**
 * Consumes a [PreloadedQuery] started by [loadQuery] and subscribes to store updates.
 */
@Composable
fun <TData> usePreloadedQuery(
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

    var result by remember(preloadedQuery) {
        val snap = env.store.lookup(op.root)
        val snapData = snap.data
        val init: QueryResult<TData> = if (!snap.isMissingData && snapData != null) {
            QueryResult.Success(query.parseData(snapData))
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
                result = QueryResult.Success(query.parseData(updatedData))
            }
        }
        onDispose { sub.dispose() }
    }

    LaunchedEffect(preloadedQuery) {
        val deferred = preloadedQuery.deferred
        if (deferred != null) {
            try {
                deferred.await()
                val snap = env.store.lookup(op.root)
                val snapData = snap.data
                if (snapData != null) {
                    result = QueryResult.Success(query.parseData(snapData))
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                // Disposed/unmounted while fetching: not an error state.
                if (!preloadedQuery.isDisposed) throw t
            } catch (t: Throwable) {
                val partial = env.store.lookup(op.root).data
                    ?.let { runCatching { query.parseData(it) }.getOrNull() }
                val cached = partial ?: (result as? QueryResult.Success)?.data
                result = QueryResult.Error(t, cached)
            }
        }
    }

    return result
}
