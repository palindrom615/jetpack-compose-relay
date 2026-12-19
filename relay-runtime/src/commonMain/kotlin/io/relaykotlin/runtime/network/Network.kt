@file:OptIn(io.relaykotlin.runtime.RelayInternalApi::class)

package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.RelayInternalApi
import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class GraphQLError(
    val message: String,
    val path: List<Any>? = null,
    val extensions: Map<String, Any?>? = null,
)

/**
 * One `@defer`/`@stream` incremental entry. When decoded from JSON the
 * payload is carried as raw [dataJson]/[itemsJson] (parity item 25) and
 * [data]/[items] materialize the Map/List form lazily on first access;
 * the environment consumes the JSON form directly without building the
 * intermediate tree.
 */
class IncrementalPayload(
    val label: String? = null,
    val path: List<Any> = emptyList(),
    data: Map<String, Any?>? = null,
    items: List<Map<String, Any?>?>? = null,
    val errors: List<GraphQLError>? = null,
    @RelayInternalApi val dataJson: JsonObject? = null,
    @RelayInternalApi val itemsJson: JsonArray? = null,
) {
    val data: Map<String, Any?>? by lazy {
        data ?: dataJson?.let {
            @Suppress("UNCHECKED_CAST")
            GraphQLJsonCodec.fromJsonElement(it) as Map<String, Any?>
        }
    }

    val items: List<Map<String, Any?>?>? by lazy {
        items ?: itemsJson?.let {
            @Suppress("UNCHECKED_CAST")
            GraphQLJsonCodec.fromJsonElement(it) as List<Map<String, Any?>?>
        }
    }

    fun copy(
        label: String? = this.label,
        path: List<Any> = this.path,
        data: Map<String, Any?>? = this.data,
        items: List<Map<String, Any?>?>? = this.items,
        errors: List<GraphQLError>? = this.errors,
    ): IncrementalPayload = IncrementalPayload(label, path, data, items, errors)

    operator fun component1(): String? = label
    operator fun component2(): List<Any> = path
    operator fun component3(): Map<String, Any?>? = data
    operator fun component4(): List<Map<String, Any?>?>? = items
    operator fun component5(): List<GraphQLError>? = errors

    override fun equals(other: Any?): Boolean =
        other is IncrementalPayload && label == other.label && path == other.path &&
            data == other.data && items == other.items && errors == other.errors

    override fun hashCode(): Int {
        var result = label?.hashCode() ?: 0
        result = 31 * result + path.hashCode()
        result = 31 * result + (data?.hashCode() ?: 0)
        result = 31 * result + (items?.hashCode() ?: 0)
        result = 31 * result + (errors?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "IncrementalPayload(label=$label, path=$path, data=$data, items=$items, errors=$errors)"
}

/**
 * How GraphQL `errors` accompanying partial `data` are surfaced
 * (loop2 L2-5).
 *
 * - [THROW] (default, parity item 01): partial data is published, then
 *   [GraphQLResponseException] is thrown / terminates the flow.
 * - [DELIVER] (relay-runtime JS behavior): partial data is published and
 *   the response is delivered normally with its `errors` intact (field
 *   errors are also stored on records as `__errors`); callers inspect
 *   [GraphQLResponse.errors]. Errors with no data at all still throw,
 *   matching JS request-error delivery.
 */
enum class GraphQLErrorPolicy { THROW, DELIVER }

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

/**
 * A GraphQL response. When decoded from JSON, `data` is carried as the
 * raw [dataJson] element (parity item 25): normalization consumes the
 * JsonElement directly, and the [data] Map form materializes lazily
 * (once, cached) only if a caller actually reads it — the previous
 * `JsonElement -> Map -> normalize` intermediate tree is gone from the
 * hot path. Responses constructed with a [data] Map (fakes, mocks,
 * custom networks) behave exactly as before.
 */
class GraphQLResponse(
    data: Map<String, Any?>? = null,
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
    @RelayInternalApi val dataJson: JsonObject? = null,
) {
    /** Response `data` as a Map; materialized lazily from [dataJson]. */
    val data: Map<String, Any?>? by lazy {
        data ?: dataJson?.let {
            @Suppress("UNCHECKED_CAST")
            GraphQLJsonCodec.fromJsonElement(it) as Map<String, Any?>
        }
    }

    /** True when the response carries data in either representation. */
    @RelayInternalApi
    val hasData: Boolean get() = dataJson != null || data != null

    /**
     * Copy with HTTP metadata attached, preserving the raw [dataJson]
     * without materializing [data] (used by the HTTP network layer).
     */
    @RelayInternalApi
    fun withHttpMetadata(
        status: Int?,
        headers: Map<String, List<String>>,
    ): GraphQLResponse = GraphQLResponse(
        data = if (dataJson == null) data else null,
        errors = errors,
        incremental = incremental,
        hasNext = hasNext,
        extensions = extensions,
        httpStatus = status,
        httpHeaders = headers,
        dataJson = dataJson,
    )

    fun copy(
        data: Map<String, Any?>? = this.data,
        errors: List<GraphQLError>? = this.errors,
        incremental: List<IncrementalPayload>? = this.incremental,
        hasNext: Boolean = this.hasNext,
        extensions: Map<String, Any?>? = this.extensions,
        httpStatus: Int? = this.httpStatus,
        httpHeaders: Map<String, List<String>> = this.httpHeaders,
    ): GraphQLResponse = GraphQLResponse(
        data, errors, incremental, hasNext, extensions, httpStatus, httpHeaders,
    )

    operator fun component1(): Map<String, Any?>? = data
    operator fun component2(): List<GraphQLError>? = errors
    operator fun component3(): List<IncrementalPayload>? = incremental
    operator fun component4(): Boolean = hasNext
    operator fun component5(): Map<String, Any?>? = extensions
    operator fun component6(): Int? = httpStatus
    operator fun component7(): Map<String, List<String>> = httpHeaders

    override fun equals(other: Any?): Boolean =
        other is GraphQLResponse && data == other.data && errors == other.errors &&
            incremental == other.incremental && hasNext == other.hasNext &&
            extensions == other.extensions && httpStatus == other.httpStatus &&
            httpHeaders == other.httpHeaders

    override fun hashCode(): Int {
        var result = data?.hashCode() ?: 0
        result = 31 * result + (errors?.hashCode() ?: 0)
        result = 31 * result + (incremental?.hashCode() ?: 0)
        result = 31 * result + hasNext.hashCode()
        result = 31 * result + (extensions?.hashCode() ?: 0)
        result = 31 * result + (httpStatus ?: 0)
        result = 31 * result + httpHeaders.hashCode()
        return result
    }

    override fun toString(): String =
        "GraphQLResponse(data=$data, errors=$errors, incremental=$incremental, " +
            "hasNext=$hasNext, extensions=$extensions, httpStatus=$httpStatus, " +
            "httpHeaders=$httpHeaders)"
}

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
