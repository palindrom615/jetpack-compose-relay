package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.handlers.AppendEdgeHandler
import io.relaykotlin.runtime.handlers.ConnectionHandler
import io.relaykotlin.runtime.handlers.DeleteRecordHandler
import io.relaykotlin.runtime.handlers.PrependEdgeHandler
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.store.HandlerProvider
import io.relaykotlin.runtime.store.OptimisticUpdate
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RecordSourceProxy
import io.relaykotlin.runtime.store.RelayResponseNormalizer
import io.relaykotlin.runtime.store.RelayStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

enum class FetchPolicy {
    STORE_OR_NETWORK,
    STORE_AND_NETWORK,
    NETWORK_ONLY,
    STORE_ONLY,
}

class RelayEnvironment(
    val network: Network,
    val store: RelayStore = RelayStore(),
    val handlerProvider: HandlerProvider = defaultHandlerProvider(),
) {
    suspend fun execute(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
    ): GraphQLResponse {
        val response = network.execute(request.params, variables)
        if (response.data != null) {
            publishResponse(request, variables, response.data)
        }
        return response
    }

    suspend fun executeMutation(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
        optimisticResponse: Map<String, Any?>? = null,
        optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
    ): GraphQLResponse {
        val optimisticDisposable = if (optimisticResponse != null || optimisticUpdater != null) {
            store.applyOptimisticUpdate(
                OptimisticUpdate { proxy ->
                    if (optimisticResponse != null) {
                        val normalizer = RelayResponseNormalizer(proxy.source)
                        val result = normalizer.normalize(request.operation, variables, optimisticResponse)
                        applyHandlers(proxy, result.handlePayloads)
                    }
                    optimisticUpdater?.invoke(proxy)
                },
            )
        } else {
            null
        }

        return try {
            val response = network.execute(request.params, variables)
            optimisticDisposable?.dispose()
            if (response.data != null) {
                publishResponse(request, variables, response.data, updater)
            } else if (updater != null) {
                store.commitUpdate { proxy -> updater(proxy, null) }
            }
            response
        } catch (t: Throwable) {
            optimisticDisposable?.dispose()
            throw t
        }
    }

    fun executeSubscription(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
    ): Flow<GraphQLResponse> {
        return network.subscribe(request.params, variables).onEach { response ->
            if (response.data != null) {
                publishResponse(request, variables, response.data, updater)
            }
        }
    }

    fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
        store.commitUpdate(updater)
    }

    private fun publishResponse(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
        data: Map<String, Any?>,
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
    ) {
        val workingSource = RecordSource(store.getRecordSourceSnapshot().entries())
        val normalizer = RelayResponseNormalizer(workingSource)
        val result = normalizer.normalize(request.operation, variables, data)
        val proxy = RecordSourceProxy(workingSource)
        applyHandlers(proxy, result.handlePayloads)
        updater?.invoke(proxy, data)
        store.publish(workingSource)
    }

    private fun applyHandlers(
        proxy: RecordSourceProxy,
        payloads: List<io.relaykotlin.runtime.store.HandleFieldPayload>,
    ) {
        for (payload in payloads) {
            val handler = handlerProvider.getHandler(payload.handle)
            handler?.update(proxy, payload)
        }
    }

    companion object {
        fun defaultHandlerProvider(): HandlerProvider = HandlerProvider { name ->
            when (name) {
                ConnectionHandler.HANDLE_NAME -> ConnectionHandler
                DeleteRecordHandler.HANDLE_NAME -> DeleteRecordHandler
                AppendEdgeHandler.HANDLE_NAME -> AppendEdgeHandler
                PrependEdgeHandler.HANDLE_NAME -> PrependEdgeHandler
                else -> null
            }
        }
    }
}
