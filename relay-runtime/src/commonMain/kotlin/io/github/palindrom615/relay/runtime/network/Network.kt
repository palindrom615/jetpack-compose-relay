@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.runtime.network

import io.github.palindrom615.relay.runtime.RelayInternalApi
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

public data class GraphQLError(
    val message: String,
    val path: List<Any>? = null,
    val extensions: Map<String, Any?>? = null,
)

/**
 * A deferred/streamed fragment announced by the server in a chunk's
 * `pending` array (newer incremental-delivery envelope, loop5 L5-6):
 * subsequent `incremental` entries reference it by [id] (with an optional
 * `subPath` relative to [path]) and an [IncrementalCompleted] entry with
 * the same [id] closes it. The advertised `deferSpec=20220824` envelope
 * has no `pending`/`completed`; its entries carry `label`/`path` inline.
 */
public data class IncrementalPending(
    val id: String,
    val path: List<Any> = emptyList(),
    val label: String? = null,
)

/**
 * Completion of a [IncrementalPending] entry (newer envelope, loop5
 * L5-6). [errors] carries failures of the deferred/streamed fragment
 * itself (the entry then delivers no further `data`/`items`).
 */
public data class IncrementalCompleted(
    val id: String,
    val errors: List<GraphQLError>? = null,
)

/**
 * One `@defer`/`@stream` incremental entry, in either envelope
 * generation (loop5 L5-6):
 *
 * - `deferSpec=20220824` (Apollo-style): [label] + full [path] +
 *   [data] (deferred fragment fields) or [items] (streamed list items).
 * - Newer pending/completed envelope: [id] referencing an
 *   [IncrementalPending] announcement, optional [subPath] relative to
 *   that announcement's path, plus [data]/[items]; some servers send
 *   both [path] and a top-level `completed` array.
 *
 * When decoded from JSON the payload is carried as raw
 * [dataJson]/[itemsJson] (parity item 25) and [data]/[items]/
 * [itemValues] materialize lazily on first access; the environment
 * consumes the JSON form directly without building the intermediate
 * tree. [itemValues] is the scalar-safe form of [items]: `@stream` over
 * a list of scalars delivers plain values, which [items] (maps only)
 * projects to nulls.
 */
public class IncrementalPayload(
    public val label: String? = null,
    public val path: List<Any> = emptyList(),
    data: Map<String, Any?>? = null,
    items: List<Map<String, Any?>?>? = null,
    public val errors: List<GraphQLError>? = null,
    @RelayInternalApi public val dataJson: JsonObject? = null,
    @RelayInternalApi public val itemsJson: JsonArray? = null,
    /** Pending-entry id this payload belongs to (newer envelope). */
    public val id: String? = null,
    /** Path relative to the pending entry's path (newer envelope). */
    public val subPath: List<Any>? = null,
    itemValues: List<Any?>? = null,
) {
    public val data: Map<String, Any?>? by lazy {
        data ?: dataJson?.let {
            @Suppress("UNCHECKED_CAST")
            GraphQLJsonCodec.fromJsonElement(it) as Map<String, Any?>
        }
    }

    /** Streamed items as maps; scalar items project to null (see [itemValues]). */
    public val items: List<Map<String, Any?>?>? by lazy {
        items ?: itemValues?.map { item ->
            @Suppress("UNCHECKED_CAST")
            item as? Map<String, Any?>
        } ?: itemsJson?.let { array ->
            array.map { element ->
                (element as? JsonObject)?.let {
                    @Suppress("UNCHECKED_CAST")
                    GraphQLJsonCodec.fromJsonElement(it) as Map<String, Any?>
                }
            }
        }
    }

    /** Streamed items verbatim (maps, scalars, or nulls), or null when absent. */
    public val itemValues: List<Any?>? by lazy {
        itemValues ?: items ?: itemsJson?.let {
            @Suppress("UNCHECKED_CAST")
            GraphQLJsonCodec.fromJsonElement(it) as List<Any?>
        }
    }

    public fun copy(
        label: String? = this.label,
        path: List<Any> = this.path,
        data: Map<String, Any?>? = this.data,
        items: List<Map<String, Any?>?>? = this.items,
        errors: List<GraphQLError>? = this.errors,
        id: String? = this.id,
        subPath: List<Any>? = this.subPath,
        itemValues: List<Any?>? = null,
    ): IncrementalPayload = IncrementalPayload(
        label = label,
        path = path,
        data = data,
        items = items,
        errors = errors,
        id = id,
        subPath = subPath,
        // Keep the scalar-safe items unless the caller replaced `items`.
        itemValues = itemValues ?: if (items == this.items) this.itemValues else null,
    )

    public operator fun component1(): String? = label
    public operator fun component2(): List<Any> = path
    public operator fun component3(): Map<String, Any?>? = data
    public operator fun component4(): List<Map<String, Any?>?>? = items
    public operator fun component5(): List<GraphQLError>? = errors
    public operator fun component6(): String? = id
    public operator fun component7(): List<Any>? = subPath
    public operator fun component8(): List<Any?>? = itemValues

    override fun equals(other: Any?): Boolean =
        other is IncrementalPayload && label == other.label && path == other.path &&
            data == other.data && itemValues == other.itemValues &&
            errors == other.errors && id == other.id && subPath == other.subPath

    override fun hashCode(): Int {
        var result = label?.hashCode() ?: 0
        result = 31 * result + path.hashCode()
        result = 31 * result + (data?.hashCode() ?: 0)
        result = 31 * result + (itemValues?.hashCode() ?: 0)
        result = 31 * result + (errors?.hashCode() ?: 0)
        result = 31 * result + (id?.hashCode() ?: 0)
        result = 31 * result + (subPath?.hashCode() ?: 0)
        return result
    }

    // Payload contents are not printed (loop8): data/items can carry
    // user content into logs via an innocent toString().
    override fun toString(): String =
        "IncrementalPayload(label=$label, path=$path, " +
            "data=${data?.keys}, items=${items?.size}, " +
            "errors=$errors, id=$id, subPath=$subPath, " +
            "itemValues=${itemValues?.size})"
}

/**
 * How GraphQL `errors` accompanying partial `data` are surfaced
 * (loop2 L2-5).
 *
 * - [DELIVER] (default since loop6 L6-10, relay-runtime JS behavior):
 *   partial data is published and the response is delivered normally
 *   with its `errors` intact (field errors are also stored on records
 *   as `__errors`); callers inspect [GraphQLResponse.errors] (Compose
 *   `QueryResult.Success.errors`, mutation `onCompletedWithErrors`,
 *   subscription `onNext` with the partial data). Errors with no data
 *   at all still throw, matching JS request-error delivery.
 * - [THROW] (opt-in, pre-0.2.0 parity item 01 behavior): partial data
 *   is published, then [GraphQLResponseException] is thrown /
 *   terminates the flow.
 */
public enum class GraphQLErrorPolicy { THROW, DELIVER }

/**
 * Thrown for GraphQL `errors` that the environment's
 * [GraphQLErrorPolicy] does not deliver: under the default
 * [GraphQLErrorPolicy.DELIVER] only errors with no accompanying data
 * (request errors, as in relay-runtime JS); under opt-in
 * [GraphQLErrorPolicy.THROW] any non-empty `errors` array.
 *
 * Applied consistently by `RelayEnvironment` to query, mutation,
 * subscription, and incremental delivery: partial `data` accompanying
 * the errors is normalized and published to the store first
 * (mutation/subscription updaters and handlers run, optimistic updates
 * are rolled back), and only then is this exception surfaced — thrown
 * from `execute`/`executeMutation`/`fetchQuery`/`commitMutation`, or
 * terminating the subscription/incremental flow after the partial
 * chunk has been emitted. Callers that can use partial data can read
 * it from the store or from [data].
 */
public class GraphQLResponseException(
    public val errors: List<GraphQLError>,
    public val data: Map<String, Any?>? = null,
) : RuntimeException(
    "GraphQL response contained ${errors.size} error(s): " +
        errors.joinToString("; ") { error ->
            val path = error.path?.takeIf { it.isNotEmpty() }?.joinToString(".", prefix = " at ")
            error.message + (path ?: "")
        },
)

/**
 * Envelope fields of a raw-JSON [GraphQLResponse], materialized by one
 * scan that skips the `data` subtree (loop4 L4-2). Internal: the public
 * surface is the [GraphQLResponse] properties themselves.
 */
internal data class RawResponseEnvelope(
    val errors: List<GraphQLError>?,
    val incremental: List<IncrementalPayload>?,
    val hasNext: Boolean,
    val extensions: Map<String, Any?>?,
    val hasData: Boolean,
    val pending: List<IncrementalPending>? = null,
    val completed: List<IncrementalCompleted>? = null,
)

/**
 * A GraphQL response, in one of three representations:
 *
 * - **Raw JSON text** ([rawJson], loop4 L4-2): what the built-in HTTP,
 *   multipart, batch, and graphql-ws paths produce. Nothing is decoded up
 *   front; `RelayEnvironment` streams the text directly into records via
 *   `StreamingJsonNormalizer` (no intermediate JSON tree), and the
 *   envelope properties ([errors]/[incremental]/[hasNext]/[extensions])
 *   materialize lazily from one scan that skips the `data` subtree —
 *   or are primed from the streaming normalization result, so the
 *   production path never scans the envelope twice. [data] materializes
 *   lazily (once, cached) only if a caller actually reads it.
 * - **Decoded JsonElement** ([dataJson], parity item 25): produced by
 *   [GraphQLJsonCodec.decodeResponse] from an already-parsed
 *   [JsonObject]; normalization consumes the element directly.
 * - **Plain Map** ([data]): fakes, mocks, and custom networks that
 *   already hold decoded payloads; behavior is exactly as before.
 *
 * When [rawJson] is present it takes precedence over the constructor's
 * envelope arguments (they are ignored); [data]/[dataJson] arguments are
 * likewise only consulted when [rawJson] is null.
 */
public class GraphQLResponse(
    data: Map<String, Any?>? = null,
    errors: List<GraphQLError>? = null,
    incremental: List<IncrementalPayload>? = null,
    hasNext: Boolean = false,
    /** Top-level GraphQL `extensions` object, when the server sent one. */
    extensions: Map<String, Any?>? = null,
    /**
     * HTTP status code when the response came over HTTP and the transport
     * reported it (built-in transports do; custom [HttpTransport.post]-only
     * implementations leave this null). A non-2xx response whose body is a
     * GraphQL errors payload is delivered as a [GraphQLResponse] with this
     * set, so the environment error policy still applies; other non-2xx
     * responses throw [GraphQLHttpException].
     */
    public val httpStatus: Int? = null,
    /** HTTP response headers (name -> values) when reported by the transport. */
    public val httpHeaders: Map<String, List<String>> = emptyMap(),
    @RelayInternalApi public val dataJson: JsonObject? = null,
    /**
     * The undecoded response JSON text, when the transport delivered raw
     * text (HTTP/multipart/batch/graphql-ws). Internal: application code
     * reads [data]/[errors]/etc.; the environment consumes this directly.
     */
    @RelayInternalApi public val rawJson: String? = null,
    /** Deferred/streamed fragments announced by this chunk (newer envelope). */
    pending: List<IncrementalPending>? = null,
    /** Deferred/streamed fragments completed by this chunk (newer envelope). */
    completed: List<IncrementalCompleted>? = null,
) {
    private val providedData: Map<String, Any?>? = data
    private val providedErrors: List<GraphQLError>? = errors
    private val providedIncremental: List<IncrementalPayload>? = incremental
    private val providedHasNext: Boolean = hasNext
    private val providedExtensions: Map<String, Any?>? = extensions
    private val providedPending: List<IncrementalPending>? = pending
    private val providedCompleted: List<IncrementalCompleted>? = completed

    /**
     * Lazily scanned (or primed) raw envelope. Volatile-published; a race
     * may scan twice and keep either identical result, never a torn one.
     */
    @kotlin.concurrent.Volatile
    private var rawEnvelope: RawResponseEnvelope? = null

    /**
     * Tree-decoded `data` primed by [primeRawTreeFromText] (the
     * `useStreamingJsonNormalization = false` fallback). When
     * [treePrimed] is true, [data] is served from this element (null
     * when the tree had no non-null `data` object) and never touches
     * the streaming reader.
     */
    @kotlin.concurrent.Volatile
    private var primedTreeDataJson: JsonObject? = null

    @kotlin.concurrent.Volatile
    private var treePrimed: Boolean = false

    /** True once [primeRawTreeFromText] has decoded this raw response. */
    internal val isTreePrimed: Boolean get() = treePrimed

    /** Tree-decoded `data` element when [isTreePrimed], else null. */
    internal val treeDataJson: JsonObject? get() = primedTreeDataJson

    private fun envelope(): RawResponseEnvelope =
        rawEnvelope ?: GraphQLJsonCodec.scanRawEnvelope(rawJson!!).also { rawEnvelope = it }

    /**
     * Primes the raw envelope from a normalization result that already
     * parsed it (streaming or tree fallback), so later [errors] /
     * [incremental] / [hasNext] / [extensions] reads do not rescan the
     * response text. No-op for non-raw responses.
     */
    internal fun primeRawEnvelope(envelope: RawResponseEnvelope) {
        if (rawJson != null && rawEnvelope == null) rawEnvelope = envelope
    }

    /**
     * Tree-decodes this raw response once and primes BOTH the envelope
     * and the `data` element from the tree, so [data] / [hasData] /
     * [errors] / [incremental] / [hasNext] / [extensions] all bypass
     * the streaming reader (`FastJsonReader`) afterwards. This is what
     * makes the `useStreamingJsonNormalization = false` fallback
     * consistent: payloads the streaming reader rejects (duplicate
     * top-level `"data"` keys — tree decoding is last-wins — or nesting
     * deeper than its limit) are handled entirely by the tree path,
     * including mutation updaters reading [data]. Idempotent; no-op
     * for non-raw responses. Tree-decoder failures (malformed JSON)
     * propagate with the tree decoder's exception type.
     */
    internal fun primeRawTreeFromText() {
        val text = rawJson ?: return
        if (treePrimed) return
        val tree = GraphQLJsonCodec.decodeResponseTree(text)
        primedTreeDataJson = tree.dataJson
        rawEnvelope = RawResponseEnvelope(
            errors = tree.errors,
            incremental = tree.incremental,
            hasNext = tree.hasNext,
            extensions = tree.extensions,
            hasData = tree.hasData,
            pending = tree.pending,
            completed = tree.completed,
        )
        // Publish last: readers that observe treePrimed also observe
        // primedTreeDataJson/rawEnvelope above.
        treePrimed = true
    }

    /** GraphQL `errors`, or null when absent. Lazily scanned for raw responses. */
    public val errors: List<GraphQLError>?
        get() = if (rawJson == null) providedErrors else envelope().errors

    /** `@defer`/`@stream` incremental payloads, or null when absent. */
    public val incremental: List<IncrementalPayload>?
        get() = if (rawJson == null) providedIncremental else envelope().incremental

    /** `pending` announcements of this chunk (newer envelope), or null when absent. */
    public val pending: List<IncrementalPending>?
        get() = if (rawJson == null) providedPending else envelope().pending

    /** `completed` entries of this chunk (newer envelope), or null when absent. */
    public val completed: List<IncrementalCompleted>?
        get() = if (rawJson == null) providedCompleted else envelope().completed

    /** True when more incremental chunks follow (`@defer`/`@stream`). */
    public val hasNext: Boolean
        get() = if (rawJson == null) providedHasNext else envelope().hasNext

    /** Top-level GraphQL `extensions` object, when the server sent one. */
    public val extensions: Map<String, Any?>?
        get() = if (rawJson == null) providedExtensions else envelope().extensions

    /** Response `data` as a Map; materialized lazily, once, on first read. */
    public val data: Map<String, Any?>? by lazy {
        if (treePrimed) {
            // Tree fallback primed this response: serve data from the
            // tree element, never from the streaming reader.
            primedTreeDataJson?.let {
                @Suppress("UNCHECKED_CAST")
                GraphQLJsonCodec.fromJsonElement(it) as Map<String, Any?>
            }
        } else {
            providedData ?: dataJson?.let {
                @Suppress("UNCHECKED_CAST")
                GraphQLJsonCodec.fromJsonElement(it) as Map<String, Any?>
            } ?: rawJson?.let { GraphQLJsonCodec.decodeRawDataMap(it) }
        }
    }

    /**
     * True when the response carries a non-null `data` object in any
     * representation. For raw responses this is an early-exit scan that
     * stops at the `data` key (usually the first key) without decoding
     * the subtree; malformed JSON before/at that key throws
     * [IllegalArgumentException].
     */
    @RelayInternalApi
    public val hasData: Boolean
        get() {
            // A primed envelope is authoritative (rawJson takes
            // precedence over constructor arguments): answer from it
            // directly instead of rescanning the text when it says
            // hasData == false (e.g. errors-only responses).
            rawEnvelope?.let { return it.hasData }
            return providedData != null || dataJson != null ||
                (rawJson?.let { GraphQLJsonCodec.rawHasData(it) } ?: false)
        }

    /**
     * Copy with HTTP metadata attached, preserving the raw representation
     * ([rawJson]/[dataJson] and any primed envelope) without materializing
     * [data] or scanning the envelope (used by the HTTP network layer).
     */
    @RelayInternalApi
    public fun withHttpMetadata(
        status: Int?,
        headers: Map<String, List<String>>,
    ): GraphQLResponse {
        if (rawJson != null) {
            return GraphQLResponse(
                httpStatus = status,
                httpHeaders = headers,
                rawJson = rawJson,
            ).also { copy ->
                if (treePrimed) {
                    copy.primedTreeDataJson = primedTreeDataJson
                    copy.rawEnvelope = rawEnvelope
                    copy.treePrimed = true
                } else {
                    rawEnvelope?.let { copy.primeRawEnvelope(it) }
                }
            }
        }
        return GraphQLResponse(
            data = if (dataJson == null) providedData else null,
            errors = providedErrors,
            incremental = providedIncremental,
            hasNext = providedHasNext,
            extensions = providedExtensions,
            httpStatus = status,
            httpHeaders = headers,
            dataJson = dataJson,
            pending = providedPending,
            completed = providedCompleted,
        )
    }

    public fun copy(
        data: Map<String, Any?>? = this.data,
        errors: List<GraphQLError>? = this.errors,
        incremental: List<IncrementalPayload>? = this.incremental,
        hasNext: Boolean = this.hasNext,
        extensions: Map<String, Any?>? = this.extensions,
        httpStatus: Int? = this.httpStatus,
        httpHeaders: Map<String, List<String>> = this.httpHeaders,
        pending: List<IncrementalPending>? = this.pending,
        completed: List<IncrementalCompleted>? = this.completed,
    ): GraphQLResponse = GraphQLResponse(
        data = data,
        errors = errors,
        incremental = incremental,
        hasNext = hasNext,
        extensions = extensions,
        httpStatus = httpStatus,
        httpHeaders = httpHeaders,
        pending = pending,
        completed = completed,
    )

    public operator fun component1(): Map<String, Any?>? = data
    public operator fun component2(): List<GraphQLError>? = errors
    public operator fun component3(): List<IncrementalPayload>? = incremental
    public operator fun component4(): Boolean = hasNext
    public operator fun component5(): Map<String, Any?>? = extensions
    public operator fun component6(): Int? = httpStatus
    public operator fun component7(): Map<String, List<String>> = httpHeaders
    public operator fun component8(): List<IncrementalPending>? = pending
    public operator fun component9(): List<IncrementalCompleted>? = completed

    override fun equals(other: Any?): Boolean =
        other is GraphQLResponse && data == other.data && errors == other.errors &&
            incremental == other.incremental && hasNext == other.hasNext &&
            extensions == other.extensions && httpStatus == other.httpStatus &&
            httpHeaders == other.httpHeaders && pending == other.pending &&
            completed == other.completed

    override fun hashCode(): Int {
        var result = data?.hashCode() ?: 0
        result = 31 * result + (errors?.hashCode() ?: 0)
        result = 31 * result + (incremental?.hashCode() ?: 0)
        result = 31 * result + hasNext.hashCode()
        result = 31 * result + (extensions?.hashCode() ?: 0)
        result = 31 * result + (httpStatus ?: 0)
        result = 31 * result + httpHeaders.hashCode()
        result = 31 * result + (pending?.hashCode() ?: 0)
        result = 31 * result + (completed?.hashCode() ?: 0)
        return result
    }

    /**
     * Redacted summary (loop8): response data, extensions values, and
     * HTTP header values (cookies/auth) never print, and a raw-JSON
     * response is not materialized just to log it.
     */
    override fun toString(): String {
        val dataSummary = when {
            rawJson != null -> "rawJson(${rawJson.length} chars)"
            dataJson != null -> "dataJson${dataJson.keys}"
            providedData != null -> "data${providedData.keys}"
            else -> "data=null"
        }
        val envelope = rawEnvelope
        val errorCount = if (rawJson != null) envelope?.errors?.size else providedErrors?.size
        val incrementalCount =
            if (rawJson != null) envelope?.incremental?.size else providedIncremental?.size
        val next = if (rawJson != null) envelope?.hasNext else providedHasNext
        return "GraphQLResponse($dataSummary, errors=$errorCount, " +
            "incremental=$incrementalCount, hasNext=$next, " +
            "httpStatus=$httpStatus, httpHeaders=${httpHeaders.keys})"
    }
}

/** Non-2xx HTTP response whose body is not a GraphQL errors payload. */
public class GraphQLHttpException(
    public val status: Int,
    public val headers: Map<String, List<String>>,
    public val body: String,
) : RuntimeException("GraphQL HTTP $status: $body")

public fun interface StreamFetchFunction {
    public fun fetchStream(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse>
}

public fun interface FetchFunction {
    public suspend fun fetch(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): GraphQLResponse
}

public fun interface SubscribeFunction {
    public fun subscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse>
}

public class Network(
    private val fetchFn: FetchFunction,
    private val subscribeFn: SubscribeFunction? = null,
    private val streamFetchFn: StreamFetchFunction? = null,
) {
    /**
     * Request-aware hooks (loop5 L5-10): when set, [RelayEnvironment]
     * execution paths hand the whole [ConcreteRequest] (params +
     * operation/fragment AST) to these instead of only
     * [RequestParameters]. Used by the mock environment so
     * `PendingOperation.operation` can feed `MockPayloadGenerator`.
     * Internal: not part of the public network contract.
     */
    internal var requestFetchFn:
        (suspend (ConcreteRequest, Map<String, Any?>) -> GraphQLResponse)? = null
    internal var requestSubscribeFn:
        ((ConcreteRequest, Map<String, Any?>) -> Flow<GraphQLResponse>)? = null
    internal var requestStreamFetchFn:
        ((ConcreteRequest, Map<String, Any?>) -> Flow<GraphQLResponse>)? = null

    internal suspend fun executeRequest(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
    ): GraphQLResponse =
        requestFetchFn?.invoke(request, variables) ?: execute(request.params, variables)

    /**
     * True when a real stream function is configured (loop5 L5-6):
     * `RelayEnvironment.execute` routes `@defer`/`@stream` queries
     * through it so chunks publish progressively; without one it falls
     * back to the single fetch and applies any incremental entries the
     * single response carries.
     */
    internal val hasStreamFetch: Boolean
        get() = streamFetchFn != null || requestStreamFetchFn != null

    internal fun executeStreamRequest(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> =
        requestStreamFetchFn?.invoke(request, variables)
            ?: executeStream(request.params, variables)

    internal fun subscribeRequest(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> =
        requestSubscribeFn?.invoke(request, variables)
            ?: subscribe(request.params, variables)

    /**
     * Copy with [subscribeFn] replaced, preserving the fetch and stream
     * functions (and their request-aware hooks). Used by the
     * `relayEnvironment { }` builder so attaching subscriptions after
     * `http(...)` does not drop the incremental `streamFetchFn`
     * (loop5 L5-4); the previous request-aware subscribe hook is
     * cleared because it would bypass the new [subscribeFn].
     */
    internal fun withSubscribeFunction(subscribeFn: SubscribeFunction?): Network =
        Network(fetchFn, subscribeFn, streamFetchFn).also { copy ->
            copy.requestFetchFn = requestFetchFn
            copy.requestStreamFetchFn = requestStreamFetchFn
        }

    public suspend fun execute(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): GraphQLResponse = fetchFn.fetch(params, variables)

    public fun executeStream(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> {
        val stream = streamFetchFn
        return stream?.fetchStream(params, variables) ?: flow {
            emit(fetchFn.fetch(params, variables))
        }
    }

    public fun subscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> {
        val sub = subscribeFn
            ?: return flow { throw UnsupportedOperationException("No SubscribeFunction configured on Network") }
        return sub.subscribe(params, variables)
    }

    public companion object {
        public fun create(
            fetchFn: FetchFunction,
            subscribeFn: SubscribeFunction? = null,
            streamFetchFn: StreamFetchFunction? = null,
        ): Network = Network(fetchFn, subscribeFn, streamFetchFn)
    }
}
