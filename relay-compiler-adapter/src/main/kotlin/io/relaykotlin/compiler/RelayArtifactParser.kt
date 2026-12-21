@file:OptIn(io.relaykotlin.runtime.RelayInternalApi::class)

package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.CatchTo
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.LiveQueryMetadata
import io.relaykotlin.runtime.query.NormalizationArgument
import io.relaykotlin.runtime.query.NormalizationArgumentDefinition
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.PaginationMetadata
import io.relaykotlin.runtime.query.ReaderArgument
import io.relaykotlin.runtime.query.ReaderArgumentDefinition
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.ResolverNormalizationInfo
import io.relaykotlin.runtime.query.RequestMetadata
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.query.RequiredAction
import io.relaykotlin.runtime.query.parseOperationHeaderDirectives
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

public data class ParsedRefetchMetadata(
    val refetchQueryName: String,
    val pagination: PaginationMetadata? = null,
)

public sealed interface ParsedRelayArtifact {
    public data class RequestArtifact(val request: ConcreteRequest) : ParsedRelayArtifact
    public data class FragmentArtifact(
        val fragment: ReaderFragment,
        val refetchMetadata: ParsedRefetchMetadata? = null,
        val isPlural: Boolean = false,
        val isInline: Boolean = false,
    ) : ParsedRelayArtifact
    public data class SplitOperationArtifact(val operation: NormalizationOperation) : ParsedRelayArtifact

    /**
     * `@inline` fragment artifact: the compiler emits only
     * `{kind: "InlineDataFragment", name}` — selections and type live on the
     * `InlineDataFragmentSpread`s in artifacts that spread it. The runner
     * synthesizes the fragment definition from those spreads when generating
     * a whole artifact directory.
     */
    public data class InlineDataFragmentArtifact(val name: String) : ParsedRelayArtifact
}

/**
 * Parses Meta `relay-compiler` artifacts into `relay-runtime` AST models
 * ([ConcreteRequest] / [ReaderFragment]). Accepts raw JSON, JS artifacts
 * (`var node = (function () { var v0 = ...; return {...}; })();` plus the
 * `.hash` stamp and `module.exports`), and TS artifacts (imports, type
 * declarations, `const node: ConcreteRequest = ...`, `export default node`).
 *
 * Unknown selection/argument kinds fail fast with the artifact context
 * instead of being silently dropped: a dropped selection would otherwise
 * surface much later as missing data or a handler that never fires.
 */
public object RelayArtifactParser {
    private val json = Json { ignoreUnknownKeys = true }

    public fun parse(content: String): ParsedRelayArtifact {
        val root = extractRootObject(content)
        val kind = root.optString("kind")
            ?: error("Relay artifact missing 'kind' field")

        return when (kind) {
            "Request" -> ParsedRelayArtifact.RequestArtifact(parseConcreteRequest(root))
            "Fragment" -> {
                val meta = root["metadata"]?.takeUnless { it is JsonNull }?.jsonObject
                val fragment = parseReaderFragment(root, "fragment artifact")
                ParsedRelayArtifact.FragmentArtifact(
                    fragment = fragment,
                    refetchMetadata = parseRefetchMetadata(meta, fragment.selections),
                    isPlural = meta?.optBoolean("plural", "fragment metadata") ?: false,
                    isInline = meta?.optBoolean("inline", "fragment metadata") ?: false,
                )
            }
            "SplitOperation" -> ParsedRelayArtifact.SplitOperationArtifact(
                parseNormalizationOperation(root, "split operation artifact"),
            )
            "InlineDataFragment" -> ParsedRelayArtifact.InlineDataFragmentArtifact(
                root.reqString("name", "InlineDataFragment artifact"),
            )
            else -> error(
                "Unsupported Relay artifact kind: '$kind' " +
                    "(supported: Request, Fragment, SplitOperation, InlineDataFragment)",
            )
        }
    }

    private fun extractRootObject(content: String): JsonObject {
        val trimmed = content.trim()
        return if (trimmed.startsWith("{")) {
            json.parseToJsonElement(trimmed).jsonObject
        } else {
            JsArtifactExtractor.extract(content)
        }
    }

    // --- Field access helpers: clear errors instead of NPEs ---

    private fun JsonObject.optString(key: String): String? {
        val element = this[key]?.takeUnless { it is JsonNull } ?: return null
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            error("Relay artifact field '$key' must be a string, was $element")
        }
        return primitive.content
    }

    /** Required boolean field: missing/non-boolean fails fast (loop8). */
    private fun JsonObject.reqBoolean(key: String, ctx: String): Boolean {
        val element = this[key]?.takeUnless { it is JsonNull }
            ?: error("Relay artifact $ctx is missing required boolean field '$key'")
        return (element as? JsonPrimitive)?.booleanOrNull
            ?: error("Relay artifact $ctx field '$key' must be a boolean, was $element")
    }

    /** Optional boolean metadata: absent is null, present non-boolean fails fast. */
    private fun JsonObject.optBoolean(key: String, ctx: String): Boolean? {
        val element = this[key]?.takeUnless { it is JsonNull } ?: return null
        return (element as? JsonPrimitive)?.booleanOrNull
            ?: error("Relay artifact $ctx field '$key' must be a boolean, was $element")
    }

    private fun JsonObject.reqString(key: String, ctx: String): String =
        optString(key) ?: error("Relay artifact $ctx is missing required string field '$key'")

    private fun JsonObject.reqObject(key: String, ctx: String): JsonObject =
        this[key]?.takeUnless { it is JsonNull }?.jsonObject
            ?: error("Relay artifact $ctx is missing required object field '$key'")

    private fun JsonObject.optArray(key: String): List<JsonObject> {
        val element = this[key]?.takeUnless { it is JsonNull } ?: return emptyList()
        val array = element as? JsonArray
            ?: error("Relay artifact field '$key' must be an array, was $element")
        return array.map {
            it as? JsonObject
                ?: error("Relay artifact field '$key' must contain objects, was $it")
        }
    }

    private fun parseConcreteRequest(obj: JsonObject): ConcreteRequest {
        val paramsObj = obj.reqObject("params", "Request")
        val kindStr = paramsObj.reqString("operationKind", "Request params")
        val opKind = when (kindStr.lowercase()) {
            "query" -> OperationKind.QUERY
            "mutation" -> OperationKind.MUTATION
            "subscription" -> OperationKind.SUBSCRIPTION
            else -> error("Unknown operationKind: '$kindStr' in Request params")
        }
        val name = paramsObj.reqString("name", "Request params")
        val text = paramsObj.optString("text")
        val params = RequestParameters(
            name = name,
            operationKind = opKind,
            id = paramsObj.optString("id"),
            text = text,
            cacheID = paramsObj.optString("cacheID"),
            metadata = parseRequestMetadata(paramsObj, name, opKind, text),
        )
        val operation = parseNormalizationOperation(obj.reqObject("operation", "Request '$name'"), "operation of Request '$name'")
        val fragment = parseReaderFragment(obj.reqObject("fragment", "Request '$name'"), "fragment of Request '$name'")
        return ConcreteRequest(params = params, operation = operation, fragment = fragment)
    }

    /**
     * `params.metadata` -> [RequestMetadata] (loop5 L5-3), modeling only
     * the `live` entry; unknown metadata keys are ignored (the shape is
     * extensible across compiler versions).
     *
     * Lowering verified against the pinned relay-compiler 21.0.1 with
     * `directive @live on QUERY` + `directive @client_polling(interval:
     * Int!) on QUERY` declared in the schema:
     * - `@client_polling(interval: N)` -> `metadata.live.polling_interval
     *   = N` (also when declared via `schemaExtensions`, in which case
     *   the directive is stripped from the operation text).
     * - `@live` alone -> `metadata = {}` (no signal at all); recovered
     *   here from the operation text, which retains `@live` only when
     *   declared in the main schema. Declared via `schemaExtensions`,
     *   `@live` is stripped from the text and unrecoverable — the docs
     *   tell users to declare it in the main schema.
     * - Both -> `polling_interval` only; polling wins at runtime.
     *
     * The operation text is also a fallback for `@client_polling` when
     * metadata is absent (hand-written/older artifacts). Non-query
     * operations carrying either directive (in metadata or text) fail
     * fast: the compiler emits no live metadata for them and silently
     * ignoring a polling mutation would hide a document mistake.
     * A non-positive or non-integer interval fails fast with the
     * operation name (the compiler happily emits 0/negative intervals).
     */
    private fun parseRequestMetadata(
        paramsObj: JsonObject,
        name: String,
        opKind: OperationKind,
        text: String?,
    ): RequestMetadata? {
        val metadataObj = paramsObj["metadata"]
            ?.takeUnless { it is JsonNull }
            ?.let {
                it as? JsonObject
                    ?: error("Request '$name' params.metadata must be an object, was $it")
            }
        val liveObj = metadataObj?.get("live")
            ?.takeUnless { it is JsonNull }
            ?.let {
                it as? JsonObject
                    ?: error("Request '$name' params.metadata.live must be an object, was $it")
            }
        val headerDirectives = text?.let { parseOperationHeaderDirectives(it) }.orEmpty()
        val textLive = headerDirectives.any { it.name == "live" }
        val textPolling = headerDirectives.firstOrNull { it.name == "client_polling" }

        if (liveObj == null && !textLive && textPolling == null) return null
        require(opKind == OperationKind.QUERY) {
            "Request '$name' is a ${opKind.name.lowercase()} but carries " +
                "@live/@client_polling; those directives are only supported on queries " +
                "(declare them 'on QUERY' and remove them from this operation)"
        }

        val metadataInterval = liveObj?.get("polling_interval")
            ?.takeUnless { it is JsonNull }
            ?.let { element ->
                val primitive = element as? JsonPrimitive
                primitive?.longOrNull
                    ?: error(
                        "Request '$name' params.metadata.live.polling_interval must be " +
                            "an integer number of milliseconds, was $element",
                    )
            }
        val intervalMs = metadataInterval ?: textPolling?.let {
            parseClientPollingInterval(it.argumentsText, name)
        }
        if (intervalMs != null) {
            require(intervalMs > 0) {
                "Request '$name' @client_polling interval must be positive, was " +
                    "$intervalMs (use @client_polling(interval: <positive milliseconds>))"
            }
        }
        return RequestMetadata(live = LiveQueryMetadata(pollingIntervalMs = intervalMs))
    }

    /** Literal `interval: N` from a `@client_polling(...)` argument list. */
    private fun parseClientPollingInterval(argumentsText: String?, name: String): Long {
        val match = argumentsText?.let { args ->
            // Blank out string literals so an "interval: N" inside a
            // string argument cannot masquerade as the real argument.
            val scrubbed = args.replace(Regex(""""(?:\\.|[^"\\])*""""), "\"\"")
            Regex("""(?:^|,)\s*interval\s*:\s*(-?\d+)""").find(scrubbed)
        } ?: error(
            "Request '$name' carries @client_polling in its operation text but no " +
                "params.metadata.live.polling_interval and no literal interval argument; " +
                "declare 'directive @client_polling(interval: Int!) on QUERY' in the schema " +
                "so relay-compiler lowers it, and use a literal interval",
        )
        return match.groupValues[1].toLongOrNull()
            ?: error("Request '$name' @client_polling interval is out of range: ${match.groupValues[1]}")
    }

    private fun parseReaderFragment(obj: JsonObject, ctx: String): ReaderFragment {
        obj.optString("kind")?.let {
            require(it == "Fragment") { "Expected Fragment kind in $ctx but found '$it'" }
        }
        val name = obj.reqString("name", ctx)
        val type = obj.reqString("type", ctx)
        val argDefs = obj.optArray("argumentDefinitions").map { a ->
            val argName = a.reqString("name", "argument definition of fragment '$name'")
            when (val argKind = a.optString("kind")) {
                "LocalArgument" -> ReaderArgumentDefinition.LocalArgument(
                    name = argName,
                    defaultValue = a["defaultValue"]?.toKotlinValue(),
                )
                "RootArgument" -> ReaderArgumentDefinition.RootArgument(name = argName)
                else -> error(
                    "Unknown argument definition kind '$argKind' for '$argName' in fragment '$name' " +
                        "(supported: LocalArgument, RootArgument)",
                )
            }
        }
        val selections = obj.optArray("selections").map {
            parseReaderSelection(it, "fragment '$name'")
        }
        // `@throwOnFieldError` on the query/fragment definition lowers
        // to fragment metadata (loop6 L6-4, verified against
        // relay-compiler 21.0.1); other metadata keys are modeled
        // elsewhere (refetch/plural/inline) or ignored.
        val metadataObj = obj["metadata"]?.takeUnless { it is JsonNull }
        val throwOnFieldError = when {
            metadataObj == null -> false
            metadataObj is JsonObject ->
                metadataObj.optBoolean("throwOnFieldError", "fragment '$name' metadata") ?: false
            else -> error("Fragment '$name' metadata must be an object, was $metadataObj")
        }
        return ReaderFragment(
            name = name,
            type = type,
            argumentDefinitions = argDefs,
            selections = selections,
            throwOnFieldError = throwOnFieldError,
        )
    }

    private fun parseReaderSelection(obj: JsonObject, ctx: String): ReaderSelection {
        val kind = obj.optString("kind")
            ?: error("Reader selection in $ctx is missing 'kind'")
        return when (kind) {
            "ScalarField" -> ReaderSelection.ScalarField(
                name = obj.reqString("name", "ScalarField in $ctx"),
                alias = obj.optString("alias"),
                args = obj.optArray("args").map { parseReaderArg(it, ctx) },
                storageKey = obj.optString("storageKey"),
            )
            "LinkedField" -> {
                val name = obj.reqString("name", "LinkedField in $ctx")
                ReaderSelection.LinkedField(
                    name = name,
                    alias = obj.optString("alias"),
                    args = obj.optArray("args").map { parseReaderArg(it, ctx) },
                    storageKey = obj.optString("storageKey"),
                    plural = obj.reqBoolean("plural", "LinkedField '$name' in $ctx"),
                    concreteType = obj.optString("concreteType"),
                    selections = obj.optArray("selections").map {
                        parseReaderSelection(it, "$ctx > LinkedField '$name'")
                    },
                )
            }
            "FragmentSpread" -> ReaderSelection.FragmentSpread(
                name = obj.reqString("name", "FragmentSpread in $ctx"),
                args = obj.optArray("args").map { parseReaderArg(it, ctx) },
            )
            "InlineFragment" -> {
                val type = obj.reqString("type", "InlineFragment in $ctx")
                ReaderSelection.InlineFragment(
                    type = type,
                    selections = obj.optArray("selections").map {
                        parseReaderSelection(it, "$ctx > InlineFragment on '$type'")
                    },
                    abstractKey = obj.optString("abstractKey"),
                )
            }
            "RequiredField" -> {
                val action = when (val raw = obj.reqString("action", "RequiredField in $ctx").uppercase()) {
                    "THROW" -> RequiredAction.THROW
                    "LOG" -> RequiredAction.LOG
                    "NONE" -> RequiredAction.NONE
                    // relay-compiler 21.0.1 RequiredFieldAction value
                    // that bypasses semantic-nullability validation;
                    // runtime behavior is identical to THROW (loop6 L6-5).
                    "DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD" ->
                        RequiredAction.DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD
                    else -> error(
                        "Unknown RequiredField action '$raw' in $ctx (supported: THROW, LOG, NONE, " +
                            "DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD)",
                    )
                }
                ReaderSelection.RequiredField(
                    field = parseReaderSelection(obj.reqObject("field", "RequiredField in $ctx"), ctx),
                    action = action,
                    path = obj.optString("path") ?: "",
                )
            }
            "CatchField" -> {
                val to = when (val raw = obj.reqString("to", "CatchField in $ctx").uppercase()) {
                    "NULL" -> CatchTo.NULL
                    "RESULT" -> CatchTo.RESULT
                    else -> error("Unknown CatchField 'to' value '$raw' in $ctx (supported: RESULT, NULL)")
                }
                ReaderSelection.CatchField(
                    field = parseReaderSelection(obj.reqObject("field", "CatchField in $ctx"), ctx),
                    to = to,
                )
            }
            "ClientExtension" -> ReaderSelection.ClientExtension(
                selections = obj.optArray("selections").map {
                    parseReaderSelection(it, "$ctx > ClientExtension")
                },
            )
            "RelayResolver" -> parseReaderRelayResolver(obj, ctx)
            "ClientEdgeToClientObject" -> {
                // Object-returning resolver with sub-selections to a
                // client type (loop6 L6-1). modelResolvers maps concrete
                // type -> __relay_model_instance RelayResolver (strong
                // types; null for @weak). serverObjectOperations is
                // null in relay-compiler 21.0.1 output; when present it
                // is a list of require(...) operation references, kept
                // by name (generated code resolves client-edge
                // operations from the artifact set).
                val backing = parseReaderRelayResolver(
                    obj.reqObject("backingField", "ClientEdgeToClientObject in $ctx"),
                    "$ctx > ClientEdgeToClientObject backingField",
                )
                val linkedObj = obj.reqObject("linkedField", "ClientEdgeToClientObject in $ctx")
                val linked = parseReaderSelection(linkedObj, "$ctx > ClientEdgeToClientObject")
                    as? ReaderSelection.LinkedField
                    ?: error(
                        "ClientEdgeToClientObject linkedField in $ctx must be a LinkedField, " +
                            "was '${linkedObj.optString("kind")}'",
                    )
                val modelResolvers = obj["modelResolvers"]
                    ?.takeUnless { it is JsonNull }
                    ?.jsonObject
                    ?.mapValues { (type, resolverObj) ->
                        parseReaderRelayResolver(
                            resolverObj.jsonObject,
                            "$ctx > ClientEdgeToClientObject modelResolvers[$type]",
                        )
                    }
                    ?: emptyMap()
                ReaderSelection.ClientEdgeToClientObject(
                    backingField = backing,
                    linkedField = linked,
                    concreteType = obj.optString("concreteType") ?: linked.concreteType,
                    modelResolvers = modelResolvers,
                )
            }
            "ClientEdgeToServerObject" -> {
                // Client edge to a server Node type (loop6 L6-1):
                // operation is require('./ClientEdgeQuery_....graphql'),
                // reduced by the extractor to the file name; generated
                // code resolves it to the generated query object.
                val backing = parseReaderRelayResolver(
                    obj.reqObject("backingField", "ClientEdgeToServerObject in $ctx"),
                    "$ctx > ClientEdgeToServerObject backingField",
                )
                val linkedObj = obj.reqObject("linkedField", "ClientEdgeToServerObject in $ctx")
                val linked = parseReaderSelection(linkedObj, "$ctx > ClientEdgeToServerObject")
                    as? ReaderSelection.LinkedField
                    ?: error(
                        "ClientEdgeToServerObject linkedField in $ctx must be a LinkedField, " +
                            "was '${linkedObj.optString("kind")}'",
                    )
                val operationRef = obj["operation"]?.takeUnless { it is JsonNull }
                val operationName = when (operationRef) {
                    is JsonPrimitive -> operationRef.content
                        .removeSuffix(".graphql")
                        .substringAfterLast('/')
                    is JsonObject -> operationRef.reqObject("params", "ClientEdgeToServerObject operation in $ctx")
                        .reqString("name", "ClientEdgeToServerObject operation params in $ctx")
                    null -> null
                    else -> error(
                        "ClientEdgeToServerObject operation in $ctx must be a require " +
                            "reference or inline Request, was $operationRef",
                    )
                }
                ReaderSelection.ClientEdgeToServerObject(
                    backingField = backing,
                    linkedField = linked,
                    operation = (operationRef as? JsonObject)?.let {
                        parseConcreteRequest(it)
                    },
                    operationName = operationName,
                )
            }
            "InlineDataFragmentSpread" -> ReaderSelection.InlineDataFragmentSpread(
                name = obj.reqString("name", "InlineDataFragmentSpread in $ctx"),
                selections = obj.optArray("selections").map {
                    parseReaderSelection(it, "$ctx > InlineDataFragmentSpread")
                },
                args = obj.optArray("args").map { parseReaderArg(it, ctx) },
                argumentDefinitions = obj.optArray("argumentDefinitions").map { a ->
                    val argName = a.reqString("name", "InlineDataFragmentSpread argument definition in $ctx")
                    when (val argKind = a.optString("kind")) {
                        "LocalArgument" -> ReaderArgumentDefinition.LocalArgument(
                            name = argName,
                            defaultValue = a["defaultValue"]?.toKotlinValue(),
                        )
                        "RootArgument" -> ReaderArgumentDefinition.RootArgument(name = argName)
                        else -> error(
                            "Unknown argument definition kind '$argKind' for '$argName' " +
                                "in InlineDataFragmentSpread in $ctx",
                        )
                    }
                },
            )
            "AliasedInlineFragmentSpread" -> error(
                "AliasedInlineFragmentSpread ('@alias(as: ...)') in $ctx is not supported: " +
                    "the runtime ReaderSelection AST has no aliased-spread kind, so the " +
                    "nullable fragment reference cannot be modeled; remove @alias (and the " +
                    "@include/@skip that requires it) or split the fragment",
            )
            "Condition" -> ReaderSelection.Condition(
                condition = obj.reqString("condition", "Condition in $ctx"),
                passingValue = obj["passingValue"]?.jsonPrimitive?.boolean
                    ?: error("Condition in $ctx is missing 'passingValue'"),
                selections = obj.optArray("selections").map {
                    parseReaderSelection(it, "$ctx > Condition")
                },
            )
            else -> error(
                "Unknown reader selection kind '$kind' in $ctx; refusing to silently drop it. " +
                    "Supported kinds: ScalarField, LinkedField, FragmentSpread, InlineFragment, " +
                    "Condition, RequiredField, CatchField, ClientExtension, RelayResolver, " +
                    "ClientEdgeToClientObject, ClientEdgeToServerObject, InlineDataFragmentSpread",
            )
        }
    }

    /**
     * Real relay-compiler fragment metadata (21.0.1):
     * ```
     * "metadata": {
     *   "connection": [{"count": "count", "cursor": "cursor",
     *                   "direction": "forward", "path": ["feed"]}],
     *   "refetch": {
     *     "connection": {"forward": {"count": "count", "cursor": "cursor"},
     *                    "backward": null, "path": ["feed"]},
     *     "fragmentPathInResult": [],
     *     "operation": require('./FeedPaginationQuery.graphql')
     *   }
     * }
     * ```
     * The extractor reduces the `require(...)` to the file name. The
     * `@connection(key:)` value itself is not in the metadata; it is
     * recovered from the reader selections, where the connection field is
     * emitted as a LinkedField named `__<key>_connection` aliased to the
     * last path segment.
     */
    private fun parseRefetchMetadata(
        metadata: JsonObject?,
        selections: List<ReaderSelection>,
    ): ParsedRefetchMetadata? {
        val refetch = metadata?.get("refetch")?.takeUnless { it is JsonNull }?.jsonObject ?: return null
        val opName = refetch.reqString("operation", "fragment refetch metadata").removeSuffix(".graphql")
        val connObj = refetch["connection"]?.takeUnless { it is JsonNull }?.jsonObject
        // metadata.connection is an array in real output; tolerate an object too.
        val connList = metadata["connection"]?.takeUnless { it is JsonNull }?.let { el ->
            when (el) {
                is JsonArray -> el.map { it.jsonObject }
                is JsonObject -> listOf(el)
                else -> emptyList()
            }
        }.orEmpty()
        val pagination = if (connObj != null || connList.isNotEmpty()) {
            val path = connObj?.get("path")?.jsonArray?.map { it.jsonPrimitive.content }
                ?: connList.firstOrNull()?.get("path")?.jsonArray?.map { it.jsonPrimitive.content }
                ?: emptyList()
            val forward = connObj?.get("forward")?.takeUnless { it is JsonNull }?.jsonObject
                ?: connList.firstOrNull { it.optString("direction") != "backward" }
            val backward = connObj?.get("backward")?.takeUnless { it is JsonNull }?.jsonObject
                ?: connList.firstOrNull { it.optString("direction") == "backward" }
            PaginationMetadata(
                connectionKey = connObj?.optString("key")
                    ?: findConnectionKey(selections, path.lastOrNull())
                    ?: path.joinToString("_"),
                countVariable = forward?.optString("count") ?: "count",
                cursorVariable = forward?.optString("cursor") ?: "cursor",
                backwardCountVariable = backward?.optString("count"),
                backwardCursorVariable = backward?.optString("cursor"),
                connectionPath = path,
            )
        } else {
            null
        }
        return ParsedRefetchMetadata(refetchQueryName = opName, pagination = pagination)
    }

    /** `__<key>_connection` reader LinkedField (alias = response key) -> `<key>`. */
    private fun findConnectionKey(selections: List<ReaderSelection>, alias: String?): String? {
        for (sel in selections) {
            when (sel) {
                is ReaderSelection.LinkedField -> {
                    if (sel.name.startsWith("__") && sel.name.endsWith("_connection") &&
                        (alias == null || sel.alias == alias || sel.responseKey == alias)
                    ) {
                        return sel.name.removePrefix("__").removeSuffix("_connection")
                    }
                    findConnectionKey(sel.selections, alias)?.let { return it }
                }
                is ReaderSelection.InlineFragment ->
                    findConnectionKey(sel.selections, alias)?.let { return it }
                is ReaderSelection.Condition ->
                    findConnectionKey(sel.selections, alias)?.let { return it }
                is ReaderSelection.ClientExtension ->
                    findConnectionKey(sel.selections, alias)?.let { return it }
                is ReaderSelection.RequiredField ->
                    findConnectionKey(listOf(sel.field), alias)?.let { return it }
                is ReaderSelection.CatchField ->
                    findConnectionKey(listOf(sel.field), alias)?.let { return it }
                else -> Unit
            }
        }
        return null
    }

    private fun parseReaderArg(obj: JsonObject, ctx: String): ReaderArgument {
        val name = obj.reqString("name", "argument in $ctx")
        return when (val kind = obj.optString("kind")) {
            "Variable" -> ReaderArgument.Variable(
                name = name,
                variableName = obj.reqString("variableName", "Variable argument '$name' in $ctx"),
            )
            "Literal" -> ReaderArgument.Literal(
                name = name,
                value = obj["value"]?.toKotlinValue(),
            )
            else -> error(
                "Unknown argument kind '$kind' for argument '$name' in $ctx " +
                    "(supported: Literal, Variable)",
            )
        }
    }

    private fun parseNormalizationOperation(obj: JsonObject, ctx: String): NormalizationOperation {
        obj.optString("kind")?.let {
            require(it == "Operation" || it == "SplitOperation") {
                "Expected Operation kind in $ctx but found '$it'"
            }
        }
        val name = obj.reqString("name", ctx)
        val argDefs = obj.optArray("argumentDefinitions").map { a ->
            val argName = a.reqString("name", "argument definition of operation '$name'")
            when (val argKind = a.optString("kind")) {
                "LocalArgument" -> NormalizationArgumentDefinition(
                    name = argName,
                    defaultValue = a["defaultValue"]?.toKotlinValue(),
                )
                else -> error(
                    "Unknown argument definition kind '$argKind' for '$argName' in operation '$name' " +
                        "(supported: LocalArgument)",
                )
            }
        }
        val selections = obj.optArray("selections").map {
            parseNormSelection(it, "operation '$name'")
        }
        return NormalizationOperation(
            name = name,
            argumentDefinitions = argDefs,
            selections = selections,
        )
    }

    private fun parseNormSelection(obj: JsonObject, ctx: String): NormalizationSelection {
        val kind = obj.optString("kind")
            ?: error("Normalization selection in $ctx is missing 'kind'")
        return when (kind) {
            "ScalarField" -> NormalizationSelection.ScalarField(
                name = obj.reqString("name", "ScalarField in $ctx"),
                alias = obj.optString("alias"),
                args = obj.optArray("args").map { parseNormArg(it, ctx) },
                storageKey = obj.optString("storageKey"),
            )
            "LinkedField" -> {
                val name = obj.reqString("name", "LinkedField in $ctx")
                NormalizationSelection.LinkedField(
                    name = name,
                    alias = obj.optString("alias"),
                    args = obj.optArray("args").map { parseNormArg(it, ctx) },
                    storageKey = obj.optString("storageKey"),
                    plural = obj.reqBoolean("plural", "LinkedField '$name' in $ctx"),
                    concreteType = obj.optString("concreteType"),
                    selections = obj.optArray("selections").map {
                        parseNormSelection(it, "$ctx > LinkedField '$name'")
                    },
                )
            }
            "LinkedHandle" -> NormalizationSelection.LinkedHandle(
                name = obj.reqString("name", "LinkedHandle in $ctx"),
                alias = obj.optString("alias"),
                args = obj.optArray("args").map { parseNormArg(it, ctx) },
                handle = obj.reqString("handle", "LinkedHandle in $ctx"),
                key = obj.reqString("key", "LinkedHandle in $ctx"),
                filters = obj["filters"]?.takeUnless { it is JsonNull }?.jsonArray
                    ?.map { it.jsonPrimitive.content },
                handleArgs = obj.optArray("handleArgs").map { parseNormArg(it, ctx) },
            )
            "InlineFragment" -> {
                val type = obj.reqString("type", "InlineFragment in $ctx")
                NormalizationSelection.InlineFragment(
                    type = type,
                    selections = obj.optArray("selections").map {
                        parseNormSelection(it, "$ctx > InlineFragment on '$type'")
                    },
                    abstractKey = obj.optString("abstractKey"),
                )
            }
            "TypeDiscriminator" -> NormalizationSelection.TypeDiscriminator(
                abstractKey = obj.reqString("abstractKey", "TypeDiscriminator in $ctx"),
            )
            "Condition" -> NormalizationSelection.Condition(
                condition = obj.reqString("condition", "Condition in $ctx"),
                passingValue = obj["passingValue"]?.jsonPrimitive?.boolean
                    ?: error("Condition in $ctx is missing 'passingValue'"),
                selections = obj.optArray("selections").map {
                    parseNormSelection(it, "$ctx > Condition")
                },
            )
            "ClientExtension" -> NormalizationSelection.ClientExtension(
                selections = obj.optArray("selections").map {
                    parseNormSelection(it, "$ctx > ClientExtension")
                },
            )
            "RelayResolver" -> parseNormRelayResolver(obj, ctx)
            "ClientEdgeToClientObject" -> {
                val backingObj = obj.reqObject("backingField", "ClientEdgeToClientObject in $ctx")
                val linkedObj = obj.reqObject("linkedField", "ClientEdgeToClientObject in $ctx")
                val linked = parseNormSelection(linkedObj, "$ctx > ClientEdgeToClientObject")
                    as? NormalizationSelection.LinkedField
                    ?: error(
                        "ClientEdgeToClientObject linkedField in $ctx must be a LinkedField, " +
                            "was '${linkedObj.optString("kind")}'",
                    )
                NormalizationSelection.ClientEdgeToClientObject(
                    backingField = parseNormRelayResolver(
                        backingObj, "$ctx > ClientEdgeToClientObject backingField",
                    ),
                    linkedField = linked,
                )
            }
            "ScalarHandle" -> NormalizationSelection.ScalarHandle(
                name = obj.reqString("name", "ScalarHandle in $ctx"),
                alias = obj.optString("alias"),
                args = obj.optArray("args").map { parseNormArg(it, ctx) },
                handle = obj.reqString("handle", "ScalarHandle in $ctx"),
                key = obj.reqString("key", "ScalarHandle in $ctx"),
                filters = obj["filters"]?.takeUnless { it is JsonNull }?.jsonArray
                    ?.map { it.jsonPrimitive.content },
                handleArgs = obj.optArray("handleArgs").map { parseNormArg(it, ctx) },
            )
            "Defer" -> NormalizationSelection.Defer(
                label = obj.optString("label") ?: "",
                selections = obj.optArray("selections").map {
                    parseNormSelection(it, "$ctx > Defer")
                },
            )
            "Stream" -> NormalizationSelection.Stream(
                label = obj.optString("label") ?: "",
                selections = obj.optArray("selections").map {
                    parseNormSelection(it, "$ctx > Stream")
                },
            )
            else -> error(
                "Unknown normalization selection kind '$kind' in $ctx; refusing to silently drop it. " +
                    "Supported kinds: ScalarField, LinkedField, LinkedHandle, ScalarHandle, " +
                    "InlineFragment, TypeDiscriminator, Condition, ClientExtension, RelayResolver, " +
                    "ClientEdgeToClientObject, Defer, Stream",
            )
        }
    }

    /**
     * Real compiler RelayResolver shape: fragment is a FragmentSpread
     * naming the root fragment (null for resolvers without fragment
     * dependencies, e.g. Query.savedFilter); resolverModule is
     * require('<module>').<export> — or, for fields/model resolvers on
     * client types, a resolverDataInjector(...) call — reduced by the
     * extractor to "<Module>.<export>". Hand-written artifacts may
     * inline a full Fragment instead. Client-edge backing fields to
     * `@weak` types additionally carry normalizationInfo.
     */
    private fun parseReaderRelayResolver(
        obj: JsonObject,
        ctx: String,
    ): ReaderSelection.RelayResolver {
        val fragObj = obj["fragment"]?.takeUnless { it is JsonNull }?.jsonObject
        val fragKind = fragObj?.optString("kind")
        val normalizationInfo = obj["normalizationInfo"]
            ?.takeUnless { it is JsonNull }
            ?.jsonObject
            ?.let { info ->
                ResolverNormalizationInfo(
                    kind = info.reqString("kind", "RelayResolver normalizationInfo in $ctx"),
                    concreteType = info.optString("concreteType"),
                    plural = info.reqBoolean("plural", "RelayResolver normalizationInfo in $ctx"),
                )
            }
        return ReaderSelection.RelayResolver(
            name = obj.reqString("name", "RelayResolver in $ctx"),
            alias = obj.optString("alias"),
            fragment = if (fragKind == "Fragment") {
                parseReaderFragment(fragObj, "RelayResolver fragment in $ctx")
            } else {
                null
            },
            fragmentName = when (fragKind) {
                "FragmentSpread" ->
                    fragObj.reqString("name", "RelayResolver fragment spread in $ctx")
                "Fragment", null -> null
                else -> error(
                    "Unknown RelayResolver fragment kind '$fragKind' in $ctx " +
                        "(supported: Fragment, FragmentSpread)",
                )
            },
            args = obj.optArray("args").map { parseReaderArg(it, ctx) },
            resolverModule = obj.optString("resolverModule"),
            path = obj.optString("path"),
            normalizationInfo = normalizationInfo,
        )
    }

    private fun parseNormRelayResolver(
        obj: JsonObject,
        ctx: String,
    ): NormalizationSelection.RelayResolver = NormalizationSelection.RelayResolver(
        name = obj.reqString("name", "RelayResolver in $ctx"),
        alias = obj.optString("alias"),
        args = obj.optArray("args").map { parseNormArg(it, ctx) },
        storageKey = obj.optString("storageKey"),
        fragment = obj["fragment"]?.takeUnless { it is JsonNull }?.jsonObject?.let { frag ->
            val type = frag.reqString("type", "RelayResolver fragment in $ctx")
            NormalizationSelection.InlineFragment(
                type = type,
                selections = frag.optArray("selections").map {
                    parseNormSelection(it, "$ctx > RelayResolver fragment")
                },
                abstractKey = frag.optString("abstractKey"),
            )
        },
        isOutputType = obj.reqBoolean("isOutputType", "RelayResolver in $ctx"),
    )

    private fun parseNormArg(obj: JsonObject, ctx: String): NormalizationArgument {
        val name = obj.reqString("name", "argument in $ctx")
        return when (val kind = obj.optString("kind")) {
            "Variable" -> NormalizationArgument.Variable(
                name = name,
                variableName = obj.reqString("variableName", "Variable argument '$name' in $ctx"),
            )
            "Literal" -> NormalizationArgument.Literal(
                name = name,
                value = obj["value"]?.toKotlinValue(),
            )
            else -> error(
                "Unknown argument kind '$kind' for argument '$name' in $ctx " +
                    "(supported: Literal, Variable)",
            )
        }
    }

    private fun JsonElement.toKotlinValue(): Any? = when (this) {
        is JsonNull -> null
        is JsonPrimitive -> {
            if (isString) content
            else booleanOrNull ?: intOrNull ?: longOrNull ?: doubleOrNull ?: content
        }
        is JsonArray -> map { it.toKotlinValue() }
        is JsonObject -> mapValues { (_, v) -> v.toKotlinValue() }
    }
}
