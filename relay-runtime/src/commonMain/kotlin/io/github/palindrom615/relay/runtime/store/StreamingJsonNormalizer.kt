package io.github.palindrom615.relay.runtime.store

import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.IncrementalCompleted
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.IncrementalPending
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.matchesInlineFragmentType

/**
 * Result of streaming normalization: the normalized records and handle
 * payloads (as in [RelayResponseNormalizer.NormalizationResult]) plus the
 * GraphQL response envelope fields, so `errors`/`incremental`/`hasNext`/
 * `extensions` are surfaced to the caller instead of being silently skipped
 * (loop4 L4-1). Envelope fields mirror
 * [io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec.decodeResponse] semantics:
 * incremental `data`/`items` are materialized as plain maps/lists.
 */
public data class StreamingNormalizationResult(
    val recordSource: RecordSource,
    val handlePayloads: List<HandleFieldPayload>,
    /** Top-level `errors`, or null when absent/null. */
    val errors: List<GraphQLError>? = null,
    /** Top-level `incremental` payloads, or null when absent/null. */
    val incremental: List<IncrementalPayload>? = null,
    /** Top-level `hasNext` (`@defer`/`@stream` continuation flag). */
    val hasNext: Boolean = false,
    /** Top-level `extensions` object, or null when absent/null/not an object. */
    val extensions: Map<String, Any?>? = null,
    /** True when the envelope carried a non-null `data` object that was normalized. */
    val hasData: Boolean = false,
    /** Top-level `pending` announcements (newer envelope, loop5 L5-6), or null when absent. */
    val pending: List<IncrementalPending>? = null,
    /** Top-level `completed` entries (newer envelope, loop5 L5-6), or null when absent. */
    val completed: List<IncrementalCompleted>? = null,
)

/**
 * Streaming JSON normalizer (loop3 L3-3, semantics aligned in loop4 L4-1)
 * that bypasses kotlinx.serialization's intermediate
 * `JsonObject`/`JsonArray`/`JsonPrimitive` tree and streams tokens directly
 * from a JSON string into [RecordSource] records.
 *
 * Semantically equivalent to [RelayResponseNormalizer] over the equivalent
 * decoded JSON tree, including: type-discriminator records
 * (`client:__type:<Type>`), Relay Resolver root-fragment dependencies,
 * client-extension fields never being written from server payloads, inline
 * fragments matched via `abstractKey` discriminator values, operation
 * `argumentDefinitions` defaults, linked/scalar handle payloads derived from
 * the payload value (never a stale record value; absent handle fields emit
 * no payload), and missing-field writes (scalar/linked fields absent from
 * the payload are written as null / empty list). JSON numbers normalize to
 * [Int] when they fit, otherwise [Double], matching the tree normalizer's
 * JSON scalar conversion. Handle payloads are emitted in payload encounter
 * order (the tree normalizer emits in selection order; the two coincide for
 * compiler-shaped operations and query-ordered server payloads).
 *
 * Strictness: malformed JSON is rejected with [IllegalArgumentException] —
 * invalid `true`/`false`/`null` literals, non-grammar numbers (leading
 * zeros, `+1`, `.5`, `1.`, `1e`), raw control characters in strings, invalid
 * or truncated `\u` escapes, trailing commas/garbage — including inside
 * unselected subtrees that are skipped. Container nesting deeper than
 * [FastJsonReader.MAX_DEPTH] is rejected instead of overflowing the stack.
 * Duplicate object keys are last-wins for field values, except a duplicate
 * top-level envelope `"data"` key, which is rejected. (Records normalized
 * from an earlier duplicate linked-field occurrence may remain orphaned in
 * the source, unlike the tree path where the JSON decoder dedupes first.)
 *
 * Instance reuse: [StreamingNormalizationResult.handlePayloads] is reset on
 * every call, so sequential reuse is safe. Instances are **not thread-safe**
 * (the shared [recordSource] and per-call handle list are mutated); use one
 * instance per thread or synchronize externally.
 */
public class StreamingJsonNormalizer(
    private val recordSource: RecordSource = RecordSource(),
    private val scalarCodecs: ScalarCodecRegistry? = null,
) {
    private val handlePayloads = mutableListOf<HandleFieldPayload>()

    public fun normalizeResponseJson(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        responseJson: String,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): StreamingNormalizationResult {
        handlePayloads.clear()
        val resolvedVariables = resolveVariables(operation, variables)
        val reader = FastJsonReader(responseJson)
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
                        throw IllegalArgumentException("Duplicate \"data\" key in GraphQL response envelope")
                    }
                    seenData = true
                    when (reader.peek()) {
                        '{' -> {
                            normalizeObject(
                                reader = reader,
                                selections = operation.selections,
                                variables = resolvedVariables,
                                fixedID = rootID,
                                fixedType = rootType,
                                concreteType = null,
                                parentID = null,
                                parentStorageKey = null,
                                index = null,
                            )
                            hasData = true
                        }
                        'n' -> reader.readNull()
                        else -> reader.skipValue()
                    }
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
        return StreamingNormalizationResult(
            recordSource = recordSource,
            handlePayloads = handlePayloads.toList(),
            errors = errors,
            incremental = incremental,
            hasNext = hasNext,
            extensions = extensions,
            hasData = hasData,
            pending = pending,
            completed = completed,
        )
    }

    public fun normalizeDataJson(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        dataJson: String,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): StreamingNormalizationResult {
        handlePayloads.clear()
        val resolvedVariables = resolveVariables(operation, variables)
        val reader = FastJsonReader(dataJson)
        reader.skipWhitespace()
        var hasData = false
        when (reader.peek()) {
            '{' -> {
                normalizeObject(
                    reader = reader,
                    selections = operation.selections,
                    variables = resolvedVariables,
                    fixedID = rootID,
                    fixedType = rootType,
                    concreteType = null,
                    parentID = null,
                    parentStorageKey = null,
                    index = null,
                )
                hasData = true
            }
            'n' -> reader.readNull()
            else -> throw IllegalArgumentException(
                "GraphQL \"data\" must be an object or null at ${reader.pos}",
            )
        }
        reader.expectEnd()
        return StreamingNormalizationResult(
            recordSource = recordSource,
            handlePayloads = handlePayloads.toList(),
            hasData = hasData,
        )
    }

    /** Identity/discriminator values peeked from an object's top level. */
    private class PeekedObject(
        val id: String?,
        val typename: String?,
        /** Present abstract-key values (key present even when value is null). */
        val abstractValues: Map<String, Any?>,
    )

    /**
     * Normalizes the JSON object at the reader position and returns its
     * record ID. The reader must be positioned at `{` (after whitespace).
     */
    private fun normalizeObject(
        reader: FastJsonReader,
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
        fixedID: DataID?,
        fixedType: String?,
        concreteType: String?,
        parentID: DataID?,
        parentStorageKey: String?,
        index: Int?,
    ): DataID {
        val peek = peekObject(reader, collectAbstractKeys(selections, variables))
        val dataID = fixedID
            ?: peek.id?.takeIf { it.isNotEmpty() }
            ?: generateClientID(parentID!!, parentStorageKey!!, index)
        // Payload __typename wins over the selection's concreteType, as in
        // RelayResponseNormalizer; an existing record whose typename
        // differs from the payload's is replaced below (loop8), except
        // the fixed root, which keeps its intrinsic type.
        val creationType = fixedType ?: peek.typename ?: concreteType ?: "Unknown"
        var record = recordSource.getForWrite(dataID) ?: Record(
            id = dataID,
            typename = creationType,
            fields = if (creationType.isNotEmpty() && creationType != "Unknown") {
                mutableMapOf("__typename" to RecordValue.ScalarValue(creationType))
            } else {
                mutableMapOf()
            },
        ).also { recordSource.set(dataID, it) }
        if (fixedID == null && peek.typename != null &&
            peek.typename.isNotEmpty() && peek.typename != "Unknown" &&
            peek.typename != record.typename
        ) {
            record = Record(dataID, peek.typename, record.fields)
            recordSource.set(dataID, record)
        }
        if (record.typename.isNotEmpty() && record.typename != "Unknown") {
            record.setScalar("__typename", record.typename)
        }

        val activeSelections = collectActiveSelections(selections, variables, record, peek)
        val byResponseKey = LinkedHashMap<String, MutableList<NormalizationSelection>>()
        for (sel in activeSelections) {
            val responseKey = when (sel) {
                is NormalizationSelection.ScalarField -> sel.responseKey
                is NormalizationSelection.LinkedField -> sel.responseKey
                is NormalizationSelection.ScalarHandle -> sel.responseKey
                is NormalizationSelection.LinkedHandle -> sel.responseKey
                else -> continue
            }
            byResponseKey.getOrPut(responseKey) { ArrayList(1) }.add(sel)
        }

        val seenResponseKeys = HashSet<String>()
        reader.readObjectEntries { key ->
            val matched = byResponseKey[key]
            if (matched == null) {
                reader.skipValue()
            } else {
                // Duplicate JSON key: last value wins (as in tree
                // decoding), but handle payloads from the earlier
                // occurrence must not also run — handlers would fire
                // twice for one field (loop8). Snapshot the payload
                // list so this occurrence's payloads can supersede
                // identical earlier ones below.
                val payloadsBefore = if (key in seenResponseKeys) {
                    handlePayloads.toList()
                } else {
                    null
                }
                seenResponseKeys.add(key)
                if (matched.size == 1) {
                    applySelection(reader, matched[0], record, variables)
                } else {
                    // Multiple selections share the response key (e.g. the
                    // compiler's LinkedField + LinkedHandle pair): capture
                    // the raw slice and replay it for each selection.
                    val valueStart = reader.pos
                    reader.skipValue()
                    val valueEnd = reader.pos
                    applySelectionGroup(reader, matched, record, variables, valueStart, valueEnd)
                }
                if (payloadsBefore != null) {
                    val newPayloads = handlePayloads.drop(payloadsBefore.size)
                    for (payload in newPayloads) {
                        val earlier = handlePayloads.indexOfFirst {
                            it !== payload &&
                                it.dataID == payload.dataID &&
                                it.fieldKey == payload.fieldKey &&
                                it.handleKey == payload.handleKey &&
                                it.handle == payload.handle
                        }
                        if (earlier >= 0) handlePayloads.removeAt(earlier)
                    }
                }
            }
        }

        // Absent-field semantics, aligned with RelayResponseNormalizer
        // (loop8): fields absent from a partial/@defer payload are not
        // written, so cached values survive and check() reports them
        // missing; explicit null (handled in applySelection) clears.
        return dataID
    }

    private fun applySelectionGroup(
        reader: FastJsonReader,
        matched: List<NormalizationSelection>,
        record: Record,
        variables: Map<String, Any?>,
        valueStart: Int,
        valueEnd: Int,
    ) {
        // LinkedHandles sharing the key with a LinkedField take their
        // fieldValue from the record ID that field normalized out of this
        // payload slice, regardless of selection order in the AST.
        val siblingLinkedField = matched.filterIsInstance<NormalizationSelection.LinkedField>().firstOrNull()
        val deferredHandles = mutableListOf<NormalizationSelection.LinkedHandle>()
        for (sel in matched) {
            if (sel is NormalizationSelection.LinkedHandle && siblingLinkedField != null) {
                deferredHandles.add(sel)
            } else {
                val subReader = FastJsonReader(reader.input, valueStart, valueEnd, reader.depth)
                applySelection(subReader, sel, record, variables)
            }
        }
        if (deferredHandles.isNotEmpty() && siblingLinkedField != null) {
            val siblingStorageKey = resolveStorageKey(
                siblingLinkedField.name,
                siblingLinkedField.storageKey,
                siblingLinkedField.args,
                variables,
            )
            val fieldValue = if (siblingLinkedField.plural) {
                record.getLinkedRecordIds(siblingStorageKey)
            } else {
                record.getLinkedRecordId(siblingStorageKey)
            }
            for (handle in deferredHandles) {
                emitLinkedHandle(record, handle, variables, fieldValue)
            }
        }
    }

    private fun applySelection(
        reader: FastJsonReader,
        selection: NormalizationSelection,
        record: Record,
        variables: Map<String, Any?>,
    ) {
        when (selection) {
            is NormalizationSelection.ScalarField -> {
                writeScalarField(record, selection, reader.readAnyValue(), variables)
            }
            is NormalizationSelection.LinkedField -> {
                val storageKey = resolveStorageKey(selection.name, selection.storageKey, selection.args, variables)
                when {
                    reader.peek() == 'n' -> {
                        reader.readNull()
                        if (selection.plural) {
                            // Explicit null plural reads back as null,
                            // not an empty list (relay-runtime).
                            record.setScalar(storageKey, null)
                        } else {
                            record.setLinkedRecordId(storageKey, null)
                        }
                    }
                    selection.plural && reader.peek() == '[' -> {
                        val ids = mutableListOf<DataID?>()
                        var index = 0
                        reader.readArrayItems {
                            if (reader.peek() == '{') {
                                ids.add(
                                    normalizeObject(
                                        reader = reader,
                                        selections = selection.selections,
                                        variables = variables,
                                        fixedID = null,
                                        fixedType = null,
                                        concreteType = selection.concreteType,
                                        parentID = record.id,
                                        parentStorageKey = storageKey,
                                        index = index,
                                    ),
                                )
                            } else {
                                // Null or non-object item, as in the tree
                                // normalizer's childList mapping.
                                reader.skipValue()
                                ids.add(null)
                            }
                            index++
                        }
                        record.setLinkedRecordIds(storageKey, ids)
                    }
                    selection.plural -> {
                        // Non-array plural value: tree normalizer writes [].
                        reader.skipValue()
                        record.setLinkedRecordIds(storageKey, emptyList())
                    }
                    reader.peek() == '{' -> {
                        val childID = normalizeObject(
                            reader = reader,
                            selections = selection.selections,
                            variables = variables,
                            fixedID = null,
                            fixedType = null,
                            concreteType = selection.concreteType,
                            parentID = record.id,
                            parentStorageKey = storageKey,
                            index = null,
                        )
                        record.setLinkedRecordId(storageKey, childID)
                    }
                    else -> {
                        // Non-object singular value: tree normalizer writes null.
                        reader.skipValue()
                        record.setLinkedRecordId(storageKey, null)
                    }
                }
                record.clearFieldError(storageKey)
            }
            is NormalizationSelection.ScalarHandle -> {
                val args = resolveArgs(selection.args, variables)
                val fieldKey = StorageKey.format(selection.name, args)
                val value = reader.readAnyValue()
                record.setScalar(fieldKey, value)
                val filterArgs = selection.filters?.associateWith { args[it] }
                val handleKey = StorageKey.formatHandle(
                    selection.key.ifEmpty { selection.name },
                    selection.handle,
                    filterArgs,
                )
                handlePayloads.add(
                    HandleFieldPayload(
                        dataID = record.id,
                        fieldKey = fieldKey,
                        handleKey = handleKey,
                        handle = selection.handle,
                        args = args + resolveArgs(selection.handleArgs, variables),
                        filters = selection.filters,
                        fieldValue = value,
                    ),
                )
            }
            is NormalizationSelection.LinkedHandle -> {
                // Derive the field value from the payload itself, never
                // from a possibly stale record field: explicit null (or a
                // non-object) yields null; an object yields its `id`, or
                // the client ID the sibling LinkedField would generate.
                val args = resolveArgs(selection.args, variables)
                val fieldKey = StorageKey.format(selection.name, args)
                val fieldValue: DataID? = when (reader.peek()) {
                    '{' -> {
                        val payloadID = peekObject(reader, emptySet()).id
                        reader.skipValue()
                        payloadID?.takeIf { it.isNotEmpty() }
                            ?: generateClientID(record.id, fieldKey)
                    }
                    else -> {
                        reader.skipValue()
                        null
                    }
                }
                emitLinkedHandle(record, selection, variables, fieldValue)
            }
            else -> reader.skipValue()
        }
    }

    private fun emitLinkedHandle(
        record: Record,
        selection: NormalizationSelection.LinkedHandle,
        variables: Map<String, Any?>,
        fieldValue: Any?,
    ) {
        val args = resolveArgs(selection.args, variables)
        val fieldKey = StorageKey.format(selection.name, args)
        // A plural sibling field already wrote the ID list under its
        // storage key; do not clobber it with a singular link.
        if (fieldValue !is List<*>) {
            record.setLinkedRecordId(fieldKey, fieldValue as? DataID)
        }
        val filterArgs = selection.filters?.associateWith { args[it] }
        val handleKey = StorageKey.formatHandle(selection.key, selection.handle, filterArgs)
        handlePayloads.add(
            HandleFieldPayload(
                dataID = record.id,
                fieldKey = fieldKey,
                handleKey = handleKey,
                handle = selection.handle,
                args = args + resolveArgs(selection.handleArgs, variables),
                filters = selection.filters,
                fieldValue = fieldValue,
            ),
        )
    }

    private fun writeScalarField(
        record: Record,
        selection: NormalizationSelection.ScalarField,
        rawValue: Any?,
        variables: Map<String, Any?>,
    ) {
        val storageKey = resolveStorageKey(selection.name, selection.storageKey, selection.args, variables)
        if (selection.name == "__typename" && rawValue == null) {
            record.setScalar(storageKey, record.typename)
        } else {
            // Mirrors RelayResponseNormalizer, including decoding null and
            // falling back to the raw value when a codec returns null.
            val codec = scalarCodecs?.codecFor(selection.concreteType)
            record.setScalar(storageKey, codec?.decode(rawValue) ?: rawValue)
        }
        record.clearFieldError(storageKey)
    }

    /**
     * Flattens wrapper selections exactly as [RelayResponseNormalizer]
     * traverses them, performing type-discriminator record writes in
     * traversal order. Returns the leaf selections to match against payload
     * keys.
     */
    private fun collectActiveSelections(
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
        record: Record,
        peek: PeekedObject,
    ): List<NormalizationSelection> {
        val result = ArrayList<NormalizationSelection>(selections.size)
        fun collect(sels: List<NormalizationSelection>) {
            for (sel in sels) {
                when (sel) {
                    is NormalizationSelection.Condition -> {
                        val condVal = variables[sel.condition] as? Boolean ?: false
                        if (condVal == sel.passingValue) collect(sel.selections)
                    }
                    is NormalizationSelection.InlineFragment -> {
                        val typename = peek.typename ?: record.typename
                        if (sel.abstractKey != null) {
                            writeTypeRecord(
                                typename,
                                sel.abstractKey,
                                peek.abstractValues.containsKey(sel.abstractKey),
                            )
                        }
                        if (matchesInlineFragmentType(
                                type = sel.type,
                                typename = typename,
                                abstractKey = sel.abstractKey,
                                abstractKeyValue = sel.abstractKey?.let {
                                    peek.abstractValues[it] ?: record.getScalar(it)
                                },
                                possibleTypes = sel.possibleTypes,
                            )
                        ) {
                            collect(sel.selections)
                        }
                    }
                    is NormalizationSelection.TypeDiscriminator -> {
                        writeTypeRecord(
                            record.typename,
                            sel.abstractKey,
                            peek.abstractValues.containsKey(sel.abstractKey),
                        )
                    }
                    is NormalizationSelection.ClientExtension -> {
                        // Client-only: never normalized from a server payload.
                    }
                    is NormalizationSelection.RelayResolver -> {
                        // Normalize the root fragment's dependencies; the
                        // resolver field itself is computed at read time.
                        sel.fragment?.let { collect(it.selections) }
                    }
                    is NormalizationSelection.ClientEdgeToClientObject -> {
                        // Client edge (loop6 L6-1): backing root
                        // fragment only; linked sub-selections are
                        // client-only.
                        sel.backingField.fragment?.let { collect(it.selections) }
                    }
                    is NormalizationSelection.Defer -> collect(sel.selections)
                    is NormalizationSelection.Stream -> collect(sel.selections)
                    else -> result.add(sel)
                }
            }
        }
        collect(selections)
        return result
    }

    /** Abstract keys whose payload presence/value selection matching needs. */
    private fun collectAbstractKeys(
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
    ): Set<String> {
        val keys = LinkedHashSet<String>()
        fun collect(sels: List<NormalizationSelection>) {
            for (sel in sels) {
                when (sel) {
                    is NormalizationSelection.Condition -> {
                        val condVal = variables[sel.condition] as? Boolean ?: false
                        if (condVal == sel.passingValue) collect(sel.selections)
                    }
                    is NormalizationSelection.InlineFragment -> {
                        sel.abstractKey?.let { keys.add(it) }
                        collect(sel.selections)
                    }
                    is NormalizationSelection.TypeDiscriminator -> keys.add(sel.abstractKey)
                    is NormalizationSelection.ClientExtension -> Unit
                    is NormalizationSelection.RelayResolver -> sel.fragment?.let { collect(it.selections) }
                    is NormalizationSelection.ClientEdgeToClientObject ->
                        sel.backingField.fragment?.let { collect(it.selections) }
                    is NormalizationSelection.Defer -> collect(sel.selections)
                    is NormalizationSelection.Stream -> collect(sel.selections)
                    else -> Unit
                }
            }
        }
        collect(selections)
        return keys
    }

    private fun writeTypeRecord(typename: String, abstractKey: String, implementsInterface: Boolean) {
        if (typename.isEmpty() || typename == "Unknown") return
        val typeID = "client:__type:$typename"
        val typeRecord = recordSource.getForWrite(typeID) ?: Record(
            typeID,
            "__TypeSchema",
            mutableMapOf("__typename" to RecordValue.ScalarValue("__TypeSchema")),
        ).also { recordSource.set(typeID, it) }
        typeRecord.setScalar(abstractKey, implementsInterface)
    }

    /**
     * Scans the top level of the object at the reader position for `id`,
     * `__typename`, and [abstractKeys], restoring the reader position.
     * Escaped keys (e.g. `"i\u0064"`) are recognized; duplicate keys are
     * last-wins, matching JSON tree decoding.
     */
    private fun peekObject(reader: FastJsonReader, abstractKeys: Set<String>): PeekedObject {
        val savedPos = reader.pos
        var foundId: String? = null
        var foundType: String? = null
        val abstractValues = LinkedHashMap<String, Any?>()
        try {
            reader.readObjectEntries { key ->
                when {
                    key == "id" -> foundId = if (reader.peek() == '"') reader.readString() else {
                        reader.skipValue()
                        null
                    }
                    key == "__typename" -> foundType = if (reader.peek() == '"') reader.readString() else {
                        reader.skipValue()
                        null
                    }
                    key in abstractKeys -> abstractValues[key] = reader.readAnyValue()
                    else -> reader.skipValue()
                }
            }
        } finally {
            reader.pos = savedPos
        }
        return PeekedObject(foundId, foundType, abstractValues)
    }

    private fun resolveVariables(
        operation: NormalizationOperation,
        provided: Map<String, Any?>,
    ): Map<String, Any?> {
        // Same argumentDefinitions-default filling as RelayResponseNormalizer.
        val missingDefaults = operation.argumentDefinitions.filter {
            it.defaultValue != null && !provided.containsKey(it.name)
        }
        if (missingDefaults.isEmpty()) return provided
        val resolved = provided.toMutableMap()
        for (def in missingDefaults) {
            resolved[def.name] = def.defaultValue
        }
        return resolved
    }

    private fun resolveStorageKey(
        name: String,
        precomputed: String?,
        args: List<NormalizationArgument>,
        variables: Map<String, Any?>,
    ): String = precomputed ?: StorageKey.format(name, resolveArgs(args, variables))

    private fun resolveArgs(
        args: List<NormalizationArgument>,
        variables: Map<String, Any?>,
    ): Map<String, Any?> {
        if (args.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, Any?>(args.size)
        for (arg in args) {
            when (arg) {
                is NormalizationArgument.Literal -> map[arg.name] = arg.value
                is NormalizationArgument.Variable -> map[arg.name] = variables[arg.variableName]
            }
        }
        return map
    }
}

/**
 * Reads a GraphQL `errors` array (or null) at the reader position.
 * Shared by [StreamingJsonNormalizer] and the raw-envelope scan in
 * `GraphQLJsonCodec` (loop4 L4-2) so both paths surface identical errors.
 */
internal fun readGraphQLErrors(reader: FastJsonReader): List<GraphQLError>? {
    if (reader.peek() == 'n') {
        reader.readNull()
        return null
    }
    if (reader.peek() != '[') {
        throw IllegalArgumentException("GraphQL \"errors\" must be an array or null at ${reader.pos}")
    }
    val errors = mutableListOf<GraphQLError>()
    reader.readArrayItems {
        if (reader.peek() != '{') {
            throw IllegalArgumentException("GraphQL error entry must be an object at ${reader.pos}")
        }
        var message = "Unknown GraphQL error"
        var path: List<Any>? = null
        var extensions: Map<String, Any?>? = null
        reader.readObjectEntries { key ->
            when (key) {
                "message" -> {
                    val value = reader.readAnyValue()
                    message = when (value) {
                        is String -> value
                        is Number, is Boolean -> value.toString()
                        else -> "Unknown GraphQL error"
                    }
                }
                "path" -> path = if (reader.peek() == '[') {
                    val segments = mutableListOf<Any>()
                    reader.readArrayItems {
                        reader.readAnyValue()?.let { segments.add(it) }
                    }
                    segments
                } else {
                    reader.skipValue()
                    null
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
        errors.add(GraphQLError(message = message, path = path, extensions = extensions))
    }
    return errors
}

/**
 * Reads a GraphQL `incremental` array (or null) at the reader position,
 * materializing each entry's `data`/`items` as plain maps/lists.
 * Both envelope generations are accepted (loop5 L5-6): the advertised
 * `deferSpec=20220824` entries (`label`/`path`/`data`|`items`) and the
 * newer pending/completed entries (`id`/`subPath`/`data`|`items`, with
 * `path` also tolerated). Streamed scalar items are kept verbatim in
 * `itemValues` (the map-typed `items` projects them to null).
 * Shared by [StreamingJsonNormalizer] and `GraphQLJsonCodec` (loop4 L4-2).
 */
internal fun readIncrementalPayloads(reader: FastJsonReader): List<IncrementalPayload>? {
    if (reader.peek() == 'n') {
        reader.readNull()
        return null
    }
    if (reader.peek() != '[') {
        throw IllegalArgumentException("GraphQL \"incremental\" must be an array or null at ${reader.pos}")
    }
    val payloads = mutableListOf<IncrementalPayload>()
    reader.readArrayItems {
        if (reader.peek() != '{') {
            throw IllegalArgumentException("Incremental payload entry must be an object at ${reader.pos}")
        }
        var label: String? = null
        var id: String? = null
        var path: List<Any> = emptyList()
        var subPath: List<Any>? = null
        var data: Map<String, Any?>? = null
        var itemValues: List<Any?>? = null
        var errors: List<GraphQLError>? = null
        reader.readObjectEntries { key ->
            when (key) {
                "label" -> label = readIncrementalString(reader)
                "id" -> id = readIncrementalString(reader)
                "path" -> path = readIncrementalPath(reader) ?: emptyList()
                "subPath" -> subPath = readIncrementalPath(reader)
                "data" -> data = if (reader.peek() == '{') {
                    @Suppress("UNCHECKED_CAST")
                    reader.readAnyValue() as Map<String, Any?>
                } else {
                    reader.skipValue()
                    null
                }
                "items" -> itemValues = if (reader.peek() == '[') {
                    val list = mutableListOf<Any?>()
                    reader.readArrayItems {
                        list.add(reader.readAnyValue())
                    }
                    list
                } else {
                    reader.skipValue()
                    null
                }
                "errors" -> errors = readGraphQLErrors(reader)
                else -> reader.skipValue()
            }
        }
        payloads.add(
            IncrementalPayload(
                label = label,
                path = path,
                data = data,
                errors = errors,
                id = id,
                subPath = subPath,
                itemValues = itemValues,
            ),
        )
    }
    return payloads
}

/** Reads a `pending` array (newer envelope) at the reader position, or null. */
internal fun readIncrementalPending(reader: FastJsonReader): List<IncrementalPending>? {
    if (reader.peek() == 'n') {
        reader.readNull()
        return null
    }
    if (reader.peek() != '[') {
        throw IllegalArgumentException("GraphQL \"pending\" must be an array or null at ${reader.pos}")
    }
    val pending = mutableListOf<IncrementalPending>()
    reader.readArrayItems {
        if (reader.peek() != '{') {
            throw IllegalArgumentException("Pending entry must be an object at ${reader.pos}")
        }
        var id: String? = null
        var path: List<Any> = emptyList()
        var label: String? = null
        reader.readObjectEntries { key ->
            when (key) {
                "id" -> id = readIncrementalString(reader)
                "path" -> path = readIncrementalPath(reader) ?: emptyList()
                "label" -> label = readIncrementalString(reader)
                else -> reader.skipValue()
            }
        }
        // Entries without an id cannot be referenced by later chunks.
        id?.let { pending.add(IncrementalPending(id = it, path = path, label = label)) }
    }
    return pending
}

/** Reads a `completed` array (newer envelope) at the reader position, or null. */
internal fun readIncrementalCompleted(reader: FastJsonReader): List<IncrementalCompleted>? {
    if (reader.peek() == 'n') {
        reader.readNull()
        return null
    }
    if (reader.peek() != '[') {
        throw IllegalArgumentException("GraphQL \"completed\" must be an array or null at ${reader.pos}")
    }
    val completed = mutableListOf<IncrementalCompleted>()
    reader.readArrayItems {
        if (reader.peek() != '{') {
            throw IllegalArgumentException("Completed entry must be an object at ${reader.pos}")
        }
        var id: String? = null
        var errors: List<GraphQLError>? = null
        reader.readObjectEntries { key ->
            when (key) {
                "id" -> id = readIncrementalString(reader)
                "errors" -> errors = readGraphQLErrors(reader)
                else -> reader.skipValue()
            }
        }
        id?.let { completed.add(IncrementalCompleted(id = it, errors = errors)) }
    }
    return completed
}

/** String-or-number envelope scalar (ids are strings in the spec; some servers send numbers). */
private fun readIncrementalString(reader: FastJsonReader): String? {
    val value = reader.readAnyValue()
    return when (value) {
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> null
    }
}

/** Path array of string/number segments, or null when not an array. */
private fun readIncrementalPath(reader: FastJsonReader): List<Any>? =
    if (reader.peek() == '[') {
        val segments = mutableListOf<Any>()
        reader.readArrayItems {
            reader.readAnyValue()?.let { segments.add(it) }
        }
        segments
    } else {
        reader.skipValue()
        null
    }

/**
 * Rejects JSON text nested deeper than [FastJsonReader.MAX_DEPTH]
 * before a recursive tree parser sees it (loop8): the streaming
 * reader is depth-limited, but the kotlinx tree fallback
 * (`parseToJsonElement`) and snapshot restore recurse per container,
 * so a deeply nested payload could overflow the stack there instead
 * of failing cleanly. Single pass, string/escape aware; grammar
 * validation remains the real parser's job.
 */
internal fun checkJsonNestingDepth(
    jsonText: String,
    maxDepth: Int = FastJsonReader.MAX_DEPTH,
) {
    var depth = 0
    var inString = false
    var escaped = false
    for (ch in jsonText) {
        if (inString) {
            when {
                escaped -> escaped = false
                ch == '\\' -> escaped = true
                ch == '"' -> inString = false
            }
        } else {
            when (ch) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    if (depth > maxDepth) {
                        throw IllegalArgumentException(
                            "JSON nesting exceeds maximum depth $maxDepth",
                        )
                    }
                }
                '}', ']' -> depth--
            }
        }
    }
}

/**
 * Minimal pull-style JSON reader over a [String] with strict grammar
 * validation (loop4 L4-1): exact `true`/`false`/`null` literals, strict
 * number grammar, no raw control characters or invalid escapes in strings,
 * and a container nesting limit of [MAX_DEPTH]. All malformed input fails
 * with [IllegalArgumentException] carrying the input position.
 */
internal class FastJsonReader(
    val input: String,
    var pos: Int = 0,
    private val end: Int = input.length,
    initialDepth: Int = 0,
) {
    var depth: Int = initialDepth
        private set

    inline fun <T> nested(block: () -> T): T {
        depth++
        if (depth > MAX_DEPTH) {
            depth--
            throw IllegalArgumentException(
                "JSON nesting exceeds maximum depth $MAX_DEPTH at $pos",
            )
        }
        try {
            return block()
        } finally {
            depth--
        }
    }

    fun skipWhitespace() {
        while (pos < end) {
            when (input[pos]) {
                ' ', '\t', '\r', '\n' -> pos++
                else -> return
            }
        }
    }

    fun peek(): Char {
        if (pos >= end) throw IllegalArgumentException("Unexpected end of JSON at $pos")
        return input[pos]
    }

    fun expect(expected: Char) {
        if (pos >= end || input[pos] != expected) {
            throw IllegalArgumentException(
                "Expected '$expected' at $pos, got '${if (pos < end) input[pos] else "EOF"}'",
            )
        }
        pos++
    }

    /** Rejects trailing non-whitespace after a complete top-level value. */
    fun expectEnd() {
        skipWhitespace()
        if (pos < end) {
            throw IllegalArgumentException("Trailing characters after JSON value at $pos")
        }
    }

    /**
     * Reads a JSON object, invoking [onEntry] with each decoded key and the
     * reader positioned at the entry value (whitespace skipped). The
     * callback must consume exactly the value.
     */
    inline fun readObjectEntries(onEntry: (String) -> Unit) {
        nested {
            expect('{')
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return@nested
            }
            while (true) {
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                onEntry(key)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                    }
                    '}' -> {
                        pos++
                        return@nested
                    }
                    else -> throw IllegalArgumentException(
                        "Expected ',' or '}' at $pos, got '${input[pos]}'",
                    )
                }
            }
        }
    }

    /** Reads a JSON array; [onItem] must consume exactly one item value. */
    inline fun readArrayItems(onItem: () -> Unit) {
        nested {
            expect('[')
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return@nested
            }
            while (true) {
                onItem()
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                    }
                    ']' -> {
                        pos++
                        return@nested
                    }
                    else -> throw IllegalArgumentException(
                        "Expected ',' or ']' at $pos, got '${input[pos]}'",
                    )
                }
            }
        }
    }

    fun readString(): String {
        expect('"')
        val start = pos
        while (pos < end) {
            val c = input[pos]
            when {
                c == '"' -> {
                    val s = input.substring(start, pos)
                    pos++
                    return s
                }
                c == '\\' -> return readEscapedString(start)
                c < ' ' -> throw IllegalArgumentException(
                    "Raw control character in string at $pos",
                )
                else -> pos++
            }
        }
        throw IllegalArgumentException("Unterminated string starting at $start")
    }

    private fun readEscapedString(start: Int): String {
        val sb = StringBuilder(pos - start + 16)
        sb.append(input, start, pos)
        while (pos < end) {
            val c = input[pos++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> sb.append(readEscape())
                c < ' ' -> throw IllegalArgumentException(
                    "Raw control character in string at ${pos - 1}",
                )
                else -> sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated escaped string")
    }

    /** Reads one escape sequence after the backslash and returns its char. */
    private fun readEscape(): Char {
        if (pos >= end) throw IllegalArgumentException("Unterminated escape at $pos")
        return when (val esc = input[pos++]) {
            '"', '\\', '/' -> esc
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> readUnicodeEscape()
            else -> throw IllegalArgumentException("Invalid escape '\\$esc' at ${pos - 1}")
        }
    }

    private fun readUnicodeEscape(): Char {
        if (pos + 4 > end) {
            throw IllegalArgumentException("Truncated \\u escape at ${pos - 2}")
        }
        var code = 0
        for (i in 0 until 4) {
            val digit = input[pos + i].digitToIntOrNull(16)
                ?: throw IllegalArgumentException(
                    "Invalid hex digit in \\u escape at ${pos + i}",
                )
            code = code * 16 + digit
        }
        pos += 4
        return code.toChar()
    }

    fun skipString() {
        expect('"')
        while (pos < end) {
            val c = input[pos++]
            when {
                c == '"' -> return
                c == '\\' -> readEscape()
                c < ' ' -> throw IllegalArgumentException(
                    "Raw control character in string at ${pos - 1}",
                )
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    fun readLiteral(literal: String) {
        if (pos + literal.length > end || !input.startsWith(literal, pos)) {
            throw IllegalArgumentException("Invalid literal at $pos, expected '$literal'")
        }
        pos += literal.length
    }

    fun readNull(): Any? {
        readLiteral("null")
        return null
    }

    fun readBoolean(): Boolean = when (peek()) {
        't' -> {
            readLiteral("true")
            true
        }
        'f' -> {
            readLiteral("false")
            false
        }
        else -> throw IllegalArgumentException("Expected boolean at $pos")
    }

    fun readAnyValue(): Any? {
        skipWhitespace()
        return when (peek()) {
            '"' -> readString()
            '{' -> readMap()
            '[' -> readList()
            't', 'f' -> readBoolean()
            'n' -> readNull()
            else -> readNumber()
        }
    }

    private fun readMap(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        readObjectEntries { key -> map[key] = readAnyValue() }
        return map
    }

    private fun readList(): List<Any?> {
        val list = ArrayList<Any?>()
        readArrayItems { list.add(readAnyValue()) }
        return list
    }

    /**
     * Strict JSON number grammar: `-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?`.
     * Conversion matches the tree normalizer's JSON scalar conversion
     * (`intOrNull ?: doubleOrNull`): integers and fraction-less exponent
     * forms with an integral value normalize to [Int] when they fit
     * (e.g. `1e2` -> 100), everything else to [Double] (e.g. `3.0`,
     * `3000000000`).
     */
    fun readNumber(): Number {
        val start = pos
        if (pos < end && input[pos] == '-') pos++
        if (pos >= end) throw IllegalArgumentException("Invalid number at $start")
        when (input[pos]) {
            '0' -> pos++
            in '1'..'9' -> {
                pos++
                while (pos < end && input[pos] in '0'..'9') pos++
            }
            else -> throw IllegalArgumentException("Invalid number at $start")
        }
        var hasFraction = false
        var hasExponent = false
        if (pos < end && input[pos] == '.') {
            hasFraction = true
            pos++
            if (pos >= end || input[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number fraction at $start")
            }
            while (pos < end && input[pos] in '0'..'9') pos++
        }
        if (pos < end && (input[pos] == 'e' || input[pos] == 'E')) {
            hasExponent = true
            pos++
            if (pos < end && (input[pos] == '+' || input[pos] == '-')) pos++
            if (pos >= end || input[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number exponent at $start")
            }
            while (pos < end && input[pos] in '0'..'9') pos++
        }
        val numStr = input.substring(start, pos)
        return when {
            hasFraction -> numStr.toDouble()
            hasExponent -> {
                val doubleValue = numStr.toDouble()
                if (doubleValue.isFinite() &&
                    doubleValue % 1.0 == 0.0 &&
                    doubleValue >= Int.MIN_VALUE.toDouble() &&
                    doubleValue <= Int.MAX_VALUE.toDouble()
                ) {
                    doubleValue.toInt()
                } else {
                    doubleValue
                }
            }
            else -> numStr.toIntOrNull() ?: numStr.toDouble()
        }
    }

    fun skipValue() {
        skipWhitespace()
        when (peek()) {
            '"' -> skipString()
            '{' -> readObjectEntries { skipValue() }
            '[' -> readArrayItems { skipValue() }
            't' -> readLiteral("true")
            'f' -> readLiteral("false")
            'n' -> readLiteral("null")
            else -> readNumber()
        }
    }

    companion object {
        /** Maximum JSON container nesting depth accepted by the reader. */
        const val MAX_DEPTH: Int = 512
    }
}
