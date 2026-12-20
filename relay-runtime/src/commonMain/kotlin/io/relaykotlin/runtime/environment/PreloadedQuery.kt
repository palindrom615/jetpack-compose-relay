package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.RelayInternalApi
import io.relaykotlin.runtime.network.GraphQLError
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.store.Availability
import io.relaykotlin.runtime.store.Disposable
import io.relaykotlin.runtime.store.OperationDescriptor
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
     * Suspends until the preload fetch completes (no-op if none was
     * started) and returns the GraphQL `errors` delivered with its data
     * under `GraphQLErrorPolicy.DELIVER` (loop5 L5-8); empty otherwise.
     * Under THROW the fetch failure is thrown here instead.
     */
    @OptIn(RelayInternalApi::class)
    public suspend fun awaitFetch(): List<GraphQLError> =
        deferred?.await().orEmpty()

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        @OptIn(RelayInternalApi::class)
        deferred?.cancel()
        retainDisposable.dispose()
    }
}

/**
 * Starts fetching a [RelayQuery] outside of composition (Render-as-You-Fetch),
 * retaining its operation until the returned handle is disposed.
 */
public fun <TData> loadQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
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
            environment.execute(query.request, variables).errors.orEmpty()
        }
    } else {
        null
    }
    @OptIn(RelayInternalApi::class)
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
