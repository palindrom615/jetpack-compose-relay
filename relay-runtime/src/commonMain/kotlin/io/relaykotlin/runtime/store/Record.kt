package io.relaykotlin.runtime.store

typealias DataID = String

const val ROOT_ID: DataID = "client:root"
const val ROOT_TYPE: String = "__Root"
const val CLIENT_ID_PREFIX: String = "client:"

/**
 * Client record ID generation, mirroring relay-runtime's `generateClientID`:
 * `<id>:<storageKey>[:<index>]`, prefixed with `client:` unless the ID
 * already starts with it (so children of `client:root` are
 * `client:root:feed(first:2)`, not `client:client:root:...`).
 */
fun generateClientID(id: DataID, storageKey: String, index: Int? = null): DataID {
    var key = "$id:$storageKey"
    if (index != null) key += ":$index"
    if (!key.startsWith(CLIENT_ID_PREFIX)) key = CLIENT_ID_PREFIX + key
    return key
}

private val localIDLock = StoreLock()
private var localIDCounter = 0

/**
 * Unique client root ID (`client:local:<n>`), mirroring relay-runtime's
 * `generateUniqueClientID`: mutation and subscription payloads are
 * normalized under a fresh local root, not the query root `client:root`.
 * Atomic across threads (parity item 20).
 */
fun generateUniqueClientID(): DataID = localIDLock.withLock {
    "${CLIENT_ID_PREFIX}local:${localIDCounter++}"
}

/** Deep-copies scalar container values (maps/lists/sets) so copies share nothing mutable. */
internal fun deepCopyScalarValue(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.entries.associateTo(LinkedHashMap()) { (k, v) -> k to deepCopyScalarValue(v) }
    is List<*> -> value.mapTo(ArrayList()) { deepCopyScalarValue(it) }
    is Set<*> -> value.mapTo(LinkedHashSet()) { deepCopyScalarValue(it) }
    else -> value
}

sealed interface RecordValue {
    data class ScalarValue(val value: Any?) : RecordValue
    data class LinkedRecordRef(val dataId: DataID?) : RecordValue
    data class LinkedRecordListRef(val dataIds: List<DataID?>) : RecordValue

    /**
     * Weak linked record (loop2 L2-5), mirroring relay-runtime weak
     * models / client edges: readable like a linked record while the
     * target exists, but GC does not mark the target through this field,
     * so the target is collectable once nothing strong retains it.
     * Readers resolve a collected target as null.
     */
    data class WeakLinkedRecordRef(val dataId: DataID?) : RecordValue
}

data class Record(
    val id: DataID,
    val typename: String,
    val fields: MutableMap<String, RecordValue> = mutableMapOf(),
) {
    fun copyDeep(): Record = Record(
        id = id,
        typename = typename,
        fields = fields.mapValuesTo(LinkedHashMap()) { (_, value) ->
            when (value) {
                is RecordValue.ScalarValue -> RecordValue.ScalarValue(deepCopyScalarValue(value.value))
                is RecordValue.LinkedRecordRef -> value
                is RecordValue.LinkedRecordListRef ->
                    RecordValue.LinkedRecordListRef(value.dataIds.toList())
                is RecordValue.WeakLinkedRecordRef -> value
            }
        },
    )

    fun getScalar(storageKey: String): Any? =
        (fields[storageKey] as? RecordValue.ScalarValue)?.value

    fun getLinkedRecordId(storageKey: String): DataID? =
        when (val v = fields[storageKey]) {
            is RecordValue.LinkedRecordRef -> v.dataId
            is RecordValue.WeakLinkedRecordRef -> v.dataId
            else -> null
        }

    fun getWeakLinkedRecordId(storageKey: String): DataID? =
        (fields[storageKey] as? RecordValue.WeakLinkedRecordRef)?.dataId

    fun setWeakLinkedRecordId(storageKey: String, dataId: DataID?) {
        fields[storageKey] = RecordValue.WeakLinkedRecordRef(dataId)
    }

    fun getLinkedRecordIds(storageKey: String): List<DataID?>? =
        (fields[storageKey] as? RecordValue.LinkedRecordListRef)?.dataIds

    fun setScalar(storageKey: String, value: Any?) {
        fields[storageKey] = RecordValue.ScalarValue(value)
    }

    fun setLinkedRecordId(storageKey: String, dataId: DataID?) {
        fields[storageKey] = RecordValue.LinkedRecordRef(dataId)
    }

    fun setLinkedRecordIds(storageKey: String, dataIds: List<DataID?>) {
        fields[storageKey] = RecordValue.LinkedRecordListRef(dataIds)
    }
}

/**
 * In-memory map of DataID -> Record? (null indicates explicit deletion).
 */
open class RecordSource(
    initialRecords: Map<DataID, Record?> = emptyMap(),
    copyInitialRecords: Boolean = true,
) {
    /**
     * True when this source owns its records exclusively (adopting
     * construction): publish may adopt new records without copyDeep
     * (loop2 L2-7 allocation reduction).
     */
    internal val adopted: Boolean = !copyInitialRecords
    protected val records: MutableMap<DataID, Record?> = if (copyInitialRecords) {
        initialRecords.mapValues { (_, v) -> v?.copyDeep() }.toMutableMap()
    } else {
        // Adopting construction (parity item 25): the caller transfers
        // ownership of already-private records (e.g. an overlay delta
        // whose records are copy-on-write copies), so no deep copy.
        initialRecords.toMutableMap()
    }

    companion object {
        /** Takes ownership of [records] without copying them; see above. */
        internal fun adopting(records: Map<DataID, Record?>): RecordSource =
            RecordSource(records, copyInitialRecords = false)
    }

    open fun get(dataID: DataID): Record? = records[dataID]

    /**
     * Returns a mutable [Record] for writing. For [OverlayRecordSource], performs
     * copy-on-write for only this single [dataID] without copying the rest of the store.
     */
    open fun getForWrite(dataID: DataID): Record? = records[dataID]

    open fun has(dataID: DataID): Boolean = records.containsKey(dataID)

    open fun isDeleted(dataID: DataID): Boolean = records.containsKey(dataID) && records[dataID] == null

    open fun set(dataID: DataID, record: Record) {
        records[dataID] = record
    }

    open fun delete(dataID: DataID) {
        records[dataID] = null
    }

    open fun remove(dataID: DataID) {
        records.remove(dataID)
    }

    open fun getRecordIDs(): Set<DataID> = records.keys.toSet()

    open fun entries(): Map<DataID, Record?> = records.toMap()

    open fun size(): Int = records.size

    /** Replaces all contents with deep copies of [other]'s (hydration import). */
    internal fun replaceAll(other: RecordSource) {
        records.clear()
        for ((id, record) in other.entries()) {
            records[id] = record?.copyDeep()
        }
    }
}

/**
 * Zero-copy layered [RecordSource] that records only mutated/deleted [DataID]s in a sparse
 * delta map and falls through to [base] in O(1) for all untouched records.
 */
class OverlayRecordSource(
    private val base: RecordSource,
) : RecordSource() {

    override fun get(dataID: DataID): Record? =
        if (records.containsKey(dataID)) records[dataID] else base.get(dataID)

    override fun getForWrite(dataID: DataID): Record? {
        if (records.containsKey(dataID)) return records[dataID]
        val baseRec = base.get(dataID) ?: return null
        val copy = baseRec.copyDeep()
        records[dataID] = copy
        return copy
    }

    override fun has(dataID: DataID): Boolean =
        records.containsKey(dataID) || base.has(dataID)

    override fun isDeleted(dataID: DataID): Boolean =
        if (records.containsKey(dataID)) records[dataID] == null else base.isDeleted(dataID)

    override fun getRecordIDs(): Set<DataID> = base.getRecordIDs() + records.keys

    override fun entries(): Map<DataID, Record?> {
        val merged = base.entries().toMutableMap()
        merged.putAll(records)
        return merged
    }

    override fun size(): Int = getRecordIDs().size

    /**
     * Returns ONLY the records created, mutated, or deleted in this overlay.
     */
    fun deltaEntries(): Map<DataID, Record?> = records.toMap()

    fun toDeltaRecordSource(): RecordSource = RecordSource.adopting(records)
}

/**
 * Deterministic storage key formatting per Relay specification.
 */
object StorageKey {
    fun format(fieldName: String, arguments: Map<String, Any?>? = null): String {
        if (arguments.isNullOrEmpty()) return fieldName
        val sorted = arguments.entries
            .filter { it.value != null }
            .sortedBy { it.key }
        if (sorted.isEmpty()) return fieldName
        val formattedArgs = sorted.joinToString(",") { (k, v) -> "$k:${serializeValue(v)}" }
        return "$fieldName($formattedArgs)"
    }

    /**
     * Handle-field storage key, matching relay-runtime's
     * `getHandleStorageKey`: `__<key>_<handle>` (e.g. a `@connection(key:
     * "Feed_feed")` field is read back as `__Feed_feed_connection`, which is
     * exactly the reader LinkedField name relay-compiler emits), plus any
     * filter arguments.
     */
    fun formatHandle(
        key: String,
        handle: String,
        filters: Map<String, Any?>? = null,
    ): String {
        val base = "__${key}_$handle"
        if (filters.isNullOrEmpty()) return base
        val sorted = filters.entries
            .filter { it.value != null }
            .sortedBy { it.key }
        if (sorted.isEmpty()) return base
        val formattedArgs = sorted.joinToString(",") { (k, v) -> "$k:${serializeValue(v)}" }
        return "$base($formattedArgs)"
    }

    private fun serializeValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> "\"$value\""
        is Number, is Boolean -> value.toString()
        is List<*> -> value.joinToString(",", "[", "]") { serializeValue(it) }
        is Map<*, *> -> value.entries
            .sortedBy { it.key.toString() }
            .joinToString(",", "{", "}") { (k, v) -> "\"$k\":${serializeValue(v)}" }
        else -> "\"$value\""
    }
}
