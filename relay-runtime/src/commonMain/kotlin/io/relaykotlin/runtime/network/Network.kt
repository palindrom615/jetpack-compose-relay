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
    val errors: List<GraphQLError>? = null,
)

/**
 * Thrown when a GraphQL response carries a non-empty `errors` array.
 *
 * Error policy (parity item 01, applied consistently by `RelayEnvironment` to
 * query, mutation, subscription, and incremental delivery): partial `data`
 * accompanying the errors is normalized and published to the store first
 * (mutation/subscription updaters and handlers run, optimistic updates are
 * rolled back), and only then is this exception surfaced — thrown from
 * `execute`/`executeMutation`/`fetchQuery`/`commitMutation`, or terminating
 * the subscription/incremental flow after the partial chunk has been emitted.
 * Errors are therefore never silently swallowed, and callers that can use
 * partial data can read it from the store or from [data].
 */
class GraphQLResponseException(
    val errors: List<GraphQLError>,
    val data: Map<String, Any?>? = null,
) : RuntimeException(
    "GraphQL response contained ${errors.size} error(s): " +
        errors.joinToString("; ") { error ->
            val path = error.path?.takeIf { it.isNotEmpty() }?.joinToString(".", prefix = " at ")
            error.message + (path ?: "")
        },
)

data class GraphQLResponse(
    val data: Map<String, Any?>? = null,
    val errors: List<GraphQLError>? = null,
    val incremental: List<IncrementalPayload>? = null,
    val hasNext: Boolean = false,
    /** Top-level GraphQL `extensions` object, when the server sent one. */
    val extensions: Map<String, Any?>? = null,
    /**
     * HTTP status code when the response came over HTTP and the transport
     * reported it (built-in transports do; custom [HttpTransport.post]-only
     * implementations leave this null). A non-2xx response whose body is a
     * GraphQL errors payload is delivered as a [GraphQLResponse] with this
     * set, so the item-01 error policy still applies; other non-2xx
     * responses throw [GraphQLHttpException].
     */
    val httpStatus: Int? = null,
    /** HTTP response headers (name -> values) when reported by the transport. */
    val httpHeaders: Map<String, List<String>> = emptyMap(),
)

/** Non-2xx HTTP response whose body is not a GraphQL errors payload. */
class GraphQLHttpException(
    val status: Int,
    val headers: Map<String, List<String>>,
    val body: String,
) : RuntimeException("GraphQL HTTP $status: $body")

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
