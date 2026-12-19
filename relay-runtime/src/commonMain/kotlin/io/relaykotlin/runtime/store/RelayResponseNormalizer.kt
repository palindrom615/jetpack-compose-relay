package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.query.NormalizationArgument
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.matchesInlineFragmentType

/**
 * Mutable proxy over a [Record] for imperative store updaters and handlers.
 */
class RecordProxy(
    private val source: RecordSource,
    private val record: Record,
) {
    val dataID: DataID get() = record.id
    val typename: String get() = record.typename

    fun getValue(name: String, args: Map<String, Any?>? = null): Any? =
        record.getScalar(StorageKey.format(name, args))

    fun setValue(value: Any?, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setScalar(StorageKey.format(name, args), value)
        return this
    }

    fun getLinkedRecord(name: String, args: Map<String, Any?>? = null): RecordProxy? {
        val id = record.getLinkedRecordId(StorageKey.format(name, args)) ?: return null
        val target = source.getForWrite(id) ?: return null
        return RecordProxy(source, target)
    }

    fun setLinkedRecord(linkedRecord: RecordProxy?, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setLinkedRecordId(StorageKey.format(name, args), linkedRecord?.dataID)
        return this
    }

    fun getLinkedRecords(name: String, args: Map<String, Any?>? = null): List<RecordProxy?>? {
        val ids = record.getLinkedRecordIds(StorageKey.format(name, args)) ?: return null
        return ids.map { id -> id?.let { source.getForWrite(it)?.let { r -> RecordProxy(source, r) } } }
    }

    fun setLinkedRecords(records: List<RecordProxy?>, name: String, args: Map<String, Any?>? = null): RecordProxy {
        record.setLinkedRecordIds(StorageKey.format(name, args), records.map { it?.dataID })
        return this
    }

    /** Raw linked record ID without resolving it (the target may be deleted). */
    fun getLinkedRecordId(name: String, args: Map<String, Any?>? = null): DataID? =
        record.getLinkedRecordId(StorageKey.format(name, args))

    fun getLinkedRecordByStorageKey(storageKey: String): RecordProxy? {
        val id = record.getLinkedRecordId(storageKey) ?: return null
        val target = source.getForWrite(id) ?: return null
        return RecordProxy(source, target)
    }

    fun setLinkedRecordByStorageKey(linkedRecord: RecordProxy?, storageKey: String): RecordProxy {
        record.setLinkedRecordId(storageKey, linkedRecord?.dataID)
        return this
    }

    fun copyFieldsFrom(other: RecordProxy) {
        val otherRecord = source.get(other.dataID) ?: return
        record.fields.putAll(otherRecord.fields)
    }

    /** Marks this record stale; see [Availability.STALE]. Data is retained. */
    fun invalidateRecord() {
        record.setScalar(INVALIDATED_AT_KEY, true)
    }
}

/**
 * Mutable proxy over a [RecordSource] for Relay updaters and [Handler]s.
 */
class RecordSourceProxy(
    val source: RecordSource,
    private val invalidateStore: (() -> Unit)? = null,
) {
    /**
     * Marks the whole store stale, mirroring relay-runtime's
     * `store.invalidateStore()` inside an updater. Only wired for proxies
     * handed to `commitUpdate`/mutation updaters; a no-op on detached
     * proxies (e.g. handler-only construction in tests).
     */
    fun invalidateStore() {
        invalidateStore?.invoke()
    }

    fun get(dataID: DataID): RecordProxy? =
        source.getForWrite(dataID)?.let { RecordProxy(source, it) }

    fun getRoot(): RecordProxy {
        val root = source.getForWrite(ROOT_ID) ?: Record(ROOT_ID, ROOT_TYPE).also { source.set(ROOT_ID, it) }
        return RecordProxy(source, root)
    }

    fun create(dataID: DataID, typename: String): RecordProxy {
        val record = Record(
            dataID,
            typename,
            mutableMapOf("__typename" to RecordValue.ScalarValue(typename)),
        )
        source.set(dataID, record)
        return RecordProxy(source, record)
    }

    fun delete(dataID: DataID) {
        source.delete(dataID)
    }
}

data class HandleFieldPayload(
    val dataID: DataID,
    val fieldKey: String,
    val handleKey: String,
    val handle: String,
    val args: Map<String, Any?>,
    val filters: List<String>?,
    /**
     * The handle field's own value as delivered by the payload (scalar value
     * for [NormalizationSelection.ScalarHandle], linked record ID for
     * [NormalizationSelection.LinkedHandle] when already normalized).
     * Handlers should prefer this over re-reading the record: the record may
     * have been deleted by an earlier handler for the same field (e.g.
     * `@deleteRecord` running before `@deleteEdge` on the same `id`).
     */
    val fieldValue: Any? = null,
)

interface Handler {
    fun update(store: RecordSourceProxy, payload: HandleFieldPayload)
}

fun interface HandlerProvider {
    fun getHandler(handleName: String): Handler?
}

/**
 * Normalizes a raw GraphQL JSON payload into a flat [RecordSource] keyed by [DataID],
 * collecting any [HandleFieldPayload]s (e.g. `@connection`) to be processed by handlers.
 */
class RelayResponseNormalizer(
    private val recordSource: RecordSource = RecordSource(),
) {
    private val handlePayloads = mutableListOf<HandleFieldPayload>()

    data class NormalizationResult(
        val recordSource: RecordSource,
        val handlePayloads: List<HandleFieldPayload>,
    )

    fun normalize(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        data: Map<String, Any?>,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): NormalizationResult {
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
        data: Map<String, Any?>,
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
                    val value = data[selection.responseKey]
                    val storageKey = selection.storageKey
                        ?: StorageKey.format(selection.name, resolveArgs(selection.args, variables))
                    if (selection.name == "__typename" && value == null) {
                        record.setScalar(storageKey, record.typename)
                    } else {
                        record.setScalar(storageKey, value)
                    }
                }

                is NormalizationSelection.LinkedField -> {
                    val args = resolveArgs(selection.args, variables)
                    val storageKey = selection.storageKey ?: StorageKey.format(selection.name, args)
                    val fieldValue = data[selection.responseKey]

                    if (selection.plural) {
                        @Suppress("UNCHECKED_CAST")
                        val list = fieldValue as? List<Map<String, Any?>?>
                        if (list == null) {
                            record.setLinkedRecordIds(storageKey, emptyList())
                        } else {
                            val ids = list.mapIndexed { index, item ->
                                if (item == null) {
                                    null
                                } else {
                                    val childId = resolveDataID(item, record.id, storageKey, index)
                                    val childType = (item["__typename"] as? String) ?: selection.concreteType ?: "Unknown"
                                    val childRecord = recordSource.getForWrite(childId) ?: Record(childId, childType).also {
                                        recordSource.set(childId, it)
                                    }
                                    traverseSelections(selection.selections, childRecord, item, variables)
                                    childId
                                }
                            }
                            record.setLinkedRecordIds(storageKey, ids)
                        }
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        val item = fieldValue as? Map<String, Any?>
                        if (item == null) {
                            record.setLinkedRecordId(storageKey, null)
                        } else {
                            val childId = resolveDataID(item, record.id, storageKey)
                            val childType = (item["__typename"] as? String) ?: selection.concreteType ?: "Unknown"
                            val childRecord = recordSource.getForWrite(childId) ?: Record(childId, childType).also {
                                recordSource.set(childId, it)
                            }
                            traverseSelections(selection.selections, childRecord, item, variables)
                            record.setLinkedRecordId(storageKey, childId)
                        }
                    }
                }

                is NormalizationSelection.LinkedHandle -> {
                    val args = resolveArgs(selection.args, variables)
                    val fieldKey = StorageKey.format(selection.name, args)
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
                            fieldValue = record.getLinkedRecordId(fieldKey),
                        ),
                    )
                }

                is NormalizationSelection.InlineFragment -> {
                    val typename = (data["__typename"] as? String) ?: record.typename
                    if (selection.abstractKey != null) {
                        writeTypeRecord(typename, selection.abstractKey, data.containsKey(selection.abstractKey))
                    }
                    if (matchesInlineFragmentType(
                            type = selection.type,
                            typename = typename,
                            abstractKey = selection.abstractKey,
                            abstractKeyValue = selection.abstractKey?.let { data[it] ?: record.getScalar(it) },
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
                        data.containsKey(selection.abstractKey),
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

                is NormalizationSelection.ScalarHandle -> {
                    // The handle field's value must be delivered even when the
                    // field has no separate ScalarField selection (the usual
                    // `@deleteRecord`/`@deleteEdge` shape): write it to the
                    // record under the field key and carry it on the payload.
                    // A field absent from the payload (partial/deferred data)
                    // emits no payload, so handlers never act on a stale value
                    // left on the record by an earlier response.
                    if (data.containsKey(selection.responseKey)) {
                        val args = resolveArgs(selection.args, variables)
                        val fieldKey = StorageKey.format(selection.name, args)
                        val value = data[selection.responseKey]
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
        item: Map<String, Any?>,
        parentID: DataID,
        storageKey: String,
        index: Int? = null,
    ): DataID {
        val rawId = item["id"]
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
        val resolved = provided.toMutableMap()
        for (def in operation.argumentDefinitions) {
            if (!resolved.containsKey(def.name) && def.defaultValue != null) {
                resolved[def.name] = def.defaultValue
            }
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
