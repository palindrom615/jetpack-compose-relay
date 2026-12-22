@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.runtime.query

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

/**
 * `@refetchable` fragment metadata from a fragment artifact's
 * `metadata.refetch` (plus `@connection` pagination metadata when the
 * refetch is a pagination refetch). [refetchQueryName] names the
 * generated refetch query artifact; generated code resolves it to that
 * query object.
 */
public data class ParsedRefetchMetadata(
    val refetchQueryName: String,
    val pagination: PaginationMetadata? = null,
)

/**
 * A parsed fragment artifact: the reader [fragment] plus the artifact
 * metadata [RelayArtifactJson.parseFragment] drops (`@refetchable` /
 * `@connection` metadata, `@plural`, `@inline` flags).
 */
public data class ParsedFragmentArtifact(
    val fragment: ReaderFragment,
    val refetchMetadata: ParsedRefetchMetadata? = null,
    val isPlural: Boolean = false,
    val isInline: Boolean = false,
)

/**
 * Parses Relay compiler artifact `nodeJson` into runtime AST models
 * ([ConcreteRequest] / [ReaderFragment] / [NormalizationOperation]).
 *
 * `nodeJson` is the strict-JSON rendering of the same reader /
 * normalization AST the JS artifact embeds as an object literal,
 * emitted by the Relay fork compiler's Kotlin artifacts
 * (`public val nodeJson: String` on each generated artifact object).
 * Generated code calls [parseRequest] / [parseFragment] (plus
 * [parseFragmentArtifact] for `@refetchable` fragments,
 * [parseSplitOperation], [parseUpdatableQuery], and
 * [parsePreloadableParameters] for the corresponding artifact kinds).
 * The compiler adapter delegates here after reducing JS/TS artifacts
 * to the same JSON shape, so both paths produce identical ASTs.
 *
 * JS-only primitives appear in `nodeJson` as explicit marker objects
 * (relay-codegen JSON printer) and are mapped to the same values the
 * adapter produced from JS `require(...)` reductions:
 * - `{"__graphqlModule": "<definition name>"}` — artifact references
 *   (`metadata.refetch.operation`, client-edge `operation`): the
 *   definition name (JS: `require('./X.graphql')` reduced to
 *   `"X.graphql"`, then stripped).
 * - `{"__jsModule": "<path>", "importName": "<export>"}` — resolver
 *   modules: `"<ModuleBasename>.<export>"` with directory and JS/TS
 *   extension stripped (JS: `require('../src/Client').greeting`
 *   reduced to `"Client.greeting"`), the registry key resolvers are
 *   registered under. Also an external persisted-query `params.id`,
 *   mapped to its import name.
 * - `{"__relayResolverModel": {..., "resolverFn": <__jsModule>}}` —
 *   client-type field/model resolvers: reduced to the wrapped
 *   resolver module (JS: `resolverDataInjector(require(...),
 *   require('../src/Edges').displayName, ...)` reduced likewise). A
 *   `{"__propertyAccessor": ...}` resolverFn has no Kotlin module to
 *   register and fails fast.
 * - `{"__dynamicImport": ...}`, `{"__propertyAccessor": ...}`, and
 *   `{"__variable": ...}` have no runtime equivalent (dynamic module
 *   imports, property-lookup resolvers, JS variable references);
 *   encountering one where a value is modeled fails fast instead of
 *   guessing. Marker objects in positions the runtime does not model
 *   at all (e.g. `serverObjectOperations`, normalization
 *   `normalizationNode`, `resolverReference`, `providedVariables`)
 *   are ignored with the rest of those unmodeled fields, matching the
 *   adapter parser's behavior on the JS shapes.
 *
 * Fork-enriched keys beyond the JS artifact shape are read when
 * present: scalar-field `concreteType`, inline-fragment
 * `possibleTypes`, and field-level `throwOnFieldError`.
 *
 * Unknown selection/argument kinds fail fast with the artifact context
 * instead of being silently dropped: a dropped selection would
 * otherwise surface much later as missing data or a handler that never
 * fires. Reader `Defer`/`Stream` wrappers are the one transparent
 * case: they only mark incremental delivery (the normalization AST
 * keeps them), so their selections are spliced into the parent reader
 * selection list, matching relay-runtime's reader.
 */
public object RelayArtifactJson {
    private val json = Json { ignoreUnknownKeys = true }

    /** Parses a `kind: "Request"` artifact (query/mutation/subscription). */
    public fun parseRequest(nodeJson: String): ConcreteRequest {
        val root = parseRoot(nodeJson, "Request")
        return parseConcreteRequest(root)
    }

    /** Parses a `kind: "Fragment"` artifact, dropping artifact metadata. */
    public fun parseFragment(nodeJson: String): ReaderFragment =
        parseFragmentArtifact(nodeJson).fragment

    /**
     * Parses a `kind: "Fragment"` artifact including `@refetchable` /
     * `@connection` metadata and the `@plural` / `@inline` flags.
     */
    public fun parseFragmentArtifact(nodeJson: String): ParsedFragmentArtifact {
        val root = parseRoot(nodeJson, "Fragment")
        val meta = root["metadata"]?.takeUnless { it is JsonNull }?.jsonObject
        val fragment = parseReaderFragment(root, "fragment artifact")
        return ParsedFragmentArtifact(
            fragment = fragment,
            refetchMetadata = parseRefetchMetadata(meta, fragment.selections),
            isPlural = meta?.optBoolean("plural", "fragment metadata") ?: false,
            isInline = meta?.optBoolean("inline", "fragment metadata") ?: false,
        )
    }

    /** Parses a `kind: "SplitOperation"` artifact (normalization AST only). */
    public fun parseSplitOperation(nodeJson: String): NormalizationOperation {
        val root = parseRoot(nodeJson, "SplitOperation")
        return parseNormalizationOperation(root, "split operation artifact")
    }

    /**
     * Parses a `kind: "UpdatableQuery"` artifact to its reader fragment
     * (the artifact is `{kind, fragment}`; there is no normalization
     * operation or request params).
     */
    public fun parseUpdatableQuery(nodeJson: String): ReaderFragment {
        val root = parseRoot(nodeJson, "UpdatableQuery")
        return parseReaderFragment(
            root.reqObject("fragment", "UpdatableQuery artifact"),
            "fragment of UpdatableQuery artifact",
        )
    }

    /**
     * Parses a `kind: "PreloadableConcreteRequest"` artifact to its
     * request parameters (the artifact is `{kind, params}`; the full
     * request is loaded by name/id at preload time).
     */
    public fun parsePreloadableParameters(nodeJson: String): RequestParameters {
        val root = parseRoot(nodeJson, "PreloadableConcreteRequest")
        return parseRequestParameters(
            root.reqObject("params", "PreloadableConcreteRequest artifact"),
        )
    }

    private fun parseRoot(nodeJson: String, expectedKind: String): JsonObject {
        val root = json.parseToJsonElement(nodeJson.trim()).jsonObject
        val kind = root.optString("kind")
            ?: error("Relay artifact missing 'kind' field (expected '$expectedKind')")
        if (kind != expectedKind) {
            val hint = if (kind == "InlineDataFragment") {
                ": '@inline' fragment artifacts carry no selections (they live on the " +
                    "InlineDataFragmentSpreads that spread it), so there is no standalone " +
                    "reader fragment to parse"
            } else {
                ""
            }
            error("Expected Relay artifact kind '$expectedKind' but found '$kind'$hint")
        }
        return root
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

    /** Marker keys the fork JSON printer emits for JS-only primitives. */
    private val markerKeys = setOf(
        "__graphqlModule", "__jsModule", "__dynamicImport",
        "__propertyAccessor", "__variable", "__relayResolverModel",
    )

    private fun JsonObject.markerKey(): String? = keys.firstOrNull { it in markerKeys }

    /**
     * Artifact reference: `{"__graphqlModule": "<definition name>"}`
     * (fork nodeJson) or the adapter-reduced JS require file name
     * (`"X.graphql"`). Returns the definition name either way.
     */
    private fun parseArtifactReference(element: JsonElement, ctx: String): String = when (element) {
        is JsonPrimitive -> {
            if (!element.isString) error("Relay artifact reference in $ctx must be a string, was $element")
            element.content.removeSuffix(".graphql").substringAfterLast('/')
        }
        is JsonObject -> element.optString("__graphqlModule")
            ?: error(
                "Relay artifact reference in $ctx must be a __graphqlModule marker, was $element",
            )
        else -> error("Relay artifact reference in $ctx must be a string or __graphqlModule marker, was $element")
    }

    /** `{"__jsModule": "<path>", "importName": "<export>"}` -> import name. */
    private fun JsonObject.jsModuleImportName(ctx: String): String {
        if (optString("__jsModule") == null) {
            error("Expected __jsModule marker in $ctx, was $this")
        }
        return reqString("importName", "__jsModule marker in $ctx")
    }

    /**
     * `{"__jsModule": "<path>", "importName": "<export>"}` ->
     * `"<ModuleBasename>.<export>"`, the resolver registry key. The
     * directory and JS/TS extension are stripped to match the
     * adapter's reduction of `require('../src/Client').greeting` to
     * `"Client.greeting"` (the fork path keeps the source extension,
     * e.g. `../src/FixturesClientEdges.js`).
     */
    private fun JsonObject.jsModuleResolverName(ctx: String): String {
        val path = optString("__jsModule")
            ?: error("Expected __jsModule marker in $ctx, was $this")
        val importName = reqString("importName", "__jsModule marker in $ctx")
        var base = path.substringAfterLast('/')
        for (extension in listOf(".js", ".jsx", ".ts", ".tsx", ".mjs", ".cjs", ".mts", ".cts")) {
            if (base.endsWith(extension)) {
                base = base.removeSuffix(extension)
                break
            }
        }
        return "$base.$importName"
    }

    /**
     * RelayResolver `resolverModule`: a plain string (hand-written /
     * adapter-reduced JS artifacts), a `__jsModule` marker, or a
     * `__relayResolverModel` marker wrapping the resolver function
     * (client-type field/model resolvers; JS `resolverDataInjector(...)`
     * reduced to the wrapped module). A `__propertyAccessor`
     * resolverFn is a property lookup on the model instance with no
     * Kotlin module to register — fail fast.
     */
    private fun parseResolverModule(obj: JsonObject, ctx: String): String? {
        val element = obj["resolverModule"]?.takeUnless { it is JsonNull } ?: return null
        return when (element) {
            is JsonPrimitive -> obj.optString("resolverModule")
            is JsonObject -> when {
                element.containsKey("__jsModule") ->
                    element.jsModuleResolverName("resolverModule in $ctx")
                element.containsKey("__relayResolverModel") -> {
                    val model = element.reqObject("__relayResolverModel", "resolverModule in $ctx")
                    val resolverFn = model["resolverFn"]?.takeUnless { it is JsonNull }
                        ?: error("__relayResolverModel in $ctx is missing 'resolverFn'")
                    val resolverFnObj = resolverFn as? JsonObject
                        ?: error("__relayResolverModel resolverFn in $ctx must be a marker object, was $resolverFn")
                    when {
                        resolverFnObj.containsKey("__jsModule") ->
                            resolverFnObj.jsModuleResolverName("resolverModule in $ctx")
                        resolverFnObj.containsKey("__propertyAccessor") -> error(
                            "RelayResolver in $ctx uses a __propertyAccessor resolver " +
                                "('${resolverFnObj.optString("__propertyAccessor")}'): property-lookup " +
                                "resolvers have no Kotlin module to register in " +
                                "RelayResolverRegistry; declare the resolver as a module function instead",
                        )
                        else -> error(
                            "Unsupported __relayResolverModel resolverFn marker in $ctx: $resolverFn",
                        )
                    }
                }
                else -> error("Unsupported resolverModule marker in $ctx: $element")
            }
            else -> error("resolverModule in $ctx must be a string or marker object, was $element")
        }
    }

    /** Fork-enriched `possibleTypes: ["User", ...]` on inline fragments. */
    private fun JsonObject.optPossibleTypes(ctx: String): Set<String> {
        val element = this["possibleTypes"]?.takeUnless { it is JsonNull } ?: return emptySet()
        val array = element as? JsonArray
            ?: error("Relay artifact possibleTypes in $ctx must be an array, was $element")
        return array.map {
            val primitive = it as? JsonPrimitive
            if (primitive == null || !primitive.isString) {
                error("Relay artifact possibleTypes in $ctx must contain strings, was $it")
            }
            primitive.content
        }.toSet()
    }

    private fun parseConcreteRequest(obj: JsonObject): ConcreteRequest {
        val params = parseRequestParameters(obj.reqObject("params", "Request"))
        val name = params.name
        val operation = parseNormalizationOperation(obj.reqObject("operation", "Request '$name'"), "operation of Request '$name'")
        val fragment = parseReaderFragment(obj.reqObject("fragment", "Request '$name'"), "fragment of Request '$name'")
        return ConcreteRequest(params = params, operation = operation, fragment = fragment)
    }

    private fun parseRequestParameters(paramsObj: JsonObject): RequestParameters {
        val kindStr = paramsObj.reqString("operationKind", "Request params")
        val opKind = when (kindStr.lowercase()) {
            "query" -> OperationKind.QUERY
            "mutation" -> OperationKind.MUTATION
            "subscription" -> OperationKind.SUBSCRIPTION
            else -> error("Unknown operationKind: '$kindStr' in Request params")
        }
        val name = paramsObj.reqString("name", "Request params")
        val text = paramsObj.optString("text")
        return RequestParameters(
            name = name,
            operationKind = opKind,
            id = parseParamsId(paramsObj, name),
            text = text,
            cacheID = paramsObj.optString("cacheID"),
            metadata = parseRequestMetadata(paramsObj, name, opKind, text),
        )
    }

    /**
     * `params.id`: a persisted-query id string, or — for external
     * persisted ids — a `{"__jsModule": "<module>", "importName": ...}`
     * marker naming the JS module that holds the id. The id itself is
     * not in the artifact; map to the import name, matching the
     * adapter's reduction of the JS `require('<module>')` form.
     */
    private fun parseParamsId(paramsObj: JsonObject, name: String): String? {
        val element = paramsObj["id"]?.takeUnless { it is JsonNull } ?: return null
        return when (element) {
            is JsonPrimitive -> paramsObj.optString("id")
            is JsonObject -> element.jsModuleImportName("params.id of Request '$name'")
            else -> error("Request '$name' params.id must be a string or __jsModule marker, was $element")
        }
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
        val selections = parseReaderSelections(obj, "fragment '$name'")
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

    /**
     * Reader selection list. `Defer`/`Stream` wrappers (incremental
     * delivery markers; the normalization AST keeps them) are spliced
     * transparently, matching relay-runtime's reader, which reads
     * through them — data not yet delivered reads as missing.
     */
    private fun parseReaderSelections(obj: JsonObject, ctx: String): List<ReaderSelection> =
        obj.optArray("selections").flatMap { selection ->
            when (selection.optString("kind")) {
                "Defer", "Stream" -> parseReaderSelections(
                    selection, "$ctx > ${selection.optString("kind")}",
                )
                else -> listOf(parseReaderSelection(selection, ctx))
            }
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
                // Fork-enriched keys, absent in JS artifacts.
                concreteType = obj.optString("concreteType"),
                throwOnFieldError = obj.optBoolean("throwOnFieldError", "ScalarField in $ctx") ?: false,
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
                    selections = parseReaderSelections(obj, "$ctx > LinkedField '$name'"),
                    throwOnFieldError = obj.optBoolean(
                        "throwOnFieldError", "LinkedField '$name' in $ctx",
                    ) ?: false,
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
                    selections = parseReaderSelections(obj, "$ctx > InlineFragment on '$type'"),
                    abstractKey = obj.optString("abstractKey"),
                    possibleTypes = obj.optPossibleTypes("InlineFragment on '$type' in $ctx"),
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
                selections = parseReaderSelections(obj, "$ctx > ClientExtension"),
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
                // operation is a {"__graphqlModule": "ClientEdgeQuery_..."}
                // marker in fork nodeJson (JS: require('./ClientEdgeQuery_....graphql')
                // reduced by the extractor to the file name); generated
                // code resolves the name to the generated query object.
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
                val inlineOperation = (operationRef as? JsonObject)
                    ?.takeUnless { it.containsKey("__graphqlModule") }
                val operationName = when {
                    operationRef == null -> null
                    inlineOperation != null -> inlineOperation
                        .reqObject("params", "ClientEdgeToServerObject operation in $ctx")
                        .reqString("name", "ClientEdgeToServerObject operation params in $ctx")
                    else -> parseArtifactReference(
                        operationRef, "ClientEdgeToServerObject operation in $ctx",
                    )
                }
                ReaderSelection.ClientEdgeToServerObject(
                    backingField = backing,
                    linkedField = linked,
                    operation = inlineOperation?.let { parseConcreteRequest(it) },
                    operationName = operationName,
                )
            }
            "InlineDataFragmentSpread" -> ReaderSelection.InlineDataFragmentSpread(
                name = obj.reqString("name", "InlineDataFragmentSpread in $ctx"),
                selections = parseReaderSelections(obj, "$ctx > InlineDataFragmentSpread"),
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
                selections = parseReaderSelections(obj, "$ctx > Condition"),
            )
            // Single-selection position (RequiredField/CatchField field,
            // client-edge linkedField): a Defer/Stream wrapper is only
            // transparent when it wraps exactly one selection.
            "Defer", "Stream" -> parseReaderSelections(obj, "$ctx > $kind").singleOrNull()
                ?: error(
                    "$kind wrapper in $ctx does not wrap exactly one reader selection; " +
                        "the runtime AST has no reader $kind kind",
                )
            else -> error(
                "Unknown reader selection kind '$kind' in $ctx; refusing to silently drop it. " +
                    "Supported kinds: ScalarField, LinkedField, FragmentSpread, InlineFragment, " +
                    "Condition, RequiredField, CatchField, ClientExtension, RelayResolver, " +
                    "ClientEdgeToClientObject, ClientEdgeToServerObject, InlineDataFragmentSpread, " +
                    "Defer, Stream",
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
     * Fork nodeJson carries `operation` as a `__graphqlModule` marker;
     * the JS extractor reduces the `require(...)` to the file name. The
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
        val operationElement = refetch["operation"]?.takeUnless { it is JsonNull }
            ?: error("Relay artifact fragment refetch metadata is missing required field 'operation'")
        val opName = parseArtifactReference(operationElement, "fragment refetch metadata")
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
                // Fork-enriched key, absent in JS artifacts.
                concreteType = obj.optString("concreteType"),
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
                    possibleTypes = obj.optPossibleTypes("InlineFragment on '$type' in $ctx"),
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
     * dependencies, e.g. Query.savedFilter); resolverModule is a
     * `__jsModule` marker — or, for fields/model resolvers on client
     * types, a `__relayResolverModel` marker (JS:
     * require('<module>').<export> / resolverDataInjector(...)) —
     * reduced to "<Module>.<export>" by [parseResolverModule].
     * Hand-written artifacts may inline a full Fragment instead.
     * Client-edge backing fields to `@weak` types additionally carry
     * normalizationInfo (its `normalizationNode` __graphqlModule
     * marker, when present, is unmodeled and ignored).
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
            resolverModule = parseResolverModule(obj, ctx),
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

    /**
     * Literal/default argument values. A marker object here
     * (`__variable`, `__jsModule`, ...) is a JS-only primitive with no
     * literal value — fail fast instead of materializing it as a map.
     */
    private fun JsonElement.toKotlinValue(): Any? = when (this) {
        is JsonNull -> null
        is JsonPrimitive -> {
            if (isString) content
            else booleanOrNull ?: intOrNull ?: longOrNull ?: doubleOrNull ?: content
        }
        is JsonArray -> map { it.toKotlinValue() }
        is JsonObject -> {
            markerKey()?.let { marker ->
                error(
                    "Relay artifact literal value contains unsupported marker '$marker': " +
                        "JS-only primitives have no literal argument value ($this)",
                )
            }
            mapValues { (_, v) -> v.toKotlinValue() }
        }
    }
}
