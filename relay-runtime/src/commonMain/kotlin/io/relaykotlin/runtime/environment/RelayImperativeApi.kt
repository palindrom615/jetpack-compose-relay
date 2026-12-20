package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.network.GraphQLError
import io.relaykotlin.runtime.network.GraphQLErrorPolicy
import io.relaykotlin.runtime.query.RelayMutation
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.store.Availability
import io.relaykotlin.runtime.store.OperationDescriptor
import io.relaykotlin.runtime.store.RecordSourceProxy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/**
 * Imperative `fetchQuery` matching `react-relay` / `relay-runtime` for use outside Compose
 * (e.g., ViewModels, repositories, WorkManager).
 *
 * Default [fetchPolicy] is [FetchPolicy.STORE_OR_NETWORK], as in relay-runtime:
 * fresh cached data is returned without a network request; missing or stale
 * (invalidated) data is fetched. [FetchPolicy.STORE_ONLY] returns cached data
 * even when stale and throws only when data is missing. Because this is a
 * single-value suspend API, [FetchPolicy.STORE_AND_NETWORK] fetches and
 * returns the network result; use [fetchQueryFlow] for the cached-first
 * two-emission behavior.
 *
 * If the response carries GraphQL `errors`, partial data is published to the
 * store and a [io.relaykotlin.runtime.network.GraphQLResponseException] is
 * thrown instead of returning data. See that type for the full policy.
 */
public suspend fun <TData> fetchQuery(
    environment: RelayEnvironment,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
): TData {
    val operation = OperationDescriptor(query.request, variables)
    when (fetchPolicy) {
        FetchPolicy.STORE_OR_NETWORK -> {
            if (environment.store.check(operation) == Availability.AVAILABLE) {
                cachedData(environment, query, operation)?.let { return it }
            }
        }
        FetchPolicy.STORE_ONLY -> {
            // Stale data is still served; only missing data fails.
            if (environment.store.check(operation) != Availability.MISSING) {
                cachedData(environment, query, operation)?.let { return it }
            }
            error("Data not available in store for STORE_ONLY fetchQuery ${query.request.params.name}")
        }
        FetchPolicy.STORE_AND_NETWORK, FetchPolicy.NETWORK_ONLY -> Unit
    }
    environment.execute(query.request, variables)
    return cachedData(environment, query, operation)
        ?: error("Query ${query.request.params.name} returned empty data")
}

/**
 * Flow variant of [fetchQuery] mirroring relay-runtime's Observable return:
 * [FetchPolicy.STORE_AND_NETWORK] emits cached data first (when present, even
 * if stale), then fetches and emits the network result; a network failure
 * terminates the flow after the cached emission. Other policies emit exactly
 * once, with the same semantics as [fetchQuery]. Cancelling collection
 * cancels an in-flight fetch started by this flow (subject to the shared
 * in-flight dedup in [RelayEnvironment.execute]: other awaiters of the same
 * request are unaffected in outcome, they still receive the response).
 */
public fun <TData> fetchQueryFlow(
    environment: RelayEnvironment,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
): Flow<TData> = flow {
    val operation = OperationDescriptor(query.request, variables)
    when (fetchPolicy) {
        FetchPolicy.STORE_OR_NETWORK -> {
            if (environment.store.check(operation) == Availability.AVAILABLE) {
                cachedData(environment, query, operation)?.let {
                    emit(it)
                    return@flow
                }
            }
        }
        FetchPolicy.STORE_ONLY -> {
            if (environment.store.check(operation) != Availability.MISSING) {
                cachedData(environment, query, operation)?.let {
                    emit(it)
                    return@flow
                }
            }
            error("Data not available in store for STORE_ONLY fetchQuery ${query.request.params.name}")
        }
        FetchPolicy.STORE_AND_NETWORK -> {
            if (environment.store.check(operation) != Availability.MISSING) {
                cachedData(environment, query, operation)?.let { emit(it) }
            }
        }
        FetchPolicy.NETWORK_ONLY -> Unit
    }
    environment.execute(query.request, variables)
    emit(
        cachedData(environment, query, operation)
            ?: error("Query ${query.request.params.name} returned empty data"),
    )
}

private fun <TData> cachedData(
    environment: RelayEnvironment,
    query: RelayQuery<TData>,
    operation: OperationDescriptor,
): TData? {
    val snapshot = environment.store.lookup(operation.root)
    if (snapshot.isMissingData) return null
    return snapshot.data?.let { query.parseData(it) }
}

/**
 * Imperative `commitLocalUpdate` matching `relay-runtime`.
 */
public fun commitLocalUpdate(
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
public suspend fun <TData> commitMutation(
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
public fun <TData> requestSubscription(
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

/**
 * Callback/`Disposable` variant of [commitMutation], mirroring relay-runtime's
 * `commitMutation(environment, config): Disposable`. Runs in [scope];
 * disposing the returned handle cancels the mutation: the optimistic layer
 * is rolled back, a late server response is not published, and neither
 * callback is invoked. [onCompleted] fires only on success; GraphQL
 * `errors` and network failures go to [onError] exactly once under the
 * default [GraphQLErrorPolicy.THROW]. Under
 * [GraphQLErrorPolicy.DELIVER] (loop5 L5-8) a response with partial data
 * and errors completes normally: [onCompleted] still fires (compat) and
 * [onCompletedWithErrors] receives `(data, errors)` like
 * relay-runtime's `onCompleted(response, errors)`.
 */
public fun <TData> commitMutationDisposable(
    environment: RelayEnvironment,
    scope: kotlinx.coroutines.CoroutineScope,
    mutation: RelayMutation<TData>,
    variables: Map<String, Any?> = emptyMap(),
    optimisticResponse: Map<String, Any?>? = null,
    optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    onCompleted: ((TData?) -> Unit)? = null,
    onError: ((Throwable) -> Unit)? = null,
    onCompletedWithErrors: ((TData?, List<GraphQLError>) -> Unit)? = null,
): io.relaykotlin.runtime.store.Disposable {
    val job = scope.launch {
        try {
            val response = environment.executeMutation(
                request = mutation.request,
                variables = variables,
                optimisticResponse = optimisticResponse,
                optimisticUpdater = optimisticUpdater,
                updater = updater?.let { userUpdater ->
                    { proxy, raw -> userUpdater(proxy, raw?.let { mutation.parseData(it) }) }
                },
            )
            val result = response.data?.let { mutation.parseData(it) }
            onCompleted?.invoke(result)
            onCompletedWithErrors?.invoke(result, response.errors.orEmpty())
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            onError?.invoke(t)
        }
    }
    return RefetchDisposable(job)
}

/**
 * Callback/`Disposable` variant of [requestSubscription], mirroring
 * relay-runtime's `requestSubscription(environment, config): Disposable`.
 * [onNext] receives parsed data, or `null` for a data-less payload without
 * errors (e.g. a keepalive), which the [Flow] variant drops. A payload with
 * GraphQL `errors` publishes partial data, then terminates via [onError]
 * (no [onNext] for that payload) under the default
 * [GraphQLErrorPolicy.THROW]; under [GraphQLErrorPolicy.DELIVER] the
 * partial data reaches [onNext] and the subscription continues.
 * [onCompleted] fires when the subscription
 * completes normally. Disposing cancels collection; neither [onError] nor
 * [onCompleted] fires for disposal.
 */
public fun <TData> requestSubscriptionDisposable(
    environment: RelayEnvironment,
    scope: kotlinx.coroutines.CoroutineScope,
    subscription: RelaySubscription<TData>,
    variables: Map<String, Any?> = emptyMap(),
    updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    onNext: ((TData?) -> Unit)? = null,
    onError: ((Throwable) -> Unit)? = null,
    onCompleted: (() -> Unit)? = null,
): io.relaykotlin.runtime.store.Disposable {
    val job = scope.launch {
        try {
            environment.executeSubscription(
                request = subscription.request,
                variables = variables,
                updater = updater?.let { userUpdater ->
                    { proxy, raw -> userUpdater(proxy, raw?.let { subscription.parseData(it) }) }
                },
            ).collect { response ->
                // DELIVER: partial data accompanying errors is delivered;
                // THROW: the flow terminates via onError right after.
                if (response.errors.isNullOrEmpty() ||
                    environment.graphQLErrorPolicy == GraphQLErrorPolicy.DELIVER
                ) {
                    onNext?.invoke(response.data?.let { subscription.parseData(it) })
                }
            }
            onCompleted?.invoke()
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            onError?.invoke(t)
        }
    }
    return RefetchDisposable(job)
}

/**
 * Imperative `useClientQuery` equivalent (parity item 16): reads a
 * client-only query (client schema extension fields and/or Relay Resolvers,
 * possibly mixed with already-fetched server fields) directly from the
 * store. Never touches the network. Client-extension fields that were never
 * written read as null and do not make the result missing; server fields
 * that are missing throw, since there is no fetch to suspend on.
 */
public fun <TData> readClientQuery(
    environment: RelayEnvironment,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
): TData {
    val operation = OperationDescriptor(query.request, variables)
    val snapshot = environment.store.lookup(operation.root)
    check(!snapshot.isMissingData) {
        "Client query ${query.request.params.name} is missing server data in the store; " +
            "fetch it first or select only client fields"
    }
    return query.parseData(snapshot.data ?: emptyMap())
}
