@file:OptIn(io.relaykotlin.runtime.RelayInternalApi::class)

package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.store.Availability
import io.relaykotlin.runtime.store.OperationDescriptor

@Immutable
public sealed interface QueryResult<out TData> {
    public data class Loading<out TData>(val data: TData? = null) : QueryResult<TData>
    public data class Success<out TData>(val data: TData) : QueryResult<TData>
    public data class Error<out TData>(val throwable: Throwable, val data: TData? = null) : QueryResult<TData>
}

public inline fun <TData, R> QueryResult<TData>.fold(
    onLoading: (cachedData: TData?) -> R,
    onError: (throwable: Throwable, cachedData: TData?) -> R,
    onSuccess: (data: TData) -> R,
): R = when (this) {
    is QueryResult.Loading -> onLoading(data)
    is QueryResult.Error -> onError(throwable, data)
    is QueryResult.Success -> onSuccess(data)
}

/**
 * Fetches and subscribes to a [RelayQuery] in Jetpack Compose / Compose Multiplatform.
 *
 * Retains the query in [RelayStore] for the lifetime of the Composable and automatically
 * recomposes when normalized records read by this query change.
 */
@Composable
public fun <TData> useLazyLoadQuery(
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    fetchKey: Any? = null,
): QueryResult<TData> {
    val environment = useRelayEnvironment()
    val operation = remember(query, variables) {
        OperationDescriptor(query.request, variables)
    }

    // Parity item 26: check + snapshot in one traversal, and one
    // parseData cache shared by the initial render, the subscription
    // callback, and the post-fetch lookup (previously the same data
    // was parsed by both the subscription and LaunchedEffect paths).
    val parseCache = remember(query) { ParsedDataCache<TData> { query.parseData(it) } }
    val (initialAvailability, initialSnapshot) = remember(environment, operation, fetchKey) {
        environment.store.checkAndLookup(operation)
    }
    val initialParsed = remember(initialSnapshot) {
        val snapData = initialSnapshot.data
        if (!initialSnapshot.isMissingData && snapData != null) {
            parseCache.parse(snapData)
        } else {
            null
        }
    }

    var result by remember(environment, operation, fetchPolicy, fetchKey) {
        val init: QueryResult<TData> = when (fetchPolicy) {
            FetchPolicy.STORE_OR_NETWORK -> {
                if (initialAvailability == Availability.AVAILABLE && initialParsed != null) {
                    QueryResult.Success(initialParsed)
                } else {
                    QueryResult.Loading()
                }
            }
            FetchPolicy.STORE_AND_NETWORK -> {
                QueryResult.Loading(data = initialParsed)
            }
            FetchPolicy.NETWORK_ONLY -> {
                QueryResult.Loading()
            }
            FetchPolicy.STORE_ONLY -> {
                if (initialParsed != null) {
                    QueryResult.Success(initialParsed)
                } else {
                    QueryResult.Error(IllegalStateException("Data not available in store for STORE_ONLY query ${query.request.params.name}"))
                }
            }
        }
        mutableStateOf(init)
    }

    // Retain operation & subscribe to store updates
    DisposableEffect(environment, operation, fetchKey) {
        val retainDisposable = environment.store.retain(operation)
        val snapshot = environment.store.lookup(operation.root)
        val subDisposable = environment.store.subscribe(snapshot) { updated ->
            val updatedData = updated.data
            if (!updated.isMissingData && updatedData != null) {
                result = QueryResult.Success(parseCache.parse(updatedData))
            } else if (updated.isMissingData) {
                // Data that was available became missing: surface it instead
                // of silently keeping stale Success.
                val cached = (result as? QueryResult.Success)?.data
                    ?: (result as? QueryResult.Loading)?.data
                if (cached != null) {
                    result = QueryResult.Error(
                        io.relaykotlin.runtime.store.MissingFragmentDataException(
                            query.request.params.name,
                            operation.root.dataID,
                        ),
                        cached,
                    )
                }
            }
        }
        onDispose {
            subDisposable.dispose()
            retainDisposable.dispose()
        }
    }

    // Changing fetchKey after the first composition forces a refetch even
    // under STORE_OR_NETWORK with fresh data (React Relay semantics);
    // STORE_ONLY still never fetches.
    val fetchKeyTracker = remember { FetchKeyTracker() }

    // Execute network request if required by FetchPolicy
    LaunchedEffect(environment, operation, fetchPolicy, fetchKey) {
        val fetchKeyChanged = fetchKeyTracker.observe(fetchKey)
        val shouldFetch = when (fetchPolicy) {
            FetchPolicy.STORE_OR_NETWORK ->
                fetchKeyChanged ||
                    environment.store.check(operation) != Availability.AVAILABLE // missing or stale
            FetchPolicy.STORE_AND_NETWORK -> true
            FetchPolicy.NETWORK_ONLY -> true
            FetchPolicy.STORE_ONLY -> false
        }
        if (shouldFetch) {
            try {
                environment.execute(query.request, variables)
                val updated = environment.store.lookup(operation.root)
                val updatedData = updated.data
                if (updatedData != null) {
                    result = QueryResult.Success(parseCache.parse(updatedData))
                } else {
                    result = QueryResult.Error(IllegalStateException("Query ${query.request.params.name} returned empty data"))
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                // Partial data accompanying GraphQL errors is published before
                // execute() throws, so prefer the freshest store snapshot.
                val partial = environment.store.lookup(operation.root).data
                    ?.let { runCatching { parseCache.parse(it) }.getOrNull() }
                val cached = partial
                    ?: (result as? QueryResult.Loading)?.data
                    ?: (result as? QueryResult.Success)?.data
                result = QueryResult.Error(t, cached)
            }
        }
    }

    return result
}

private class FetchKeyTracker {
    private var seen = false
    private var previous: Any? = null

    /** Returns true when [fetchKey] differs from the previously observed key. */
    fun observe(fetchKey: Any?): Boolean {
        val changed = seen && previous != fetchKey
        seen = true
        previous = fetchKey
        return changed
    }
}
