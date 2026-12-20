@file:OptIn(io.relaykotlin.runtime.RelayInternalApi::class)

package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.query.textForNetwork
import io.relaykotlin.runtime.store.FastJsonReader
import io.relaykotlin.runtime.store.readGraphQLErrors
import io.relaykotlin.runtime.store.readIncrementalCompleted
import io.relaykotlin.runtime.store.readIncrementalPayloads
import io.relaykotlin.runtime.store.readIncrementalPending
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

/**
 * How a persisted operation (`params.id` from relay-compiler's
 * `persistConfig`) is put on the wire. Decision (parity item 14):
 * [DOC_ID_ONLY] is the default — when the compiler emitted an id, the
 * server already has the document, so sending the text too defeats
 * persistence and some servers reject id/text mismatches.
 */
public enum class PersistedQueryMode {
    /** `{"doc_id": id, "operationName": ..., "variables": ...}`; query text only when there is no id. */
    DOC_ID_ONLY,

    /** Legacy shape: `{"id": id, "query": text, ...}` with both when present. */
    ID_AND_QUERY,

    /**
     * Apollo Automatic Persisted Queries: `extensions.persistedQuery`
     * `{version: 1, sha256Hash: id}` with no query text first; on a
     * `PersistedQueryNotFound` error the request is retried once with the
     * query text. `params.id` must be the SHA-256 hash of the text (the
     * compiler's persistConfig can emit it; this client does not hash).
     */
    APQ,
}

/**
 * A file upload variable value (GraphQL multipart request spec). Place
 * anywhere inside the variables map/list structure; [HttpGraphQLNetwork]
 * extracts uploads, nulls their variable slots, and sends
 * `operations`/`map`/file parts as `multipart/form-data`.
 */
public class GraphQLUpload(
    public val fileName: String,
    public val contentType: String = "application/octet-stream",
    public val bytes: ByteArray,
) {
    init {
        // contentType is interpolated verbatim into the multipart part
        // header; CR/LF (or other controls) would inject extra headers
        // or parts (loop5 L5-11). Fail fast at construction.
        require(contentType.none { it.code < 0x20 || it.code == 0x7f }) {
            "GraphQLUpload contentType must not contain control characters (CR/LF header injection): " +
                contentType.replace("\r", "\\r").replace("\n", "\\n")
        }
        require(contentType.isNotBlank()) { "GraphQLUpload contentType must not be blank" }
    }

    override fun equals(other: Any?): Boolean =
        other is GraphQLUpload && fileName == other.fileName &&
            contentType == other.contentType && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int =
        31 * (31 * fileName.hashCode() + contentType.hashCode()) + bytes.contentHashCode()

    override fun toString(): String =
        "GraphQLUpload(fileName=$fileName, contentType=$contentType, bytes=${bytes.size})"
}

/**
 * Encodes GraphQL HTTP requests and decodes standard GraphQL JSON
 * responses (`data`, `errors`, `incremental`, `hasNext`, `extensions`).
 *
 * Decoding raw response **text** (loop4 L4-2) does not build a JSON tree:
 * [decodeResponse] wraps the text as [GraphQLResponse.rawJson] and the
 * environment streams it into records; envelope fields and the [data]
 * Map materialize lazily on first read. Decoding an already-parsed
 * [JsonObject] keeps the item-25 tree representation.
 */
public object GraphQLJsonCodec {
    private val json = Json { ignoreUnknownKeys = true }

    public fun encodeRequest(
        params: RequestParameters,
        variables: Map<String, Any?>,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        includeQueryText: Boolean? = null,
    ): String =
        json.encodeToString(
            JsonObject.serializer(),
            requestObject(params, variables, persistedQueryMode, includeQueryText),
        )

    /** Batch request body: a JSON array of operation objects. */
    public fun encodeBatchRequest(
        operations: List<Pair<RequestParameters, Map<String, Any?>>>,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
    ): String = json.encodeToString(
        JsonArray.serializer(),
        JsonArray(operations.map { (params, variables) ->
            requestObject(params, variables, persistedQueryMode, includeQueryText = null)
        }),
    )

    /**
     * Batch response body: a JSON array of GraphQL responses, in request
     * order. Each element is carried as its raw JSON slice (loop4 L4-2);
     * the array structure and every element's grammar are validated by
     * the scan, but no element tree is built.
     */
    public fun decodeBatchResponse(jsonText: String): List<GraphQLResponse> {
        val reader = FastJsonReader(jsonText)
        reader.skipWhitespace()
        val responses = mutableListOf<GraphQLResponse>()
        reader.readArrayItems {
            reader.skipWhitespace()
            if (reader.peek() != '{') {
                throw IllegalArgumentException(
                    "Batched GraphQL response entry must be an object at ${reader.pos}",
                )
            }
            val start = reader.pos
            reader.skipValue()
            responses.add(GraphQLResponse(rawJson = jsonText.substring(start, reader.pos)))
        }
        reader.expectEnd()
        return responses
    }

    /**
     * GET query string (`operationName`, `doc_id`/`query`, `variables`,
     * APQ `extensions`), percent-encoded. Variables/extensions are JSON.
     */
    public fun encodeGetQueryString(
        params: RequestParameters,
        variables: Map<String, Any?>,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        includeQueryText: Boolean? = null,
    ): String {
        val obj = requestObject(params, variables, persistedQueryMode, includeQueryText)
        return obj.entries.joinToString("&") { (key, value) ->
            val raw = if (value is JsonPrimitive && value.isString) {
                value.content
            } else {
                json.encodeToString(JsonElement.serializer(), value)
            }
            "${percentEncode(key)}=${percentEncode(raw)}"
        }
    }

    private fun requestObject(
        params: RequestParameters,
        variables: Map<String, Any?>,
        persistedQueryMode: PersistedQueryMode,
        includeQueryText: Boolean?,
    ): JsonObject {
        val map = mutableMapOf<String, JsonElement>()
        map["operationName"] = JsonPrimitive(params.name)
        // @live/@client_polling are client-side instructions: send the
        // text without them (the server usually does not declare them).
        val text = params.textForNetwork()
        when (persistedQueryMode) {
            PersistedQueryMode.DOC_ID_ONLY -> {
                if (params.id != null) {
                    map["doc_id"] = JsonPrimitive(params.id)
                } else if (text != null) {
                    map["query"] = JsonPrimitive(text)
                }
            }
            PersistedQueryMode.ID_AND_QUERY -> {
                if (params.id != null) map["id"] = JsonPrimitive(params.id)
                if (text != null) map["query"] = JsonPrimitive(text)
            }
            PersistedQueryMode.APQ -> {
                if (params.id != null) {
                    map["extensions"] = JsonObject(
                        mapOf(
                            "persistedQuery" to JsonObject(
                                mapOf(
                                    "version" to JsonPrimitive(1),
                                    "sha256Hash" to JsonPrimitive(params.id),
                                ),
                            ),
                        ),
                    )
                    if (includeQueryText == true && text != null) {
                        map["query"] = JsonPrimitive(text)
                    }
                } else if (text != null) {
                    map["query"] = JsonPrimitive(text)
                }
            }
        }
        map["variables"] = toJsonElement(variables)
        return JsonObject(map)
    }

    /**
     * Wraps raw response JSON text without decoding it (loop4 L4-2).
     * Only the leading object brace is checked here; full grammar
     * validation happens when the environment streams the text (or when
     * envelope/[GraphQLResponse.data] are first read), failing with
     * [IllegalArgumentException] carrying the input position. A duplicate
     * top-level `"data"` key is rejected on that path, unlike tree
     * decoding's last-wins.
     */
    public fun decodeResponse(jsonText: String): GraphQLResponse {
        val first = jsonText.firstOrNull { it != ' ' && it != '\t' && it != '\r' && it != '\n' }
        require(first == '{') {
            "GraphQL response must be a JSON object, got: ${jsonText.take(80)}"
        }
        return GraphQLResponse(rawJson = jsonText)
    }

    /**
     * Tree-decoding fallback for raw response text (environment flag
     * `useStreamingJsonNormalization = false`): the pre-L4-2
     * kotlinx.serialization path, including its exception type and
     * duplicate-key last-wins behavior.
     */
    internal fun decodeResponseTree(jsonText: String): GraphQLResponse =
        decodeResponse(json.parseToJsonElement(jsonText).jsonObject)

    /**
     * One scan of a raw response envelope: materializes
     * `errors`/`incremental`/`hasNext`/`extensions` and records whether a
     * non-null `data` object is present, skipping the `data` subtree
     * without allocating its tree. Semantics mirror
     * `StreamingJsonNormalizer.normalizeResponseJson`'s envelope handling
     * (shared readers; duplicate `"data"` rejected, other duplicate keys
     * last-wins).
     */
    internal fun scanRawEnvelope(jsonText: String): RawResponseEnvelope {
        val reader = FastJsonReader(jsonText)
        reader.skipWhitespace()
        var errors: List<GraphQLError>? = null
        var incremental: List<IncrementalPayload>? = null
        var pending: List<IncrementalPending>? = null
        var completed: List<IncrementalCompleted>? = null
        var hasNext = false
        var extensions: Map<String, Any?>? = null
        var hasData = false
        var seenData = false
        reader.readObjectEntries { key ->
            when (key) {
                "data" -> {
                    if (seenData) {
                        throw IllegalArgumentException(
                            "Duplicate \"data\" key in GraphQL response envelope",
                        )
                    }
                    seenData = true
                    hasData = reader.peek() == '{'
                    reader.skipValue()
                }
                "errors" -> errors = readGraphQLErrors(reader)
                "incremental" -> incremental = readIncrementalPayloads(reader)
                "pending" -> pending = readIncrementalPending(reader)
                "completed" -> completed = readIncrementalCompleted(reader)
                "hasNext" -> hasNext = when (reader.peek()) {
                    't', 'f' -> reader.readBoolean()
                    else -> {
                        reader.skipValue()
                        false
                    }
                }
                "extensions" -> extensions = if (reader.peek() == '{') {
                    @Suppress("UNCHECKED_CAST")
                    reader.readAnyValue() as Map<String, Any?>
                } else {
                    reader.skipValue()
                    null
                }
                else -> reader.skipValue()
            }
        }
        reader.expectEnd()
        return RawResponseEnvelope(
            errors, incremental, hasNext, extensions, hasData, pending, completed,
        )
    }

    /**
     * Early-exit `data`-presence check for raw response text: scans
     * top-level keys, skipping values, and stops at the `data` key
     * (usually first) without decoding its subtree or validating the
     * rest of the envelope — full validation happens in normalization /
     * [scanRawEnvelope]. When no `data` key exists the whole envelope is
     * scanned and trailing garbage is rejected.
     */
    internal fun rawHasData(jsonText: String): Boolean {
        val reader = FastJsonReader(jsonText)
        reader.skipWhitespace()
        reader.expect('{')
        reader.skipWhitespace()
        if (reader.peek() == '}') {
            reader.pos++
            reader.expectEnd()
            return false
        }
        while (true) {
            val key = reader.readString()
            reader.skipWhitespace()
            reader.expect(':')
            reader.skipWhitespace()
            if (key == "data") return reader.peek() == '{'
            reader.skipValue()
            reader.skipWhitespace()
            when (reader.peek()) {
                ',' -> {
                    reader.pos++
                    reader.skipWhitespace()
                }
                '}' -> {
                    reader.pos++
                    reader.expectEnd()
                    return false
                }
                else -> throw IllegalArgumentException(
                    "Expected ',' or '}' at ${reader.pos}",
                )
            }
        }
    }

    /**
     * Materializes the `data` object of raw response text as a plain Map
     * (only when a caller reads [GraphQLResponse.data] or a mutation
     * updater receives it). The rest of the envelope is grammar-validated
     * by skipping; duplicate `"data"` is rejected, matching streaming.
     */
    internal fun decodeRawDataMap(jsonText: String): Map<String, Any?>? {
        val reader = FastJsonReader(jsonText)
        reader.skipWhitespace()
        var data: Map<String, Any?>? = null
        var seenData = false
        reader.readObjectEntries { key ->
            if (key == "data") {
                if (seenData) {
                    throw IllegalArgumentException(
                        "Duplicate \"data\" key in GraphQL response envelope",
                    )
                }
                seenData = true
                data = if (reader.peek() == '{') {
                    @Suppress("UNCHECKED_CAST")
                    reader.readAnyValue() as Map<String, Any?>
                } else {
                    reader.skipValue()
                    null
                }
            } else {
                reader.skipValue()
            }
        }
        reader.expectEnd()
        return data
    }

    /**
     * Decodes an already-parsed response object (e.g. a graphql-ws frame
     * payload) without re-serializing it to text first. `data` and
     * incremental `data`/`items` are carried as raw JsonElements
     * (parity item 25); their Map forms materialize lazily on access.
     */
    @OptIn(io.relaykotlin.runtime.RelayInternalApi::class)
    public fun decodeResponse(root: JsonObject): GraphQLResponse {
        val dataJson = root["data"]?.takeUnless { it is JsonNull } as? JsonObject

        val errors = parseErrors(root["errors"])

        // Both envelope generations (loop5 L5-6): deferSpec=20220824
        // label/path entries and newer id/subPath entries announced via
        // `pending` and closed via `completed`.
        val incremental = root["incremental"]?.takeUnless { it is JsonNull }?.jsonArray?.map { el ->
            val obj = el.jsonObject
            val incDataJson = obj["data"]?.takeUnless { it is JsonNull } as? JsonObject
            val itemsJson = obj["items"]?.takeUnless { it is JsonNull } as? JsonArray
            IncrementalPayload(
                label = parseEnvelopeString(obj["label"]),
                path = parseEnvelopePath(obj["path"]) ?: emptyList(),
                errors = parseErrors(obj["errors"]),
                dataJson = incDataJson,
                itemsJson = itemsJson,
                id = parseEnvelopeString(obj["id"]),
                subPath = parseEnvelopePath(obj["subPath"]),
            )
        }

        val pending = root["pending"]?.takeUnless { it is JsonNull }?.jsonArray?.mapNotNull { el ->
            val obj = el.jsonObject
            parseEnvelopeString(obj["id"])?.let { id ->
                IncrementalPending(
                    id = id,
                    path = parseEnvelopePath(obj["path"]) ?: emptyList(),
                    label = parseEnvelopeString(obj["label"]),
                )
            }
        }

        val completed = root["completed"]?.takeUnless { it is JsonNull }?.jsonArray?.mapNotNull { el ->
            val obj = el.jsonObject
            parseEnvelopeString(obj["id"])?.let { id ->
                IncrementalCompleted(id = id, errors = parseErrors(obj["errors"]))
            }
        }

        val hasNext = root["hasNext"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false
        @Suppress("UNCHECKED_CAST")
        val extensions = root["extensions"]?.takeUnless { it is JsonNull }
            ?.let { fromJsonElement(it) as? Map<String, Any?> }
        return GraphQLResponse(
            errors = errors,
            incremental = incremental,
            hasNext = hasNext,
            extensions = extensions,
            dataJson = dataJson,
            pending = pending,
            completed = completed,
        )
    }

    private fun parseErrors(element: JsonElement?): List<GraphQLError>? =
        element?.takeUnless { it is JsonNull }?.jsonArray?.map { el ->
            val obj = el.jsonObject
            val msg = obj["message"]?.jsonPrimitive?.content ?: "Unknown GraphQL error"
            val path = obj["path"]?.takeUnless { it is JsonNull }?.jsonArray?.mapNotNull { fromJsonElement(it) }
            @Suppress("UNCHECKED_CAST")
            val ext = obj["extensions"]?.takeUnless { it is JsonNull }?.let { fromJsonElement(it) as? Map<String, Any?> }
            GraphQLError(message = msg, path = path, extensions = ext)
        }

    /** String-or-number envelope scalar (ids are strings; some servers send numbers). */
    private fun parseEnvelopeString(element: JsonElement?): String? =
        element?.takeUnless { it is JsonNull }?.let { fromJsonElement(it) }?.toString()

    private fun parseEnvelopePath(element: JsonElement?): List<Any>? =
        element?.takeUnless { it is JsonNull }?.jsonArray?.mapNotNull { fromJsonElement(it) }

    /**
     * Encodes a variables value to JSON. Supported: null, String,
     * Boolean, finite Number, Enum (by name), List, Map with String
     * keys, and raw [JsonElement]. Anything else fails fast (loop5
     * L5-11): the previous `toString()` fallback silently corrupted
     * e.g. ByteArray (`[B@...`), Sets, and data-class instances into
     * meaningless strings the server would reject or misinterpret.
     * Convert custom scalars to a JSON-safe value first (generated
     * `Variables.toVariablesMap()` already does).
     */
    internal fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> {
            require(
                (value !is Double || value.isFinite()) &&
                    (value !is Float || value.isFinite()),
            ) { "GraphQL variable number must be finite, was $value" }
            JsonPrimitive(value)
        }
        is Enum<*> -> JsonPrimitive(value.name)
        is List<*> -> JsonArray(value.map { toJsonElement(it) })
        is Map<*, *> -> JsonObject(
            value.entries.associate { (k, v) ->
                require(k is String) {
                    "GraphQL variable map keys must be String, was ${k?.let { it::class.simpleName } ?: "null"}: $k"
                }
                k to toJsonElement(v)
            },
        )
        else -> throw IllegalArgumentException(
            "Unsupported GraphQL variable value type ${value::class.qualifiedName ?: value::class.simpleName}: " +
                "convert it to String/Boolean/Number/List/Map first " +
                "(generated Variables.toVariablesMap() does this for typed variables)",
        )
    }

    internal fun fromJsonElement(el: JsonElement): Any? = when (el) {
        is JsonNull -> null
        is JsonPrimitive -> if (el.isString) el.content else el.booleanOrNull ?: el.intOrNull ?: el.doubleOrNull ?: el.content
        is JsonArray -> el.map { fromJsonElement(it) }
        is JsonObject -> el.mapValues { (_, v) -> fromJsonElement(v) }
    }

    private fun percentEncode(value: String): String {
        val sb = StringBuilder()
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt().toChar()
            if (c.isLetterOrDigit() || c in "-._~") {
                sb.append(c)
            } else {
                sb.append('%')
                sb.append(byte.toInt().and(0xff).toString(16).uppercase().padStart(2, '0'))
            }
        }
        return sb.toString()
    }
}

/**
 * Runs a blocking transport call on [dispatcher] with coroutine
 * cancellation wired to [onCancel] (loop5 L5-5). A plain
 * `withContext(IO) { blockingCall() }` cannot be interrupted:
 * `Job.invokeOnCompletion` only fires after the blocked block
 * returns, so cancellation must go through
 * [suspendCancellableCoroutine]'s `invokeOnCancellation`, which fires
 * immediately (OkHttp `Call.cancel`, `HttpURLConnection.disconnect`,
 * closing a response stream). The blocking block runs detached; if it
 * finishes or fails after cancellation, resuming the cancelled
 * continuation is a no-op and the caller sees `CancellationException`.
 */
internal suspend fun <T> runBlockingCancellable(
    dispatcher: CoroutineDispatcher,
    onCancel: () -> Unit,
    block: () -> T,
): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { onCancel() }
    CoroutineScope(dispatcher + SupervisorJob()).launch {
        try {
            cont.resume(block())
        } catch (e: Throwable) {
            cont.resumeWithException(e)
        }
    }
}

/** Raw HTTP request handed to [HttpTransport.execute]. */
public data class HttpRequestData(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    /** JSON body for POST; null for GET/multipart. */
    val body: String? = null,
    val multipartContentType: String? = null,
    val multipartBody: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is HttpRequestData && method == other.method && url == other.url &&
            headers == other.headers && body == other.body &&
            multipartContentType == other.multipartContentType &&
            (multipartBody?.contentEquals(other.multipartBody ?: ByteArray(0)) ?: (other.multipartBody == null))

    override fun hashCode(): Int {
        var result = method.hashCode()
        result = 31 * result + url.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + (body?.hashCode() ?: 0)
        result = 31 * result + (multipartContentType?.hashCode() ?: 0)
        result = 31 * result + (multipartBody?.contentHashCode() ?: 0)
        return result
    }
}

/** Raw HTTP response: status/headers are exposed on [GraphQLResponse]. */
public data class HttpResponseData(
    val status: Int?,
    val headers: Map<String, List<String>>,
    val body: String,
)

/**
 * A streaming HTTP response (parity item 23): status/headers are known
 * before the body is read, and [body] emits raw byte chunks as they
 * arrive so `multipart/mixed` incremental delivery can be parsed and
 * published chunk-by-chunk instead of after the whole body downloads.
 * Collecting [body] to completion (or cancelling collection) closes the
 * underlying response; call [close] instead when the body will not be
 * collected at all (e.g. a 401 retry discards the first response).
 */
public class HttpStreamingResponse(
    public val status: Int?,
    public val headers: Map<String, List<String>>,
    public val body: Flow<ByteArray>,
    public val close: () -> Unit = {},
)

/**
 * HTTP transport. Implementations only need [post]; [execute] defaults to
 * dispatching to [post]/[get]/[postMultipart] with unknown status/headers.
 * Built-in transports override [execute] to report status/headers and to
 * return non-2xx bodies instead of throwing (the network layer decides
 * between GraphQL-errors delivery and [GraphQLHttpException]).
 */
public fun interface HttpTransport {
    public suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String

    public suspend fun get(
        url: String,
        headers: Map<String, String>,
    ): String = throw UnsupportedOperationException(
        "This HttpTransport does not support GET; override get() or execute()",
    )

    public suspend fun postMultipart(
        url: String,
        headers: Map<String, String>,
        contentType: String,
        body: ByteArray,
    ): String = throw UnsupportedOperationException(
        "This HttpTransport does not support multipart uploads; override postMultipart() or execute()",
    )

    /**
     * Streaming variant of [execute] for incremental delivery. Returns
     * null (the default) when the transport cannot stream; the network
     * layer then falls back to [execute] and parses the whole body.
     * Built-in transports (OkHttp/JDK/Android) override this.
     */
    public suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse? = null

    public suspend fun execute(request: HttpRequestData): HttpResponseData {
        val body = when {
            request.method == "GET" -> get(request.url, request.headers)
            request.multipartBody != null -> postMultipart(
                request.url,
                request.headers,
                request.multipartContentType ?: "multipart/form-data",
                request.multipartBody,
            )
            else -> post(request.url, request.headers, request.body.orEmpty())
        }
        return HttpResponseData(status = null, headers = emptyMap(), body = body)
    }
}

/**
 * GraphQL-over-HTTP [Network] factory. Decisions (parity item 14):
 *
 * - Dynamic auth: [headerProvider] is evaluated on every request (fetch,
 *   stream, and each retry) and merged over static [headers]; a 401 with a
 *   provider present retries once with freshly evaluated headers. There is
 *   no other automatic retry.
 * - GET: opt-in via [getForQueries] for QUERY operations without uploads
 *   (mutations/subscriptions always POST). Requires transport GET support.
 * - Batch: opt-in via [batchWindowMs] > 0; QUERY operations arriving
 *   within the window (up to [maxBatchSize]) coalesce into one POST of a
 *   JSON array, responses demultiplexed in order. Mutations, uploads, and
 *   GET requests are never batched. The server must support batched
 *   operations. Cancelling a caller does not remove its operation from an
 *   already-queued batch.
 * - Upload: variables containing [GraphQLUpload] switch the request to
 *   GraphQL multipart (`operations`/`map`/files). Requires transport
 *   multipart support.
 * - Persisted queries: [persistedQueryMode], default doc_id-only.
 * - Status/headers: exposed on [GraphQLResponse.httpStatus] /
 *   [GraphQLResponse.httpHeaders] when the transport reports them.
 */
public object HttpGraphQLNetwork {
    public fun create(
        url: String,
        headers: Map<String, String> = emptyMap(),
        transport: HttpTransport,
        headerProvider: (suspend () -> Map<String, String>)? = null,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        getForQueries: Boolean = false,
        batchWindowMs: Long = 0,
        maxBatchSize: Int = 10,
        incrementalMultipart: Boolean = false,
    ): Network {
        val executor = HttpExecutor(
            url = url,
            staticHeaders = headers,
            headerProvider = headerProvider,
            transport = transport,
            persistedQueryMode = persistedQueryMode,
        )
        val batcher = if (batchWindowMs > 0) {
            QueryBatcher(executor, batchWindowMs, maxBatchSize)
        } else {
            null
        }
        return Network.create(
            fetchFn = { params, variables ->
                val hasUpload = containsUpload(variables)
                if (batcher != null && params.operationKind == OperationKind.QUERY &&
                    !getForQueries && !hasUpload
                ) {
                    batcher.execute(params, variables)
                } else {
                    executor.execute(params, variables, useGet = getForQueries && !hasUpload)
                }
            },
            streamFetchFn = if (incrementalMultipart) {
                StreamFetchFunction { params, variables ->
                    executor.executeStream(params, variables)
                }
            } else {
                null
            },
        )
    }

    internal fun containsUpload(value: Any?): Boolean = when (value) {
        is GraphQLUpload -> true
        is Map<*, *> -> value.values.any { containsUpload(it) }
        is List<*> -> value.any { containsUpload(it) }
        else -> false
    }
}

private class HttpExecutor(
    private val url: String,
    private val staticHeaders: Map<String, String>,
    private val headerProvider: (suspend () -> Map<String, String>)?,
    private val transport: HttpTransport,
    private val persistedQueryMode: PersistedQueryMode,
) {
    private suspend fun mergedHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        mapOf("Content-Type" to "application/json") + staticHeaders + extra +
            (headerProvider?.invoke() ?: emptyMap())

    suspend fun execute(
        params: RequestParameters,
        variables: Map<String, Any?>,
        useGet: Boolean,
    ): GraphQLResponse {
        var response = executeOnce(params, variables, useGet, includeQueryText = null)
        // APQ: hash-only first, retry once with query text when the server
        // does not know the persisted query yet.
        if (persistedQueryMode == PersistedQueryMode.APQ && params.id != null &&
            params.text != null && isPersistedQueryNotFound(response)
        ) {
            response = executeOnce(params, variables, useGet, includeQueryText = true)
        }
        return response
    }

    private suspend fun executeOnce(
        params: RequestParameters,
        variables: Map<String, Any?>,
        useGet: Boolean,
        includeQueryText: Boolean?,
    ): GraphQLResponse {
        var raw = transport.execute(buildRequest(params, variables, useGet, includeQueryText, extraHeaders = emptyMap()))
        // Dynamic auth refresh: one retry with re-evaluated headers on 401.
        if (raw.status == 401 && headerProvider != null) {
            raw = transport.execute(buildRequest(params, variables, useGet, includeQueryText, extraHeaders = emptyMap()))
        }
        return decodeWithHttpMetadata(raw)
    }

    private suspend fun buildRequest(
        params: RequestParameters,
        variables: Map<String, Any?>,
        useGet: Boolean,
        includeQueryText: Boolean?,
        extraHeaders: Map<String, String>,
    ): HttpRequestData {
        val headers = mergedHeaders(extraHeaders)
        val uploads = mutableListOf<Pair<String, GraphQLUpload>>()
        val nulledVariables = extractUploads(variables, "variables", uploads)
        return when {
            uploads.isNotEmpty() -> {
                val operations = GraphQLJsonCodec.encodeRequest(
                    params,
                    @Suppress("UNCHECKED_CAST") (nulledVariables as Map<String, Any?>),
                    persistedQueryMode,
                    includeQueryText,
                )
                val mapJson = uploads.mapIndexed { index, (path, _) ->
                    "\"$index\":[\"$path\"]"
                }.joinToString(",", "{", "}")
                val boundary = "----RelayKotlinBoundary${Random.nextLong().toString(16)}"
                HttpRequestData(
                    method = "POST",
                    url = url,
                    headers = headers - "Content-Type",
                    multipartContentType = "multipart/form-data; boundary=$boundary",
                    multipartBody = buildMultipartBody(boundary, operations, mapJson, uploads.map { it.second }),
                )
            }
            useGet && params.operationKind == OperationKind.QUERY -> {
                val separator = if (url.contains('?')) "&" else "?"
                HttpRequestData(
                    method = "GET",
                    url = url + separator + GraphQLJsonCodec.encodeGetQueryString(
                        params,
                        variables,
                        persistedQueryMode,
                        includeQueryText,
                    ),
                    headers = headers - "Content-Type",
                )
            }
            else -> HttpRequestData(
                method = "POST",
                url = url,
                headers = headers,
                body = GraphQLJsonCodec.encodeRequest(params, variables, persistedQueryMode, includeQueryText),
            )
        }
    }

    suspend fun executeBatch(
        operations: List<Pair<RequestParameters, Map<String, Any?>>>,
    ): List<GraphQLResponse> {
        var raw = transport.execute(
            HttpRequestData(
                method = "POST",
                url = url,
                headers = mergedHeaders(),
                body = GraphQLJsonCodec.encodeBatchRequest(operations, persistedQueryMode),
            ),
        )
        if (raw.status == 401 && headerProvider != null) {
            raw = transport.execute(
                HttpRequestData(
                    method = "POST",
                    url = url,
                    headers = mergedHeaders(),
                    body = GraphQLJsonCodec.encodeBatchRequest(operations, persistedQueryMode),
                ),
            )
        }
        if (raw.status != null && raw.status !in 200..299) {
            throw GraphQLHttpException(raw.status, raw.headers, raw.body)
        }
        val responses = GraphQLJsonCodec.decodeBatchResponse(raw.body)
        require(responses.size == operations.size) {
            "Batched GraphQL response count ${responses.size} != request count ${operations.size}"
        }
        return responses.map {
            it.withHttpMetadata(raw.status, raw.headers)
        }
    }

    /**
     * Incremental delivery stream. When the transport can stream
     * ([HttpTransport.executeStreaming], parity item 23), `multipart/mixed`
     * parts are parsed and emitted as their terminating boundary arrives —
     * the first `@defer` chunk is published while later chunks are still
     * downloading, and only the current part is buffered. Transports
     * without streaming fall back to whole-body parsing. A plain JSON
     * response is accumulated and emitted once (it is a single payload).
     */
    fun executeStream(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> = flow {
        suspend fun buildStreamRequest(): HttpRequestData = buildRequest(
            params,
            variables,
            useGet = false,
            includeQueryText = null,
            extraHeaders = mapOf(
                // Advertise the 20220824 envelope; the newer
                // pending/completed envelope is parsed too when a
                // server sends it regardless (loop5 L5-6).
                "Accept" to "multipart/mixed; deferSpec=20220824, application/json",
            ),
        )
        var streaming = transport.executeStreaming(buildStreamRequest())
        if (streaming != null && streaming.status == 401 && headerProvider != null) {
            // Dynamic auth refresh: discard and retry once with fresh headers.
            streaming.close()
            streaming = transport.executeStreaming(buildStreamRequest())
        }
        if (streaming == null) {
            var raw = transport.execute(buildStreamRequest())
            if (raw.status == 401 && headerProvider != null) {
                raw = transport.execute(buildStreamRequest())
            }
            if (raw.status != null && raw.status !in 200..299) {
                // GraphQL errors payloads still go through the error policy.
                val decoded = runCatching {
                    decodeErrorPayload(raw.body)
                }.getOrNull()
                if (decoded?.errors.isNullOrEmpty()) {
                    throw GraphQLHttpException(raw.status, raw.headers, raw.body)
                }
                emit(decoded!!.withHttpMetadata(raw.status, raw.headers))
                return@flow
            }
            if (raw.body.trimStart().startsWith("{")) {
                emit(
                    GraphQLJsonCodec.decodeResponse(raw.body)
                        .withHttpMetadata(raw.status, raw.headers),
                )
            } else {
                val boundary = MultipartIncrementalParser.boundaryFromContentType(
                    raw.headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                        ?.value?.firstOrNull(),
                ) ?: "-"
                for (chunk in MultipartIncrementalParser.parse(raw.body, boundary)) {
                    emit(chunk.withHttpMetadata(raw.status, raw.headers))
                }
            }
            return@flow
        }

        val status = streaming.status
        val headers = streaming.headers
        val contentType = headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.firstOrNull()
        val isMultipart = contentType?.contains("multipart", ignoreCase = true) == true
        if (status != null && status !in 200..299) {
            // Error bodies are single payloads: accumulate, then apply the
            // same GraphQL-errors-vs-HTTP-exception decision as execute().
            val bodyBytes = mutableListOf<ByteArray>()
            streaming.body.collect { bodyBytes.add(it) }
            val bodyText = bodyBytes.fold(ByteArray(0)) { acc, chunk -> acc + chunk }.decodeToString()
            val decoded = runCatching {
                decodeErrorPayload(bodyText)
            }.getOrNull()
            if (decoded?.errors.isNullOrEmpty()) {
                throw GraphQLHttpException(status, headers, bodyText)
            }
            emit(decoded!!.withHttpMetadata(status, headers))
            return@flow
        }
        if (isMultipart) {
            val boundary = MultipartIncrementalParser.boundaryFromContentType(contentType) ?: "-"
            val parser = MultipartIncrementalStreamParser(boundary)
            streaming.body.collect { bytes ->
                for (chunk in parser.feed(bytes)) {
                    emit(chunk.withHttpMetadata(status, headers))
                }
            }
            for (chunk in parser.finish()) {
                emit(chunk.withHttpMetadata(status, headers))
            }
        } else {
            val bodyBytes = mutableListOf<ByteArray>()
            streaming.body.collect { bodyBytes.add(it) }
            val bodyText = bodyBytes.fold(ByteArray(0)) { acc, chunk -> acc + chunk }.decodeToString()
            if (bodyText.trimStart().startsWith("{")) {
                emit(
                    GraphQLJsonCodec.decodeResponse(bodyText)
                        .withHttpMetadata(status, headers),
                )
            } else {
                // Multipart body without a multipart Content-Type.
                for (chunk in MultipartIncrementalParser.parse(bodyText)) {
                    emit(chunk.withHttpMetadata(status, headers))
                }
            }
        }
    }

    /**
     * Probes a non-2xx body for a GraphQL errors payload. The raw
     * response keeps its text (so the environment's streaming/tree
     * policy still decides normalization); forcing [GraphQLResponse.errors]
     * validates the envelope. When the streaming scan rejects the body
     * (duplicate `"data"` key, nesting deeper than its limit) the tree
     * decoder gets a chance to prime envelope + data instead, so a
     * `useStreamingJsonNormalization = false` environment still sees
     * the GraphQL errors rather than a bare HTTP exception. Returns
     * null when neither decoder accepts the body.
     */
    private fun decodeErrorPayload(body: String): GraphQLResponse? =
        runCatching {
            GraphQLJsonCodec.decodeResponse(body).also { it.errors }
        }.getOrNull() ?: runCatching {
            GraphQLJsonCodec.decodeResponse(body).also { it.primeRawTreeFromText() }
        }.getOrNull()

    private fun decodeWithHttpMetadata(raw: HttpResponseData): GraphQLResponse {
        if (raw.status != null && raw.status !in 200..299) {
            val decoded = runCatching {
                decodeErrorPayload(raw.body)
            }.getOrNull()
            if (decoded == null || decoded.errors.isNullOrEmpty()) {
                throw GraphQLHttpException(raw.status, raw.headers, raw.body)
            }
            return decoded.withHttpMetadata(raw.status, raw.headers)
        }
        return GraphQLJsonCodec.decodeResponse(raw.body)
            .withHttpMetadata(raw.status, raw.headers)
    }

    private fun isPersistedQueryNotFound(response: GraphQLResponse): Boolean =
        // A payload the streaming envelope scan rejects (duplicate
        // "data", over-deep nesting) is not an APQ miss; leave it for
        // the environment, whose streaming/tree-fallback policy decides.
        runCatching { response.errors }.getOrNull()?.any { error ->
            error.message.contains("PersistedQueryNotFound") ||
                error.extensions?.get("code") == "PERSISTED_QUERY_NOT_FOUND"
        } ?: false

    /** Returns [value] with uploads replaced by null; records their variable paths. */
    private fun extractUploads(
        value: Any?,
        path: String,
        uploads: MutableList<Pair<String, GraphQLUpload>>,
    ): Any? = when (value) {
        is GraphQLUpload -> {
            uploads.add(path to value)
            null
        }
        is Map<*, *> -> value.entries.associate { (k, v) ->
            require(k is String) {
                "GraphQL variable map keys must be String, was ${k?.let { it::class.simpleName } ?: "null"}: $k"
            }
            k to extractUploads(v, "$path.$k", uploads)
        }
        is List<*> -> value.mapIndexed { index, item ->
            extractUploads(item, "$path.$index", uploads)
        }
        else -> value
    }

    private fun buildMultipartBody(
        boundary: String,
        operations: String,
        mapJson: String,
        files: List<GraphQLUpload>,
    ): ByteArray {
        val out = mutableListOf<ByteArray>()
        fun text(s: String) {
            out.add(s.encodeToByteArray())
        }
        text("--$boundary\r\nContent-Disposition: form-data; name=\"operations\"\r\n\r\n$operations\r\n")
        text("--$boundary\r\nContent-Disposition: form-data; name=\"map\"\r\n\r\n$mapJson\r\n")
        files.forEachIndexed { index, file ->
            val safeName = file.fileName.replace("\"", "_").replace("\r", "_").replace("\n", "_")
            text(
                "--$boundary\r\nContent-Disposition: form-data; name=\"$index\"; " +
                    "filename=\"$safeName\"\r\nContent-Type: ${file.contentType}\r\n\r\n",
            )
            out.add(file.bytes)
            text("\r\n")
        }
        text("--$boundary--\r\n")
        val total = out.sumOf { it.size }
        val result = ByteArray(total)
        var offset = 0
        for (part in out) {
            part.copyInto(result, offset)
            offset += part.size
        }
        return result
    }
}

/**
 * Coalesces concurrent QUERY executions into batched POSTs. Owns a
 * supervisor scope for the flush timer; the batch is flushed after
 * [windowMs] or when [maxBatchSize] operations are queued.
 */
private class QueryBatcher(
    private val executor: HttpExecutor,
    private val windowMs: Long,
    private val maxBatchSize: Int,
) {
    private data class Pending(
        val params: RequestParameters,
        val variables: Map<String, Any?>,
        val result: CompletableDeferred<GraphQLResponse>,
    )

    private val mutex = Mutex()
    private val pending = mutableListOf<Pending>()
    private var timerRunning = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    suspend fun execute(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): GraphQLResponse {
        val deferred = CompletableDeferred<GraphQLResponse>()
        var flushNow: List<Pending>? = null
        mutex.withLock {
            pending.add(Pending(params, variables, deferred))
            if (pending.size >= maxBatchSize) {
                flushNow = pending.toList()
                pending.clear()
            } else if (!timerRunning) {
                timerRunning = true
                scope.launch {
                    delay(windowMs)
                    val batch = mutex.withLock {
                        timerRunning = false
                        val copy = pending.toList()
                        pending.clear()
                        copy
                    }
                    if (batch.isNotEmpty()) flush(batch)
                }
            }
        }
        flushNow?.let { flush(it) }
        return deferred.await()
    }

    private suspend fun flush(batch: List<Pending>) {
        try {
            val responses = executor.executeBatch(batch.map { it.params to it.variables })
            batch.zip(responses).forEach { (pending, response) ->
                pending.result.complete(response)
            }
        } catch (e: Throwable) {
            batch.forEach { it.result.completeExceptionally(e) }
        }
    }
}
