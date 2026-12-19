package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.query.RelayMutation
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.store.Availability
import io.relaykotlin.runtime.store.OperationDescriptor
import io.relaykotlin.runtime.store.RecordSourceProxy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * Imperative `fetchQuery` matching `react-relay` / `relay-runtime` for use outside Compose
 * (e.g., ViewModels, repositories, WorkManager).
 *
 * If the response carries GraphQL `errors`, partial data is published to the
 * store and a [io.relaykotlin.runtime.network.GraphQLResponseException] is
 * thrown instead of returning data. See that type for the full policy.
 */
suspend fun <TData> fetchQuery(
    environment: RelayEnvironment,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.NETWORK_ONLY,
): TData {
    val operation = OperationDescriptor(query.request, variables)
    if (fetchPolicy == FetchPolicy.STORE_OR_NETWORK || fetchPolicy == FetchPolicy.STORE_ONLY) {
        if (environment.store.check(operation) == Availability.AVAILABLE) {
            val cached = environment.store.lookup(operation.root).data
            if (cached != null) return query.parseData(cached)
        }
        if (fetchPolicy == FetchPolicy.STORE_ONLY) {
            error("Data not available in store for STORE_ONLY fetchQuery ${query.request.params.name}")
        }
    }
    environment.execute(query.request, variables)
    val data = environment.store.lookup(operation.root).data
        ?: error("Query ${query.request.params.name} returned empty data")
    return query.parseData(data)
}

/**
 * Imperative `commitLocalUpdate` matching `relay-runtime`.
 */
fun commitLocalUpdate(
    environment: RelayEnvironment,
    updater: (RecordSourceProxy) -> Unit,
) {
    environment.commitUpdate(updater)
}

/**
 * Imperative `commitMutation` matching `relay-runtime`.
 *
 * GraphQL `errors` (with or without partial data) throw
 * [io.relaykotlin.runtime.network.GraphQLResponseException] after partial
 * data is published and the updater has run; this never returns `null`
 * merely because the server reported errors.
 */
suspend fun <TData> commitMutation(
    environment: RelayEnvironment,
    mutation: RelayMutation<TData>,
    variables: Map<String, Any?> = emptyMap(),
    optimisticResponse: Map<String, Any?>? = null,
    optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
): TData? {
    val response = environment.executeMutation(
        request = mutation.request,
        variables = variables,
        optimisticResponse = optimisticResponse,
        optimisticUpdater = optimisticUpdater,
        updater = updater?.let { userUpdater ->
            { proxy, raw -> userUpdater(proxy, raw?.let { mutation.parseData(it) }) }
        },
    )
    return response.data?.let { mutation.parseData(it) }
}

/**
 * Imperative `requestSubscription` matching `relay-runtime`.
 *
 * A payload with GraphQL `errors` first emits its partial data (if any),
 * then terminates the flow with
 * [io.relaykotlin.runtime.network.GraphQLResponseException].
 */
fun <TData> requestSubscription(
    environment: RelayEnvironment,
    subscription: RelaySubscription<TData>,
    variables: Map<String, Any?> = emptyMap(),
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
): Flow<TData> {
    return environment.executeSubscription(
        request = subscription.request,
        variables = variables,
        updater = updater?.let { userUpdater ->
            { proxy, raw -> userUpdater(proxy, raw?.let { subscription.parseData(it) }) }
        },
    ).mapNotNull { resp -> resp.data?.let { subscription.parseData(it) } }
}
