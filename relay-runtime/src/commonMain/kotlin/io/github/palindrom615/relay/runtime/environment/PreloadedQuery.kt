package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.RelayInternalApi
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Handle returned by [loadQuery] for Relay Render-as-You-Fetch
 * (`usePreloadedQuery`). Retains the operation in the store from creation
 * until [dispose]; disposing cancels an in-flight fetch and releases the
 * retain (records then become GC-eligible). Dispose is idempotent.
 *
 * Lives in the runtime (moved from relay-compose in parity item 17) so
 * entrypoint preloading can bundle queries without a Compose dependency;
 * relay-compose re-exports it as a typealias.
 */
public class PreloadedQuery<TData>(
    public val environment: RelayEnvironment,
    public val query: RelayQuery<TData>,
    public val variables: Map<String, Any?>,
    public val fetchPolicy: FetchPolicy,
    public val operation: OperationDescriptor,
    @RelayInternalApi public val deferred: Deferred<List<GraphQLError>>?,
    private val retainDisposable: Disposable,
) : Disposable {
    public var isDisposed: Boolean = false
        private set

    /**
     * Auto-started `@live`/`@client_polling` handle (loop5 L5-3), set by
     * [loadQuery] before the handle is returned; disposed with it.
     */
    internal var directiveDisposable: Disposable? = null

    /**
     * Suspends until the preload fetch completes (no-op if none was
     * started) and returns the GraphQL `errors` delivered with its data
     * under `GraphQLErrorPolicy.DELIVER` (the default since loop6
     * L6-10); empty for error-free fetches. Under opt-in THROW (or for
     * errors without data) the fetch failure is thrown here instead.
     */
    @OptIn(RelayInternalApi::class)
    public suspend fun awaitFetch(): List<GraphQLError> =
        deferred?.await().orEmpty()

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        directiveDisposable?.dispose()
        directiveDisposable = null
        @OptIn(RelayInternalApi::class)
        deferred?.cancel()
        retainDisposable.dispose()
    }
}

/**
 * Starts fetching a [RelayQuery] outside of composition (Render-as-You-Fetch),
 * retaining its operation until the returned handle is disposed.
 *
 * When the query document carries `@live` / `@client_polling(interval:)`
 * (metadata on the request; loop5 L5-3), polling / the live stream
 * auto-starts in [scope] alongside the preload fetch — the directive
 * handle itself does no initial fetch, so there is no double fetch —
 * and stops when the returned handle is disposed. Poll/live failures
 * after the initial load report to [onDirectiveError] (polling
 * continues; a live-stream failure terminates the stream). Pass
 * [enableDirectiveLivePolling] = false to opt out (e.g. when the caller
 * drives [startDirectedQuery] itself). [fetchQuery] deliberately does
 * not auto-start: it is a single-value call with no lifecycle handle to
 * stop polling/streaming.
 */
public fun <TData> loadQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    enableDirectiveLivePolling: Boolean = true,
    onDirectiveError: ((Throwable) -> Unit)? = null,
): PreloadedQuery<TData> {
    val operation = OperationDescriptor(query.request, variables)
    val retain = environment.store.retain(operation)
    val shouldFetch = when (fetchPolicy) {
        FetchPolicy.STORE_OR_NETWORK ->
            environment.store.check(operation) != Availability.AVAILABLE // missing or stale
        FetchPolicy.STORE_AND_NETWORK -> true
        FetchPolicy.NETWORK_ONLY -> true
        FetchPolicy.STORE_ONLY -> false
    }
    val deferred = if (shouldFetch) {
        scope.async {
            val errors = environment.execute(query.request, variables).errors.orEmpty()
            // Client edges selected directly on the query (loop6 L6-1).
            environment.fetchMissingClientEdges(operation)
            errors
        }
    } else {
        null
    }
    @OptIn(RelayInternalApi::class)
    val preloaded = PreloadedQuery(
        environment = environment,
        query = query,
        variables = variables,
        fetchPolicy = fetchPolicy,
        operation = operation,
        deferred = deferred,
        retainDisposable = retain,
    )
    if (enableDirectiveLivePolling) {
        // STORE_ONLY: the preload fetch above owns the initial load.
        preloaded.directiveDisposable = startMetadataDirectedQuery(
            environment = environment,
            scope = scope,
            query = query,
            variables = variables,
            fetchPolicy = FetchPolicy.STORE_ONLY,
            onError = onDirectiveError,
        )
    }
    return preloaded
}

/**
 * Typed-variables [loadQuery] (loop6 L6-2): [variables] must be the
 * generated `Variables` bound to [query]'s exact type. Delegates to the
 * Map overload; see [RelayVariables].
 */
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
