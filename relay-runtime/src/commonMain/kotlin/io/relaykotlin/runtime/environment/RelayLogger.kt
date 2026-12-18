package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.network.HttpGraphQLNetwork
import io.relaykotlin.runtime.network.HttpTransport
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.network.SubscribeFunction
import io.relaykotlin.runtime.store.HandlerProvider
import io.relaykotlin.runtime.store.MissingFieldHandler
import io.relaykotlin.runtime.store.NodeMissingFieldHandler
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RelayStore

sealed interface RelayLogEvent {
    data class QueryFetch(val operationName: String, val variables: Map<String, Any?>) : RelayLogEvent
    data class StorePublish(val recordCount: Int) : RelayLogEvent
    data class OptimisticApply(val operationName: String) : RelayLogEvent
    data class OptimisticRevert(val operationName: String) : RelayLogEvent
    data class GcCompleted(val remainingRecords: Int) : RelayLogEvent
}

fun interface RelayLogger {
    fun log(event: RelayLogEvent)
}

class RelayEnvironmentBuilder {
    private var network: Network? = null
    private var subscribeFn: SubscribeFunction? = null
    var initialSource: RecordSource = RecordSource()
    var gcReleaseBufferSize: Int = 0
    var missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler)
    var handlerProvider: HandlerProvider = RelayEnvironment.defaultHandlerProvider()
    var logger: RelayLogger? = null

    fun network(network: Network) {
        this.network = network
    }

    fun http(url: String, headers: Map<String, String> = emptyMap(), transport: HttpTransport) {
        val httpNet = HttpGraphQLNetwork.create(url, headers, transport)
        this.network = Network.create(fetchFn = httpNet::execute, subscribeFn = subscribeFn)
    }

    fun subscriptions(subscribeFn: SubscribeFunction) {
        this.subscribeFn = subscribeFn
        val existing = this.network
        if (existing != null) {
            this.network = Network.create(fetchFn = existing::execute, subscribeFn = subscribeFn)
        }
    }

    fun build(): RelayEnvironment {
        val net = network ?: error("RelayEnvironment requires a network(...) or http(...) configuration.")
        val store = RelayStore(
            initialSource = initialSource,
            missingFieldHandlers = missingFieldHandlers,
            gcReleaseBufferSize = gcReleaseBufferSize,
        )
        return RelayEnvironment(
            network = net,
            store = store,
            handlerProvider = handlerProvider,
            logger = logger,
        )
    }
}

/**
 * Idiomatic Kotlin DSL builder for constructing a [RelayEnvironment].
 */
fun relayEnvironment(block: RelayEnvironmentBuilder.() -> Unit): RelayEnvironment =
    RelayEnvironmentBuilder().apply(block).build()
