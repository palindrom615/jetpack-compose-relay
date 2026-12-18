package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class GraphQLError(
    val message: String,
    val path: List<Any>? = null,
    val extensions: Map<String, Any?>? = null,
)

data class IncrementalPayload(
    val label: String? = null,
    val path: List<Any> = emptyList(),
    val data: Map<String, Any?>? = null,
    val items: List<Map<String, Any?>?>? = null,
)

data class GraphQLResponse(
    val data: Map<String, Any?>? = null,
    val errors: List<GraphQLError>? = null,
    val incremental: List<IncrementalPayload>? = null,
    val hasNext: Boolean = false,
)

fun interface StreamFetchFunction {
    fun fetchStream(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse>
}

fun interface FetchFunction {
    suspend fun fetch(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): GraphQLResponse
}

fun interface SubscribeFunction {
    fun subscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse>
}

class Network(
    private val fetchFn: FetchFunction,
    private val subscribeFn: SubscribeFunction? = null,
    private val streamFetchFn: StreamFetchFunction? = null,
) {
    suspend fun execute(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): GraphQLResponse = fetchFn.fetch(params, variables)

    fun executeStream(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> {
        val stream = streamFetchFn
        return stream?.fetchStream(params, variables) ?: flow {
            emit(fetchFn.fetch(params, variables))
        }
    }

    fun subscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> {
        val sub = subscribeFn
            ?: return flow { throw UnsupportedOperationException("No SubscribeFunction configured on Network") }
        return sub.subscribe(params, variables)
    }

    companion object {
        fun create(
            fetchFn: FetchFunction,
            subscribeFn: SubscribeFunction? = null,
            streamFetchFn: StreamFetchFunction? = null,
        ): Network = Network(fetchFn, subscribeFn, streamFetchFn)
    }
}
