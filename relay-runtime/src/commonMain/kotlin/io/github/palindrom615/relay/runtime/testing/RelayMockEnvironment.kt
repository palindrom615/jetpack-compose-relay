package io.github.palindrom615.relay.runtime.testing

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.RelayLogger
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.StoreLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * A query/mutation awaiting test-driven resolution. [operation] is the
 * request's normalization AST (loop5 L5-10), so the canonical
 * relay-test-utils flow works without capturing the request separately:
 * `resolveMostRecentOperation { MockPayloadGenerator.generate(it.operation) }`.
 * It is an empty operation named after [params] only when the pending
 * operation was created without a request (direct `Network.execute`
 * params-only calls).
 */
public data class PendingOperation(
    val params: RequestParameters,
    val variables: Map<String, Any?>,
    val operation: NormalizationOperation = NormalizationOperation(name = params.name),
    internal val deferred: CompletableDeferred<GraphQLResponse>,
)

/** A subscription started against a [RelayMockEnvironment], awaiting test-driven payloads. */
public class PendingSubscription internal constructor(
    public val params: RequestParameters,
    public val variables: Map<String, Any?>,
    internal val channel: Channel<GraphQLResponse>,
    /** The subscription's normalization AST; see [PendingOperation.operation]. */
    public val operation: NormalizationOperation = NormalizationOperation(name = params.name),
)

/**
 * Test controls for [RelayMockEnvironment], mirroring relay-test-utils'
 * `mock` object (parity item 21): pending query/mutation operations can be
 * resolved/rejected individually or most-recent-first, subscriptions can be
 * driven payload-by-payload, and [clear] resets everything between tests.
 *
 * Thread safety (loop5 L5-10): all pending/queued state is guarded by a
 * lock; user resolvers, deferred completion, and channel close run
 * outside it. Cancelling the coroutine awaiting a pending operation
 * removes it from the pending list (no leak); resolving an operation
 * that was already cancelled/resolved fails fast.
 *
 * Separation decision: this stays in the runtime artifact under the
 * `io.github.palindrom615.relay.runtime.testing` package. A separate `relay-test-utils`
 * artifact cannot re-export these types without either breaking the public
 * API or a circular dependency (the mock environment extends
 * [RelayEnvironment], so a runtime-side typealias into a test-utils module
 * would make the runtime depend on test-utils). The package boundary is
 * the separation; see docs/testing-and-previews.md.
 */
public class MockFunctions {
    private val lock = StoreLock()
    private val pending = mutableListOf<PendingOperation>()
    private val pendingSubscriptions = mutableListOf<PendingSubscription>()
    private val queuedResolvers = ArrayDeque<(RequestParameters, Map<String, Any?>) -> GraphQLResponse>()
    private val queuedSubscriptionResolvers =
        ArrayDeque<(RequestParameters, Map<String, Any?>) -> Flow<GraphQLResponse>>()

    internal suspend fun handleFetch(
        params: RequestParameters,
        variables: Map<String, Any?>,
        operation: NormalizationOperation? = null,
    ): GraphQLResponse {
        val queued = lock.withLock { queuedResolvers.removeFirstOrNull() }
        if (queued != null) {
            return queued(params, variables)
        }
        val deferred = CompletableDeferred<GraphQLResponse>()
        val pendingOperation = PendingOperation(
            params = params,
            variables = variables,
            operation = operation ?: NormalizationOperation(name = params.name),
            deferred = deferred,
        )
        lock.withLock { pending.add(pendingOperation) }
        return try {
            deferred.await()
        } finally {
            // Resolved/rejected operations were already removed by the
            // resolving call; a cancelled awaiter removes its own entry
            // here instead of leaking it (loop5 L5-10).
            lock.withLock { pending.remove(pendingOperation) }
        }
    }

    internal fun handleSubscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
        operation: NormalizationOperation? = null,
    ): Flow<GraphQLResponse> {
        val queued = lock.withLock { queuedSubscriptionResolvers.removeFirstOrNull() }
        if (queued != null) return queued(params, variables)
        val subscription = PendingSubscription(
            params = params,
            variables = variables,
            channel = Channel(Channel.UNLIMITED),
            operation = operation ?: NormalizationOperation(name = params.name),
        )
        lock.withLock { pendingSubscriptions.add(subscription) }
        return flow {
            try {
                for (payload in subscription.channel) {
                    emit(payload)
                }
            } finally {
                lock.withLock { pendingSubscriptions.remove(subscription) }
            }
        }
    }

    public fun queueOperationResolver(resolver: (RequestParameters, Map<String, Any?>) -> GraphQLResponse) {
        lock.withLock { queuedResolvers.addLast(resolver) }
    }

    /** Queues a flow factory for the next subscription (subscription preview). */
    public fun queueSubscriptionResolver(
        resolver: (RequestParameters, Map<String, Any?>) -> Flow<GraphQLResponse>,
    ) {
        lock.withLock { queuedSubscriptionResolvers.addLast(resolver) }
    }

    public fun getAllOperations(): List<PendingOperation> =
        lock.withLock { pending.toList() }

    /** Most recent pending operation; throws if there is none (relay-test-utils behavior). */
    public fun getMostRecentOperation(): PendingOperation =
        lock.withLock { pending.lastOrNull() } ?: error("No pending Relay operations.")

    public fun resolveMostRecentOperation(resolver: (PendingOperation) -> GraphQLResponse) {
        val op = lock.withLock { pending.removeLastOrNull() }
            ?: error("No pending Relay operations to resolve.")
        // A throwing resolver must not strand the awaiter (loop8):
        // the op is already removed from pending, so completing the
        // deferred exceptionally is the only way it ever wakes. The
        // exception is rethrown so the test author also sees it at
        // the resolve call site.
        val payload = try {
            resolver(op)
        } catch (t: Throwable) {
            op.deferred.completeExceptionally(t)
            throw t
        }
        op.deferred.complete(payload)
    }

    public fun resolveOperation(operation: PendingOperation, payload: GraphQLResponse) {
        val removed = lock.withLock { pending.remove(operation) }
        check(removed) { "Operation is not pending: ${operation.params.name}" }
        operation.deferred.complete(payload)
    }

    public fun rejectMostRecentOperation(error: Throwable) {
        val op = lock.withLock { pending.removeLastOrNull() }
            ?: error("No pending Relay operations to reject.")
        op.deferred.completeExceptionally(error)
    }

    public fun rejectOperation(operation: PendingOperation, error: Throwable) {
        val removed = lock.withLock { pending.remove(operation) }
        check(removed) { "Operation is not pending: ${operation.params.name}" }
        operation.deferred.completeExceptionally(error)
    }

    public fun getAllSubscriptions(): List<PendingSubscription> =
        lock.withLock { pendingSubscriptions.toList() }

    public fun getMostRecentSubscription(): PendingSubscription =
        lock.withLock { pendingSubscriptions.lastOrNull() }
            ?: error("No pending Relay subscriptions.")

    /** Pushes the next payload to the most recent subscription. */
    public fun nextMostRecentSubscription(payload: GraphQLResponse) {
        getMostRecentSubscription().channel.trySend(payload)
    }

    public fun nextSubscription(subscription: PendingSubscription, payload: GraphQLResponse) {
        subscription.channel.trySend(payload)
    }

    /** Terminates the most recent subscription with [error]. */
    public fun errorMostRecentSubscription(error: Throwable) {
        val subscription = lock.withLock { pendingSubscriptions.removeLastOrNull() }
            ?: error("No pending Relay subscriptions to error.")
        subscription.channel.close(error)
    }

    /** Completes the most recent subscription normally. */
    public fun completeMostRecentSubscription() {
        val subscription = lock.withLock { pendingSubscriptions.removeLastOrNull() }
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
        val (operations, subscriptions) = lock.withLock {
            queuedResolvers.clear()
            queuedSubscriptionResolvers.clear()
            val ops = pending.toList()
            pending.clear()
            val subs = pendingSubscriptions.toList()
            pendingSubscriptions.clear()
            ops to subs
        }
        operations.forEach {
            it.deferred.completeExceptionally(CancellationException("Mock environment cleared"))
        }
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
    // Request-aware hooks so pending operations/subscriptions expose the
    // operation AST (loop5 L5-10); params-only Network calls above remain
    // as the fallback with an empty named operation.
    network.requestFetchFn = { request, vars ->
        mock.handleFetch(request.params, vars, request.operation)
    }
    network.requestSubscribeFn = { request, vars ->
        mock.handleSubscribe(request.params, vars, request.operation)
    }
    network.requestStreamFetchFn = { request, vars ->
        kotlinx.coroutines.flow.flow {
            emit(mock.handleFetch(request.params, vars, request.operation))
        }
    }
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
                is NormalizationSelection.ClientEdgeToClientObject -> {
                    // Client edge (loop6 L6-1): mock only the backing
                    // root fragment's server fields.
                    sel.backingField.fragment?.let {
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
