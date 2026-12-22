package io.github.palindrom615.relay.runtime.store

import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.matchesInlineFragmentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Mutable proxy over a [Record] for imperative store updaters and handlers.
 */
public class RecordProxy(
    private val source: RecordSource,
    private val record: Record,
) {
    public val dataID: DataID get() = record.id
    public val typename: String get() = record.typename

    public fun getValue(name: String, args: Map<String, Any?>? = null): Any? =
        record.getScalar(StorageKey.format(name, args))

    public fun setValue(value: Any?, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setScalar(StorageKey.format(name, args), value)
        return this
    }

    public fun getLinkedRecord(name: String, args: Map<String, Any?>? = null): RecordProxy? {
        val id = record.getLinkedRecordId(StorageKey.format(name, args)) ?: return null
        val target = source.getForWrite(id) ?: return null
        return RecordProxy(source, target)
    }

    public fun setLinkedRecord(linkedRecord: RecordProxy?, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setLinkedRecordId(StorageKey.format(name, args), linkedRecord?.dataID)
        return this
    }

    /**
     * Weak linked record (loop2 L2-5): readable while the target exists,
     * but GC does not retain the target through this field. Mirrors
     * relay-runtime weak models / client edges.
     */
    public fun setWeakLinkedRecord(linkedRecord: RecordProxy?, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setWeakLinkedRecordId(StorageKey.format(name, args), linkedRecord?.dataID)
        return this
    }

    public fun getWeakLinkedRecord(name: String, args: Map<String, Any?>? = null): RecordProxy? {
        val id = record.getWeakLinkedRecordId(StorageKey.format(name, args)) ?: return null
        val target = source.getForWrite(id) ?: return null
        return RecordProxy(source, target)
    }

    /** Plural weak linked records (loop6 L6-1); see [setWeakLinkedRecord]. */
    public fun setWeakLinkedRecords(records: List<RecordProxy?>, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setWeakLinkedRecordIds(StorageKey.format(name, args), records.map { it?.dataID })
        return this
    }

    public fun getWeakLinkedRecords(name: String, args: Map<String, Any?>? = null): List<RecordProxy?>? {
        val ids = record.getWeakLinkedRecordIds(StorageKey.format(name, args)) ?: return null
        return ids.map { id -> id?.let { source.getForWrite(it)?.let { r -> RecordProxy(source, r) } } }
    }

    public fun getLinkedRecords(name: String, args: Map<String, Any?>? = null): List<RecordProxy?>? {
        val ids = record.getLinkedRecordIds(StorageKey.format(name, args)) ?: return null
        return ids.map { id -> id?.let { source.getForWrite(it)?.let { r -> RecordProxy(source, r) } } }
    }

    public fun setLinkedRecords(records: List<RecordProxy?>, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setLinkedRecordIds(StorageKey.format(name, args), records.map { it?.dataID })
        return this
    }

    /**
     * Raw linked record IDs without resolving/copying the target records
     * (parity item 26): pagination merge works at ID level instead of
     * materializing a [RecordProxy] (and copy-on-write copy) per edge.
     */
    public fun getLinkedRecordIds(name: String, args: Map<String, Any?>? = null): List<DataID?>? =
        record.getLinkedRecordIds(StorageKey.format(name, args))

    /** Sets linked records by raw ID; see [getLinkedRecordIds]. */
    public fun setLinkedRecordIds(ids: List<DataID?>, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setLinkedRecordIds(StorageKey.format(name, args), ids)
        return this
    }

    /**
     * Linked record ID of another record, read without copy-on-write:
     * the target record is not copied into an overlay delta. Returns null
     * when the record or field is absent.
     */
    public fun childLinkedRecordId(recordID: DataID, name: String, args: Map<String, Any?>? = null): DataID? =
        source.get(recordID)?.getLinkedRecordId(StorageKey.format(name, args))

    /** Scalar value of another record, read without copy-on-write. */
    public fun childScalar(recordID: DataID, name: String, args: Map<String, Any?>? = null): Any? =
        source.get(recordID)?.getScalar(StorageKey.format(name, args))

    /** Raw linked record ID without resolving it (the target may be deleted). */
    public fun getLinkedRecordId(name: String, args: Map<String, Any?>? = null): DataID? =
        record.getLinkedRecordId(StorageKey.format(name, args))

    public fun getLinkedRecordByStorageKey(storageKey: String): RecordProxy? {
        val id = record.getLinkedRecordId(storageKey) ?: return null
        val target = source.getForWrite(id) ?: return null
        return RecordProxy(source, target)
    }

    public fun setLinkedRecordByStorageKey(linkedRecord: RecordProxy?, storageKey: String): RecordProxy {
        record.setLinkedRecordId(storageKey, linkedRecord?.dataID)
        return this
    }

    public fun copyFieldsFrom(other: RecordProxy) {
        val otherRecord = source.get(other.dataID) ?: return
        // Deep-copy field values (loop8): a shallow putAll aliased the
        // source record's scalar containers and linked-record lists, so
        // mutating the clone (e.g. a client connection's edges) mutated
        // the server record it was cloned from.
        for ((key, value) in otherRecord.fields) {
            record.fields[key] = when (value) {
                is RecordValue.ScalarValue ->
                    RecordValue.ScalarValue(deepCopyScalarValue(value.value))
                is RecordValue.LinkedRecordRef -> value
                is RecordValue.LinkedRecordListRef ->
                    RecordValue.LinkedRecordListRef(value.dataIds.toList())
                is RecordValue.WeakLinkedRecordRef -> value
                is RecordValue.WeakLinkedRecordListRef ->
                    RecordValue.WeakLinkedRecordListRef(value.dataIds.toList())
            }
        }
    }

    /** Marks this record stale; see [Availability.STALE]. Data is retained. */
    public fun invalidateRecord() {
        record.setScalar(INVALIDATED_AT_KEY, true)
    }
}

/**
 * Mutable proxy over a [RecordSource] for Relay updaters and [Handler]s.
 */
public class RecordSourceProxy(
    public val source: RecordSource,
    private val invalidateStore: (() -> Unit)? = null,
) {
    /**
     * Marks the whole store stale, mirroring relay-runtime's
     * `store.invalidateStore()` inside an updater. Only wired for proxies
     * handed to `commitUpdate`/mutation updaters; a no-op on detached
     * proxies (e.g. handler-only construction in tests).
     */
    public fun invalidateStore() {
        invalidateStore?.invoke()
    }

    public fun get(dataID: DataID): RecordProxy? =
        source.getForWrite(dataID)?.let { RecordProxy(source, it) }

    public fun getRoot(): RecordProxy {
        val root = source.getForWrite(ROOT_ID) ?: Record(ROOT_ID, ROOT_TYPE).also { source.set(ROOT_ID, it) }
        return RecordProxy(source, root)
    }

    public fun create(dataID: DataID, typename: String): RecordProxy {
        val record = Record(
            dataID,
            typename,
            mutableMapOf("__typename" to RecordValue.ScalarValue(typename)),
        )
        source.set(dataID, record)
        return RecordProxy(source, record)
    }

    public fun delete(dataID: DataID) {
        source.delete(dataID)
    }
}

public data class HandleFieldPayload(
    val dataID: DataID,
    val fieldKey: String,
    val handleKey: String,
    val handle: String,
    val args: Map<String, Any?>,
    val filters: List<String>?,
    /**
     * The handle field's own value as delivered by the payload (scalar value
     * for [NormalizationSelection.ScalarHandle], payload-derived linked
     * record ID for [NormalizationSelection.LinkedHandle] — never a stale
     * value left on the record by an earlier response).
     * Handlers should prefer this over re-reading the record: the record may
     * have been deleted by an earlier handler for the same field (e.g.
     * `@deleteRecord` running before `@deleteEdge` on the same `id`).
     */
    val fieldValue: Any? = null,
)

public interface Handler {
    public fun update(store: RecordSourceProxy, payload: HandleFieldPayload)
}

public fun interface HandlerProvider {
    public fun getHandler(handleName: String): Handler?
}

/**
 * Normalizes a raw GraphQL JSON payload into a flat [RecordSource] keyed by [DataID],
 * collecting any [HandleFieldPayload]s (e.g. `@connection`) to be processed by handlers.
 */
public class RelayResponseNormalizer(
    private val recordSource: RecordSource = RecordSource(),
    private val scalarCodecs: ScalarCodecRegistry? = null,
) {
    private val handlePayloads = mutableListOf<HandleFieldPayload>()

    public data class NormalizationResult(
        val recordSource: RecordSource,
        val handlePayloads: List<HandleFieldPayload>,
    )

    public fun normalize(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        data: Map<String, Any?>,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): NormalizationResult =
        normalizeNode(operation, variables, MapPayloadNode(data), rootID, rootType)

    /**
     * Normalizes a raw JSON payload directly from its [JsonObject]
     * (parity item 25): no intermediate `Map` tree is built; only leaf
     * scalar values (and custom-scalar subtrees) are converted.
     */
    public fun normalize(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        data: JsonObject,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): NormalizationResult =
        normalizeNode(operation, variables, JsonPayloadNode(data), rootID, rootType)

    private fun normalizeNode(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        data: PayloadNode,
        rootID: DataID,
        rootType: String,
    ): NormalizationResult {
        // Reset per call so instance reuse never re-emits earlier payloads
        // (loop4 L4-1, matching StreamingJsonNormalizer).
        handlePayloads.clear()
        val resolvedVariables = resolveVariables(operation, variables)
        val rootRecord = recordSource.getForWrite(rootID) ?: Record(rootID, rootType).also {
            recordSource.set(rootID, it)
        }
        traverseSelections(operation.selections, rootRecord, data, resolvedVariables)
        return NormalizationResult(recordSource, handlePayloads.toList())
    }

    private fun traverseSelections(
        selections: List<NormalizationSelection>,
        record: Record,
        data: PayloadNode,
        variables: Map<String, Any?>,
    ) {
        // __typename is intrinsic to the record (relay-runtime stores it on
        // every record): a payload that did not select it (e.g. a mutation
        // returning a node a query fragment reads __typename on) must not
        // leave it missing/null.
        if (record.typename.isNotEmpty() && record.typename != "Unknown") {
            record.setScalar("__typename", record.typename)
        }
        for (selection in selections) {
            when (selection) {
                is NormalizationSelection.ScalarField -> {
                    // Absent field (partial/@defer initial payload): do
                    // not write (loop8, matching relay-runtime). Writing
                    // null wiped previously cached values and made
                    // check() report the field present, blocking refetch.
                    // __typename is intrinsic and already written above.
                    if (!data.has(selection.responseKey)) continue
                    val value = data.scalar(selection.responseKey)
                    val storageKey = selection.storageKey
                        ?: StorageKey.format(selection.name, resolveArgs(selection.args, variables))
                    if (selection.name == "__typename" && value == null) {
                        record.setScalar(storageKey, record.typename)
                    } else {
                        // Typed custom scalar decode (loop2 L2-5).
                        val codec = scalarCodecs?.codecFor(selection.concreteType)
                        record.setScalar(storageKey, codec?.decode(value) ?: value)
                    }
                    // Republishing a field clears any stale __errors entry
                    // for it; applyFieldErrors adds errors for this response.
                    record.clearFieldError(storageKey)
                }

                is NormalizationSelection.LinkedField -> {
                    // Absent linked field: leave any cached link intact
                    // (see ScalarField above); explicit null below still
                    // clears it.
                    if (!data.has(selection.responseKey)) continue
                    // Storage-key shortcut (parity item 25): when the
                    // compiler precomputed the key, argument resolution
                    // (map build + format) is skipped entirely.
                    val storageKey = selection.storageKey
                        ?: StorageKey.format(selection.name, resolveArgs(selection.args, variables))

                    if (selection.plural) {
                        val list = data.childList(selection.responseKey)
                        if (list == null) {
                            if (data.scalar(selection.responseKey) == null) {
                                // Explicit null plural reads back as null,
                                // not as an empty list (relay-runtime).
                                record.setScalar(storageKey, null)
                            } else {
                                // Malformed non-list plural value.
                                record.setLinkedRecordIds(storageKey, emptyList())
                            }
                        } else {
                            val ids = list.mapIndexed { index, item ->
                                if (item == null) {
                                    null
                                } else {
                                    val childId = resolveDataID(item, record.id, storageKey, index)
                                    val childType = (item.scalar("__typename") as? String) ?: selection.concreteType ?: "Unknown"
                                    val childRecord = getOrCreateRecord(childId, childType)
                                    traverseSelections(selection.selections, childRecord, item, variables)
                                    childId
                                }
                            }
                            record.setLinkedRecordIds(storageKey, ids)
                        }
                    } else {
                        val item = data.child(selection.responseKey)
                        if (item == null) {
                            record.setLinkedRecordId(storageKey, null)
                        } else {
                            val childId = resolveDataID(item, record.id, storageKey)
                            val childType = (item.scalar("__typename") as? String) ?: selection.concreteType ?: "Unknown"
                            val childRecord = getOrCreateRecord(childId, childType)
                            traverseSelections(selection.selections, childRecord, item, variables)
                            record.setLinkedRecordId(storageKey, childId)
                        }
                    }
                    record.clearFieldError(storageKey)
                }

                is NormalizationSelection.LinkedHandle -> {
                    // The field value is derived from the payload itself
                    // (loop4 L4-1, matching StreamingJsonNormalizer), never
                    // read back from the record: that could be a stale value
                    // from an earlier response when the payload is null, the
                    // handle precedes its LinkedField, or there is no sibling
                    // LinkedField at all. A field absent from the payload
                    // (partial/deferred data) emits no payload, like
                    // ScalarHandle.
                    if (data.has(selection.responseKey)) {
                        val args = resolveArgs(selection.args, variables)
                        val fieldKey = StorageKey.format(selection.name, args)
                        val fieldValue: Any? = if (data.childList(selection.responseKey) != null) {
                            // Plural payload: the sibling LinkedField owns the
                            // ID list; do not clobber it with a singular link.
                            record.getLinkedRecordIds(fieldKey)
                        } else {
                            val item = data.child(selection.responseKey)
                            val linkedId = item?.let { resolveDataID(it, record.id, fieldKey) }
                            record.setLinkedRecordId(fieldKey, linkedId)
                            linkedId
                        }
                        val filterArgs = selection.filters?.associateWith { args[it] }
                        val handleKey = StorageKey.formatHandle(selection.key, selection.handle, filterArgs)
                        handlePayloads.add(
                            HandleFieldPayload(
                                dataID = record.id,
                                fieldKey = fieldKey,
                                handleKey = handleKey,
                                handle = selection.handle,
                                // Directive arguments (handleArgs, e.g. connections)
                                // are what handlers read; field args remain visible.
                                args = args + resolveArgs(selection.handleArgs, variables),
                                filters = selection.filters,
                                fieldValue = fieldValue,
                            ),
                        )
                    }
                }

                is NormalizationSelection.InlineFragment -> {
                    val typename = (data.scalar("__typename") as? String) ?: record.typename
                    if (selection.abstractKey != null) {
                        writeTypeRecord(typename, selection.abstractKey, data.has(selection.abstractKey))
                    }
                    if (matchesInlineFragmentType(
                            type = selection.type,
                            typename = typename,
                            abstractKey = selection.abstractKey,
                            abstractKeyValue = selection.abstractKey?.let { data.scalar(it) ?: record.getScalar(it) },
                            possibleTypes = selection.possibleTypes,
                        )
                    ) {
                        traverseSelections(selection.selections, record, data, variables)
                    }
                }

                is NormalizationSelection.TypeDiscriminator -> {
                    // relay-runtime: discriminator state lives on the type
                    // record client:__type:<TypeName> as a boolean, not on
                    // the data record.
                    writeTypeRecord(
                        record.typename,
                        selection.abstractKey,
                        data.has(selection.abstractKey),
                    )
                }

                is NormalizationSelection.Condition -> {
                    val condVal = variables[selection.condition] as? Boolean ?: false
                    if (condVal == selection.passingValue) {
                        traverseSelections(selection.selections, record, data, variables)
                    }
                }

                is NormalizationSelection.ClientExtension -> {
                    // Never overwrite client-only state from server payloads
                }

                is NormalizationSelection.RelayResolver -> {
                    // Normalize the root fragment's selections from the
                    // payload; the resolver field itself is computed at
                    // read time and is never written from the payload.
                    selection.fragment?.let { frag ->
                        traverseSelections(frag.selections, record, data, variables)
                    }
                }

                is NormalizationSelection.ClientEdgeToClientObject -> {
                    // Client edge (loop6 L6-1): only the backing
                    // field's root fragment normalizes from the
                    // payload; linked sub-selections are client-only
                    // and materialize at read time.
                    selection.backingField.fragment?.let { frag ->
                        traverseSelections(frag.selections, record, data, variables)
                    }
                }

                is NormalizationSelection.ScalarHandle -> {
                    // The handle field's value must be delivered even when the
                    // field has no separate ScalarField selection (the usual
                    // `@deleteRecord`/`@deleteEdge` shape): write it to the
                    // record under the field key and carry it on the payload.
                    // A field absent from the payload (partial/deferred data)
                    // emits no payload, so handlers never act on a stale value
                    // left on the record by an earlier response.
                    if (data.has(selection.responseKey)) {
                        val args = resolveArgs(selection.args, variables)
                        val fieldKey = StorageKey.format(selection.name, args)
                        val value = data.scalar(selection.responseKey)
                        record.setScalar(fieldKey, value)
                        val filterArgs = selection.filters?.associateWith { args[it] }
                        val handleKey = StorageKey.formatHandle(selection.key.ifEmpty { selection.name }, selection.handle, filterArgs)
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
                }

                is NormalizationSelection.Defer -> {
                    traverseSelections(selection.selections, record, data, variables)
                }

                is NormalizationSelection.Stream -> {
                    traverseSelections(selection.selections, record, data, variables)
                }
            }
        }
    }

    /**
     * Existing record for [dataID], created with [typename] when absent.
     * A payload typename that differs from the stored one replaces the
     * record (fields preserved) instead of being silently ignored
     * (loop8); an unknown payload type never downgrades a known one.
     */
    private fun getOrCreateRecord(dataID: DataID, typename: String): Record {
        val existing = recordSource.getForWrite(dataID)
            ?: return Record(dataID, typename).also { recordSource.set(dataID, it) }
        if (typename.isNotEmpty() && typename != "Unknown" && typename != existing.typename) {
            val replaced = Record(dataID, typename, existing.fields)
            replaced.setScalar("__typename", typename)
            recordSource.set(dataID, replaced)
            return replaced
        }
        return existing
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

    private fun resolveDataID(
        item: PayloadNode,
        parentID: DataID,
        storageKey: String,
        index: Int? = null,
    ): DataID {
        val rawId = item.scalar("id")
        return if (rawId is String && rawId.isNotEmpty()) {
            rawId
        } else {
            generateClientID(parentID, storageKey, index)
        }
    }

    private fun resolveVariables(
        operation: NormalizationOperation,
        provided: Map<String, Any?>,
    ): Map<String, Any?> {
        // No copy when no argument default needs filling in (item 25).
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

    private fun resolveArgs(
        args: List<NormalizationArgument>,
        variables: Map<String, Any?>,
    ): Map<String, Any?> {
        if (args.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, Any?>()
        for (arg in args) {
            result[arg.name] = when (arg) {
                is NormalizationArgument.Literal -> arg.value
                is NormalizationArgument.Variable -> variables[arg.variableName]
            }
        }
        return result
    }
}

/**
 * A node in a server payload being normalized, backed either by a
 * [Map] (fakes/mocks/custom networks) or directly by a [JsonObject]
 * (parity item 25: JSON payloads normalize without first building an
 * intermediate Map tree; only leaf scalars are converted).
 */
internal interface PayloadNode {
    val keys: Set<String>

    fun has(key: String): Boolean

    /** Leaf value at [key], converting JSON scalars/custom-scalar subtrees. */
    fun scalar(key: String): Any?

    /** Linked object at [key], or null when absent/null/not an object. */
    fun child(key: String): PayloadNode?

    /** Plural linked objects at [key], or null when absent/null/not a list. */
    fun childList(key: String): List<PayloadNode?>?
}

internal class MapPayloadNode(private val data: Map<String, Any?>) : PayloadNode {
    override val keys: Set<String> get() = data.keys
    override fun has(key: String): Boolean = data.containsKey(key)
    override fun scalar(key: String): Any? = data[key]
    override fun child(key: String): PayloadNode? =
        (data[key] as? Map<*, *>)?.let {
            @Suppress("UNCHECKED_CAST")
            MapPayloadNode(it as Map<String, Any?>)
        }

    override fun childList(key: String): List<PayloadNode?>? =
        (data[key] as? List<*>)?.map { item ->
            (item as? Map<*, *>)?.let {
                @Suppress("UNCHECKED_CAST")
                MapPayloadNode(it as Map<String, Any?>)
            }
        }
}

internal class JsonPayloadNode(private val data: JsonObject) : PayloadNode {
    override val keys: Set<String> get() = data.keys
    override fun has(key: String): Boolean = data.containsKey(key)
    override fun scalar(key: String): Any? = data[key]?.let { jsonScalarValue(it) }
    override fun child(key: String): PayloadNode? =
        (data[key] as? JsonObject)?.let { JsonPayloadNode(it) }

    override fun childList(key: String): List<PayloadNode?>? =
        (data[key] as? JsonArray)?.map { item ->
            (item as? JsonObject)?.let { JsonPayloadNode(it) }
        }
}

/** Converts a JSON leaf (or custom-scalar subtree) to plain Kotlin values. */
internal fun jsonScalarValue(element: JsonElement): Any? = when (element) {
    is JsonNull -> null
    is JsonPrimitive ->
        if (element.isString) {
            element.content
        } else {
            element.booleanOrNull ?: element.intOrNull ?: element.doubleOrNull ?: element.content
        }
    is JsonArray -> element.map { jsonScalarValue(it) }
    is JsonObject -> element.mapValues { (_, v) -> jsonScalarValue(v) }
}
