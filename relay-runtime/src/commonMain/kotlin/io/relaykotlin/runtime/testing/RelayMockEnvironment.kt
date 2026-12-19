package io.relaykotlin.runtime.testing

import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.CompletableDeferred

data class PendingOperation(
    val params: RequestParameters,
    val variables: Map<String, Any?>,
    internal val deferred: CompletableDeferred<GraphQLResponse>,
)

class MockFunctions {
    private val pending = mutableListOf<PendingOperation>()
    private val queuedResolvers = ArrayDeque<(RequestParameters, Map<String, Any?>) -> GraphQLResponse>()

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

    fun queueOperationResolver(resolver: (RequestParameters, Map<String, Any?>) -> GraphQLResponse) {
        queuedResolvers.addLast(resolver)
    }

    fun resolveMostRecentOperation(resolver: (PendingOperation) -> GraphQLResponse) {
        val op = pending.removeLastOrNull()
            ?: error("No pending Relay operations to resolve.")
        op.deferred.complete(resolver(op))
    }

    fun rejectMostRecentOperation(error: Throwable) {
        val op = pending.removeLastOrNull()
            ?: error("No pending Relay operations to reject.")
        op.deferred.completeExceptionally(error)
    }

    fun getAllOperations(): List<PendingOperation> = pending.toList()
}

class RelayMockEnvironment internal constructor(
    val mock: MockFunctions,
    network: Network,
) : RelayEnvironment(network = network)

fun createMockEnvironment(): RelayMockEnvironment {
    val mock = MockFunctions()
    val network = Network.create(fetchFn = { params, vars -> mock.handleFetch(params, vars) })
    return RelayMockEnvironment(mock = mock, network = network)
}

/**
 * Mirrors Meta Relay `MockPayloadGenerator`: walks a [NormalizationOperation] and synthesizes
 * a complete, valid [GraphQLResponse] for Compose `@Preview`s and tests.
 */
object MockPayloadGenerator {
    private var nextId = 1

    fun generate(
        operation: NormalizationOperation,
        mockResolvers: Map<String, (fieldName: String) -> Any?> = emptyMap(),
    ): GraphQLResponse {
        val data = generateSelections(operation.selections, "Query", mockResolvers)
        return GraphQLResponse(data = data)
    }

    private fun generateSelections(
        selections: List<NormalizationSelection>,
        parentType: String,
        mockResolvers: Map<String, (String) -> Any?>,
    ): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>()
        for (sel in selections) {
            when (sel) {
                is NormalizationSelection.ScalarField -> {
                    val custom = mockResolvers[parentType]?.invoke(sel.name)
                    map[sel.responseKey] = custom ?: defaultScalar(sel.name, parentType)
                }
                is NormalizationSelection.LinkedField -> {
                    val childType = sel.concreteType ?: "MockType"
                    if (sel.plural) {
                        map[sel.responseKey] = listOf(
                            generateSelections(sel.selections, childType, mockResolvers) + ("__typename" to childType),
                        )
                    } else {
                        map[sel.responseKey] =
                            generateSelections(sel.selections, childType, mockResolvers) + ("__typename" to childType)
                    }
                }
                is NormalizationSelection.InlineFragment -> {
                    map.putAll(generateSelections(sel.selections, sel.type, mockResolvers))
                }
                is NormalizationSelection.Condition -> {
                    map.putAll(generateSelections(sel.selections, parentType, mockResolvers))
                }
                is NormalizationSelection.Defer -> {
                    map.putAll(generateSelections(sel.selections, parentType, mockResolvers))
                }
                is NormalizationSelection.Stream -> {
                    map.putAll(generateSelections(sel.selections, parentType, mockResolvers))
                }
                is NormalizationSelection.TypeDiscriminator -> {
                    map[sel.abstractKey] = parentType
                }
                is NormalizationSelection.ScalarHandle -> {
                    // Declarative directives (@deleteRecord/@deleteEdge) need
                    // the field value in the mock payload to fire end-to-end.
                    map[sel.responseKey] = defaultScalar(sel.name, parentType)
                }
                is NormalizationSelection.RelayResolver -> {
                    // Mock the root fragment's server fields; the resolver
                    // value itself is computed by the registered resolver.
                    sel.fragment?.let { map.putAll(generateSelections(it.selections, it.type, mockResolvers)) }
                }
                is NormalizationSelection.LinkedHandle,
                is NormalizationSelection.ClientExtension,
                -> Unit
            }
        }
        return map
    }

    private fun defaultScalar(fieldName: String, parentType: String): Any = when {
        fieldName == "id" -> "<$parentType-mock-id-${nextId++}>"
        fieldName.startsWith("is") || fieldName.startsWith("has") -> true
        fieldName.contains("count", ignoreCase = true) || fieldName.contains("likes", ignoreCase = true) -> 42
        else -> "<mock-value-for-field-\"$fieldName\">"
    }
}
