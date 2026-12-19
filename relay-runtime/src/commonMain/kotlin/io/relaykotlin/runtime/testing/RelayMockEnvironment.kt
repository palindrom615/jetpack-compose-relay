package io.relaykotlin.runtime.testing

import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.environment.RelayLogger
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.StoreLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

public data class PendingOperation(
    val params: RequestParameters,
    val variables: Map<String, Any?>,
    internal val deferred: CompletableDeferred<GraphQLResponse>,
)

/** A subscription started against a [RelayMockEnvironment], awaiting test-driven payloads. */
public class PendingSubscription internal constructor(
    public val params: RequestParameters,
    public val variables: Map<String, Any?>,
    internal val channel: Channel<GraphQLResponse>,
)

/**
 * Test controls for [RelayMockEnvironment], mirroring relay-test-utils'
 * `mock` object (parity item 21): pending query/mutation operations can be
 * resolved/rejected individually or most-recent-first, subscriptions can be
 * driven payload-by-payload, and [clear] resets everything between tests.
 *
 * Separation decision: this stays in the runtime artifact under the
 * `io.relaykotlin.runtime.testing` package. A separate `relay-test-utils`
 * artifact cannot re-export these types without either breaking the public
 * API or a circular dependency (the mock environment extends
 * [RelayEnvironment], so a runtime-side typealias into a test-utils module
 * would make the runtime depend on test-utils). The package boundary is
 * the separation; see docs/testing-and-previews.md.
 */
public class MockFunctions {
    private val pending = mutableListOf<PendingOperation>()
    private val pendingSubscriptions = mutableListOf<PendingSubscription>()
    private val queuedResolvers = ArrayDeque<(RequestParameters, Map<String, Any?>) -> GraphQLResponse>()
    private val queuedSubscriptionResolvers =
        ArrayDeque<(RequestParameters, Map<String, Any?>) -> Flow<GraphQLResponse>>()

    internal suspend fun handleFetch(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): GraphQLResponse {
        val queued = queuedResolvers.removeFirstOrNull()
        if (queued != null) {
            return queued(params, variables)
        }
        val deferred = CompletableDeferred<GraphQLResponse>()
        pending.add(PendingOperation(params, variables, deferred))
        return deferred.await()
    }

    internal fun handleSubscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> {
        val queued = queuedSubscriptionResolvers.removeFirstOrNull()
        if (queued != null) return queued(params, variables)
        val subscription = PendingSubscription(params, variables, Channel(Channel.UNLIMITED))
        pendingSubscriptions.add(subscription)
        return flow {
            try {
                for (payload in subscription.channel) {
                    emit(payload)
                }
            } finally {
                pendingSubscriptions.remove(subscription)
            }
        }
    }

    public fun queueOperationResolver(resolver: (RequestParameters, Map<String, Any?>) -> GraphQLResponse) {
        queuedResolvers.addLast(resolver)
    }

    /** Queues a flow factory for the next subscription (subscription preview). */
    public fun queueSubscriptionResolver(
        resolver: (RequestParameters, Map<String, Any?>) -> Flow<GraphQLResponse>,
    ) {
        queuedSubscriptionResolvers.addLast(resolver)
    }

    public fun getAllOperations(): List<PendingOperation> = pending.toList()

    /** Most recent pending operation; throws if there is none (relay-test-utils behavior). */
    public fun getMostRecentOperation(): PendingOperation =
        pending.lastOrNull() ?: error("No pending Relay operations.")

    public fun resolveMostRecentOperation(resolver: (PendingOperation) -> GraphQLResponse) {
        val op = pending.removeLastOrNull()
            ?: error("No pending Relay operations to resolve.")
        op.deferred.complete(resolver(op))
    }

    public fun resolveOperation(operation: PendingOperation, payload: GraphQLResponse) {
        check(pending.remove(operation)) { "Operation is not pending: ${operation.params.name}" }
        operation.deferred.complete(payload)
    }

    public fun rejectMostRecentOperation(error: Throwable) {
        val op = pending.removeLastOrNull()
            ?: error("No pending Relay operations to reject.")
        op.deferred.completeExceptionally(error)
    }

    public fun rejectOperation(operation: PendingOperation, error: Throwable) {
        check(pending.remove(operation)) { "Operation is not pending: ${operation.params.name}" }
        operation.deferred.completeExceptionally(error)
    }

    public fun getAllSubscriptions(): List<PendingSubscription> = pendingSubscriptions.toList()

    public fun getMostRecentSubscription(): PendingSubscription =
        pendingSubscriptions.lastOrNull() ?: error("No pending Relay subscriptions.")

    /** Pushes the next payload to the most recent subscription. */
    public fun nextMostRecentSubscription(payload: GraphQLResponse) {
        getMostRecentSubscription().channel.trySend(payload)
    }

    public fun nextSubscription(subscription: PendingSubscription, payload: GraphQLResponse) {
        subscription.channel.trySend(payload)
    }

    /** Terminates the most recent subscription with [error]. */
    public fun errorMostRecentSubscription(error: Throwable) {
        val subscription = pendingSubscriptions.removeLastOrNull()
            ?: error("No pending Relay subscriptions to error.")
        subscription.channel.close(error)
    }

    /** Completes the most recent subscription normally. */
    public fun completeMostRecentSubscription() {
        val subscription = pendingSubscriptions.removeLastOrNull()
            ?: error("No pending Relay subscriptions to complete.")
        subscription.channel.close()
    }

    /**
     * Resets all mock state: queued resolvers are dropped, pending
     * operations are cancelled (awaiters get [CancellationException]
     * instead of hanging forever — a deliberate deviation from
     * relay-test-utils, which silently drops them), and pending
     * subscriptions are completed.
     */
    public fun clear() {
        queuedResolvers.clear()
        queuedSubscriptionResolvers.clear()
        val operations = pending.toList()
        pending.clear()
        operations.forEach {
            it.deferred.completeExceptionally(CancellationException("Mock environment cleared"))
        }
        val subscriptions = pendingSubscriptions.toList()
        pendingSubscriptions.clear()
        subscriptions.forEach { it.channel.close() }
    }
}

public class RelayMockEnvironment internal constructor(
    public val mock: MockFunctions,
    network: Network,
    store: RelayStore = RelayStore(),
    logger: RelayLogger? = null,
) : RelayEnvironment(network = network, store = store, logger = logger)

public fun createMockEnvironment(
    store: RelayStore = RelayStore(),
    logger: RelayLogger? = null,
): RelayMockEnvironment {
    val mock = MockFunctions()
    val network = Network.create(
        fetchFn = { params, vars -> mock.handleFetch(params, vars) },
        subscribeFn = { params, vars -> mock.handleSubscribe(params, vars) },
    )
    return RelayMockEnvironment(mock = mock, network = network, store = store, logger = logger)
}

/**
 * Mirrors Meta Relay `MockPayloadGenerator`: walks a [NormalizationOperation]
 * and synthesizes a complete, valid [GraphQLResponse] for Compose
 * `@Preview`s and tests (parity item 21).
 *
 * Mock resolvers are keyed by parent type; returning `null` means "use the
 * default". To mock a field as GraphQL `null`, return [Null] — it works
 * for scalar and linked fields alike. [generate]'s `pluralCount` controls
 * how many items plural linked fields get (each with its own mock id).
 * Mock ids are allocated atomically, so concurrent generation never
 * duplicates an id; [resetIdCounter] restores determinism between tests.
 */
public object MockPayloadGenerator {
    /** Sentinel mock-resolver return value meaning "this field is null". */
    public object Null {
        override fun toString(): String = "MockPayloadGenerator.Null"
    }

    private val idLock = StoreLock()
    private var nextId = 1

    public fun resetIdCounter() {
        idLock.withLock { nextId = 1 }
    }

    private fun allocateId(): Int = idLock.withLock { nextId++ }

    public fun generate(
        operation: NormalizationOperation,
        mockResolvers: Map<String, (fieldName: String) -> Any?> = emptyMap(),
        pluralCount: Int = 1,
    ): GraphQLResponse {
        require(pluralCount >= 0) { "pluralCount must be >= 0, was $pluralCount" }
        val data = generateSelections(operation.selections, "Query", mockResolvers, pluralCount)
        return GraphQLResponse(data = data)
    }

    private fun generateSelections(
        selections: List<NormalizationSelection>,
        parentType: String,
        mockResolvers: Map<String, (String) -> Any?>,
        pluralCount: Int,
    ): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>()
        for (sel in selections) {
            when (sel) {
                is NormalizationSelection.ScalarField -> {
                    val custom = mockResolvers[parentType]?.invoke(sel.name)
                    map[sel.responseKey] = when {
                        custom === Null -> null
                        custom != null -> custom
                        else -> defaultScalar(sel.name, parentType)
                    }
                }
                is NormalizationSelection.LinkedField -> {
                    val custom = mockResolvers[parentType]?.invoke(sel.name)
                    if (custom === Null) {
                        map[sel.responseKey] = null
                    } else {
                        val childType = sel.concreteType ?: "MockType"
                        if (sel.plural) {
                            map[sel.responseKey] = List(pluralCount) {
                                generateSelections(sel.selections, childType, mockResolvers, pluralCount) +
                                    ("__typename" to childType)
                            }
                        } else {
                            map[sel.responseKey] =
                                generateSelections(sel.selections, childType, mockResolvers, pluralCount) +
                                    ("__typename" to childType)
                        }
                    }
                }
                is NormalizationSelection.InlineFragment -> {
                    map.putAll(generateSelections(sel.selections, sel.type, mockResolvers, pluralCount))
                }
                is NormalizationSelection.Condition -> {
                    map.putAll(generateSelections(sel.selections, parentType, mockResolvers, pluralCount))
                }
                is NormalizationSelection.Defer -> {
                    map.putAll(generateSelections(sel.selections, parentType, mockResolvers, pluralCount))
                }
                is NormalizationSelection.Stream -> {
                    map.putAll(generateSelections(sel.selections, parentType, mockResolvers, pluralCount))
                }
                is NormalizationSelection.TypeDiscriminator -> {
                    map[sel.abstractKey] = parentType
                }
                is NormalizationSelection.ScalarHandle -> {
                    // Declarative directives (@deleteRecord/@deleteEdge) need
                    // the field value in the mock payload to fire end-to-end.
                    val custom = mockResolvers[parentType]?.invoke(sel.name)
                    map[sel.responseKey] = when {
                        custom === Null -> null
                        custom != null -> custom
                        else -> defaultScalar(sel.name, parentType)
                    }
                }
                is NormalizationSelection.RelayResolver -> {
                    // Mock the root fragment's server fields; the resolver
                    // value itself is computed by the registered resolver.
                    sel.fragment?.let {
                        map.putAll(generateSelections(it.selections, it.type, mockResolvers, pluralCount))
                    }
                }
                is NormalizationSelection.LinkedHandle,
                is NormalizationSelection.ClientExtension,
                -> Unit
            }
        }
        return map
    }

    private fun defaultScalar(fieldName: String, parentType: String): Any = when {
        fieldName == "id" -> "<$parentType-mock-id-${allocateId()}>"
        fieldName.startsWith("is") || fieldName.startsWith("has") -> true
        fieldName.contains("count", ignoreCase = true) || fieldName.contains("likes", ignoreCase = true) -> 42
        else -> "<mock-value-for-field-\"$fieldName\">"
    }
}
