@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.startMetadataDirectedQuery
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.OperationDescriptor

@Immutable
public sealed interface QueryResult<out TData> {
    public data class Loading<out TData>(val data: TData? = null) : QueryResult<TData>

    /**
     * [errors] carries GraphQL field errors that accompanied [data]
     * under `GraphQLErrorPolicy.DELIVER` (the default since loop6
     * L6-10); empty for error-free fetches and store-only/cached
     * reads. Under opt-in THROW such errors surface as [Error]
     * instead. The default keeps `Success(data)` source-compatible.
     */
    public data class Success<out TData>(
        val data: TData,
        val errors: List<GraphQLError> = emptyList(),
    ) : QueryResult<TData>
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
 * [fold] variant whose success branch also receives the DELIVER-policy
 * GraphQL [QueryResult.Success.errors] (loop8); [fold]'s `onSuccess`
 * drops them. Errors describe the fetch that produced the data: a
 * later store update clears them (the updated data no longer carries
 * that fetch's errors), so a non-empty list always belongs to the
 * most recent fetch.
 */
public inline fun <TData, R> QueryResult<TData>.foldWithErrors(
    onLoading: (cachedData: TData?) -> R,
    onError: (throwable: Throwable, cachedData: TData?) -> R,
    onSuccess: (data: TData, errors: List<GraphQLError>) -> R,
): R = when (this) {
    is QueryResult.Loading -> onLoading(data)
    is QueryResult.Error -> onError(throwable, data)
    is QueryResult.Success -> onSuccess(data, errors)
}

/**
 * Fetches and subscribes to a [RelayQuery] in Jetpack Compose / Compose Multiplatform.
 *
 * Retains the query in [RelayStore] for the lifetime of the Composable and automatically
 * recomposes when normalized records read by this query change.
 *
 * When the query document carries `@live` / `@client_polling(interval:)`
 * (metadata on the request; loop5 L5-3), polling / the live stream
 * auto-starts while composed and stops on unmount / variables /
 * fetchKey change. This hook owns the initial fetch per [fetchPolicy],
 * so the directive handle does no initial fetch of its own (no double
 * fetch); interval polls and live pushes publish into the store and
 * recompose through the normal subscription. Poll failures keep the
 * last data and report to [onDirectiveError] (polling continues); a
 * live-stream failure reports to [onDirectiveError] and terminates the
 * stream, also keeping the last data. Pass
 * [enableDirectiveLivePolling] = false to opt out (e.g. when driving
 * `usePollingQuery`/`useLiveQuery`/`startDirectedQuery` explicitly —
 * those hooks already opt out here so they do not double-start).
 *
 * Client edges selected on the query (loop6 L6-1, loop8): when the
 * only missing data is a missing client edge, only the compiler-
 * generated client-edge query is fetched — the whole query is not
 * refetched under `STORE_OR_NETWORK`, and `STORE_ONLY` still fetches
 * the edge (it never fetches the query itself), rendering [QueryResult.Loading]
 * until the edge lands. Edge-fetch failures retry a bounded number
 * of times, then surface as [QueryResult.Error]; a later trigger
 * (fetchKey/variables change, or a store update changing the
 * missing-edge set) retries.
 */
@Composable
public fun <TData> useLazyLoadQuery(
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    fetchKey: Any? = null,
    enableDirectiveLivePolling: Boolean = true,
    onDirectiveError: ((Throwable) -> Unit)? = null,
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
    val (initialAvailability, initialSnapshot) = remember(environment, operation, fetchPolicy, fetchKey) {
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
                } else if (initialSnapshot.isMissingOnlyClientEdges) {
                    // Loop8: STORE_ONLY never fetches the query, but
                    // the missing client edge is fetched (see the
                    // edge effect below); Loading until it lands.
                    QueryResult.Loading()
                } else {
                    QueryResult.Error(IllegalStateException("Data not available in store for STORE_ONLY query ${query.request.params.name}"))
                }
            }
        }
        mutableStateOf(init)
    }

    // Missing client edges (loop8): tracked from the initial snapshot
    // and every store update; the edge effect below fetches them once
    // the policy's own fetch has settled (mainFetchSettled), so
    // NETWORK_ONLY/STORE_AND_NETWORK do not race their main fetch.
    var missingEdgeKey by remember(environment, operation, fetchPolicy, fetchKey) {
        mutableStateOf(initialSnapshot.missingClientEdgeKey())
    }
    var mainFetchSettled by remember(environment, operation, fetchPolicy, fetchKey) {
        mutableStateOf(false)
    }
    val edgeFetchTracker = remember(environment, operation, fetchPolicy, fetchKey) {
        object { var attemptedKey: String? = null }
    }

    fun cachedData(): TData? = (result as? QueryResult.Success)?.data
        ?: (result as? QueryResult.Loading)?.data
        ?: (result as? QueryResult.Error)?.data

    // Applies a store snapshot to [result]. [fromRegistration] is the
    // atomic-registration reconcile (loop8): the snapshot was re-read
    // because a publish landed between composition and effect, so
    // under STORE_OR_NETWORK (when now available) / STORE_ONLY it
    // settles Loading to Success directly — no fetch is coming to do
    // it (STORE_ONLY never fetches; STORE_OR_NETWORK's effect sees
    // the data available and skips). Plain subscription updates keep
    // the loop5 rule: Loading is not flipped while a fetch is in
    // flight.
    fun applyStoreSnapshot(
        updated: io.github.palindrom615.relay.runtime.store.Snapshot,
        fromRegistration: Boolean,
    ) {
        missingEdgeKey = updated.missingClientEdgeKey()
        val updatedData = updated.data
        if (!updated.isMissingData && updatedData != null) {
            val parsed = parseCache.parse(updatedData)
            result = when (val current = result) {
                is QueryResult.Loading -> {
                    val settleFromStore = fromRegistration && when (fetchPolicy) {
                        FetchPolicy.STORE_ONLY -> true
                        FetchPolicy.STORE_OR_NETWORK ->
                            environment.store.check(operation) == Availability.AVAILABLE
                        FetchPolicy.STORE_AND_NETWORK,
                        FetchPolicy.NETWORK_ONLY -> false
                    }
                    if (settleFromStore) {
                        QueryResult.Success(parsed)
                    } else {
                        // Refresh cached data; the fetch's completion
                        // settles Success/Error. NETWORK_ONLY keeps
                        // hiding cached data until then.
                        QueryResult.Loading(
                            data = if (fetchPolicy == FetchPolicy.NETWORK_ONLY) {
                                current.data
                            } else {
                                parsed
                            },
                        )
                    }
                }
                // Loop8: DELIVER errors describe the fetch that
                // produced the previous data; a store update's data
                // does not carry them, so they clear here instead of
                // persisting forever.
                is QueryResult.Success -> QueryResult.Success(parsed)
                // Data arriving after an error is a recovery.
                is QueryResult.Error -> QueryResult.Success(parsed)
            }
        } else if (updated.isMissingOnlyClientEdges) {
            // Only a client edge is missing: the edge effect fetches
            // it; keep cached data visible as Loading meanwhile
            // (NETWORK_ONLY hides it until its fetch settles).
            val cached = if (fetchPolicy == FetchPolicy.NETWORK_ONLY && !mainFetchSettled) {
                null
            } else {
                cachedData()
            }
            result = QueryResult.Loading(cached)
        } else if (result is QueryResult.Loading) {
            // Fetch still in flight with partial data in the store
            // (e.g. the first @defer chunk, loop5 L5-6): render the
            // partial snapshot under Loading. Since loop8 absent
            // fields are no longer written as null, such a snapshot
            // is isMissingData with the present fields in data —
            // discarding it regressed progressive rendering to
            // Loading(null). parseData may reject a too-partial
            // shape; then keep whatever was already showing.
            // NETWORK_ONLY hides cached/partial data until settle.
            if (fetchPolicy != FetchPolicy.NETWORK_ONLY || mainFetchSettled) {
                val partial = updatedData
                    ?.takeIf { it.hasPresentValue() }
                    ?.let { data ->
                        runCatching { parseCache.parse(data) }.getOrNull()
                    }
                if (partial != null) {
                    result = QueryResult.Loading(partial)
                }
            }
        } else {
            // Missing data after Success/Error, or a deleted root
            // record (reader reports data == null with
            // isMissingData == false for a deleted record, loop5
            // L5-1): surface it instead of silently keeping stale
            // data.
            val cached = cachedData()
            if (result is QueryResult.Success || cached != null) {
                result = QueryResult.Error(
                    io.github.palindrom615.relay.runtime.store.MissingFragmentDataException(
                        query.request.params.name,
                        operation.root.dataID,
                    ),
                    cached,
                )
            }
        }
    }

    // Retain operation & subscribe to store updates. fetchPolicy is an
    // effect key (loop5 L5-1): result state is remembered per policy, so
    // a policy change must resubscribe or this callback would keep
    // writing to the previous policy's state object. Registration is
    // atomic against the composition-time snapshot version (loop8,
    // subscribeCurrent): a publish between composition and effect
    // reconciles [result] from the re-read instead of being lost —
    // previously STORE_ONLY could stay stale forever.
    DisposableEffect(environment, operation, fetchPolicy, fetchKey) {
        val retainDisposable = environment.store.retain(operation)
        val subDisposable = environment.store.subscribeCurrent(
            selector = operation.root,
            initial = null,
            onCurrent = { fresh, _ -> applyStoreSnapshot(fresh, fromRegistration = true) },
        ) { updated, _ ->
            applyStoreSnapshot(updated, fromRegistration = false)
        }
        onDispose {
            subDisposable.dispose()
            retainDisposable.dispose()
        }
    }

    // @live/@client_polling document directives (loop5 L5-3): auto-start
    // polling / the live stream while composed. STORE_ONLY for the
    // handle's initial fetch — the LaunchedEffect below owns the initial
    // load per fetchPolicy, so this never double-fetches. Null (no
    // metadata) is a no-op. Restarted on operation/fetchKey change so a
    // variables change polls/streams the new variables.
    val directiveScope = rememberCoroutineScope()
    val currentOnDirectiveError by rememberUpdatedState(onDirectiveError)
    DisposableEffect(environment, operation, fetchKey, enableDirectiveLivePolling) {
        val directiveDisposable = if (enableDirectiveLivePolling) {
            startMetadataDirectedQuery(
                environment = environment,
                scope = directiveScope,
                query = query,
                variables = variables,
                fetchPolicy = FetchPolicy.STORE_ONLY,
            ) { currentOnDirectiveError?.invoke(it) }
        } else {
            null
        }
        onDispose { directiveDisposable?.dispose() }
    }

    // Changing fetchKey after the first composition forces a refetch even
    // under STORE_OR_NETWORK with fresh data (React Relay semantics);
    // STORE_ONLY still never fetches the query itself (client edges aside).
    val fetchKeyTracker = remember { FetchKeyTracker() }

    // Execute network request if required by FetchPolicy. When the
    // only missing data is a client edge, the whole query is NOT
    // refetched (loop8): the edge effect below fetches just the
    // edge query, under STORE_ONLY too.
    LaunchedEffect(environment, operation, fetchPolicy, fetchKey) {
        val fetchKeyChanged = fetchKeyTracker.observe(fetchKey)
        val missingOnlyClientEdges =
            environment.store.lookup(operation.root).isMissingOnlyClientEdges
        val shouldFetch = when (fetchPolicy) {
            FetchPolicy.STORE_OR_NETWORK ->
                fetchKeyChanged ||
                    (!missingOnlyClientEdges &&
                        environment.store.check(operation) != Availability.AVAILABLE)
            FetchPolicy.STORE_AND_NETWORK -> true
            FetchPolicy.NETWORK_ONLY -> true
            FetchPolicy.STORE_ONLY -> false
        }
        if (shouldFetch) {
            try {
                val response = environment.execute(query.request, variables)
                // Client edges selected directly on the query (loop6
                // L6-1); edges inside fragment spreads are fetched by
                // useFragment. No-op when nothing is missing.
                fetchClientEdgesWithRetry {
                    environment.fetchMissingClientEdges(operation)
                }
                val updated = environment.store.lookup(operation.root)
                missingEdgeKey = updated.missingClientEdgeKey()
                edgeFetchTracker.attemptedKey = missingEdgeKey
                val updatedData = updated.data
                if (!updated.isMissingData && updatedData != null) {
                    result = QueryResult.Success(
                        parseCache.parse(updatedData),
                        response.errors.orEmpty(),
                    )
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
                val cached = partial ?: cachedData()
                result = QueryResult.Error(t, cached)
            }
        }
        mainFetchSettled = true
    }

    // Client-edge-only fetch (loop8): runs when missing edges remain
    // after the policy's own fetch settled — STORE_ONLY (which never
    // fetches the query), STORE_OR_NETWORK with only edges missing,
    // or an external store update that introduced a missing edge
    // after settling. Bounded retry; failure surfaces as Error with
    // cached data, and a changed missing-edge set (or fetchKey /
    // variables change) is a new trigger that retries.
    LaunchedEffect(
        environment, operation, fetchPolicy, fetchKey, missingEdgeKey, mainFetchSettled,
    ) {
        if (mainFetchSettled &&
            missingEdgeKey.isNotEmpty() &&
            edgeFetchTracker.attemptedKey != missingEdgeKey &&
            result !is QueryResult.Error
        ) {
            edgeFetchTracker.attemptedKey = missingEdgeKey
            try {
                var finalSnapshot: io.github.palindrom615.relay.runtime.store.Snapshot? = null
                fetchClientEdgesWithRetry {
                    finalSnapshot = environment.fetchMissingClientEdges(operation)
                }
                val snap = finalSnapshot ?: environment.store.lookup(operation.root)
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

/**
 * Typed-variables [useLazyLoadQuery] (loop6 L6-2): [variables] must be
 * the generated `Variables` bound to [query]'s exact type, e.g.
 * `useLazyLoadQuery(ViewerQuery, ViewerQuery.Variables(id = id))`.
 * Delegates to the Map overload; see [RelayVariables].
 */
@Composable
public fun <TData, TQuery : RelayQuery<TData>> useLazyLoadQuery(
    query: TQuery,
    variables: RelayVariables<TQuery>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    fetchKey: Any? = null,
    enableDirectiveLivePolling: Boolean = true,
    onDirectiveError: ((Throwable) -> Unit)? = null,
): QueryResult<TData> = useLazyLoadQuery(
    query = query,
    variables = variables.toVariablesMap(),
    fetchPolicy = fetchPolicy,
    fetchKey = fetchKey,
    enableDirectiveLivePolling = enableDirectiveLivePolling,
    onDirectiveError = onDirectiveError,
)

/** True when a (possibly partial) reader snapshot carries any actual
 * field value, as opposed to an all-null missing shape. */
private fun Map<String, Any?>.hasPresentValue(): Boolean =
    values.any { value ->
        when (value) {
            null -> false
            is Map<*, *> -> @Suppress("UNCHECKED_CAST")
                (value as Map<String, Any?>).hasPresentValue()
            is List<*> -> value.any { it != null }
            else -> true
        }
    }
