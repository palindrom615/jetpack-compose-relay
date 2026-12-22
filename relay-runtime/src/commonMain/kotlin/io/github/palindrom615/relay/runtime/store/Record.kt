package io.github.palindrom615.relay.runtime.store

public typealias DataID = String

public const val ROOT_ID: DataID = "client:root"
public const val ROOT_TYPE: String = "__Root"
public const val CLIENT_ID_PREFIX: String = "client:"

/**
 * Client record ID generation, mirroring relay-runtime's `generateClientID`:
 * `<id>:<storageKey>[:<index>]`, prefixed with `client:` unless the ID
 * already starts with it (so children of `client:root` are
 * `client:root:feed(first:2)`, not `client:client:root:...`).
 */
public fun generateClientID(id: DataID, storageKey: String, index: Int? = null): DataID {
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
public fun generateUniqueClientID(): DataID = localIDLock.withLock {
    "${CLIENT_ID_PREFIX}local:${localIDCounter++}"
}

/** Deep-copies scalar container values (maps/lists/sets) so copies share nothing mutable. */
internal fun deepCopyScalarValue(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.entries.associateTo(LinkedHashMap()) { (k, v) -> k to deepCopyScalarValue(v) }
    is List<*> -> value.mapTo(ArrayList()) { deepCopyScalarValue(it) }
    is Set<*> -> value.mapTo(LinkedHashSet()) { deepCopyScalarValue(it) }
    else -> value
}

public sealed interface RecordValue {
    public data class ScalarValue(val value: Any?) : RecordValue
    public data class LinkedRecordRef(val dataId: DataID?) : RecordValue
    public data class LinkedRecordListRef(val dataIds: List<DataID?>) : RecordValue

    /**
     * Weak linked record (loop2 L2-5), mirroring relay-runtime weak
     * models / client edges: readable like a linked record while the
     * target exists, but GC does not mark the target through this field,
     * so the target is collectable once nothing strong retains it.
     * Readers resolve a collected target as null.
     */
    public data class WeakLinkedRecordRef(val dataId: DataID?) : RecordValue

    /** Plural form of [WeakLinkedRecordRef] (loop6 L6-1: plural weak client edges). */
    public data class WeakLinkedRecordListRef(val dataIds: List<DataID?>) : RecordValue
}

public data class Record(
    val id: DataID,
    val typename: String,
    val fields: MutableMap<String, RecordValue> = mutableMapOf(),
) {
    public fun copyDeep(): Record = Record(
        id = id,
        typename = typename,
        fields = fields.mapValuesTo(LinkedHashMap()) { (_, value) ->
            when (value) {
                is RecordValue.ScalarValue -> RecordValue.ScalarValue(deepCopyScalarValue(value.value))
                is RecordValue.LinkedRecordRef -> value
                is RecordValue.LinkedRecordListRef ->
                    RecordValue.LinkedRecordListRef(value.dataIds.toList())
                is RecordValue.WeakLinkedRecordRef -> value
                is RecordValue.WeakLinkedRecordListRef ->
                    RecordValue.WeakLinkedRecordListRef(value.dataIds.toList())
            }
        },
    )

    public fun getScalar(storageKey: String): Any? =
        (fields[storageKey] as? RecordValue.ScalarValue)?.value

    public fun getLinkedRecordId(storageKey: String): DataID? =
        when (val v = fields[storageKey]) {
            is RecordValue.LinkedRecordRef -> v.dataId
            is RecordValue.WeakLinkedRecordRef -> v.dataId
            else -> null
        }

    public fun getWeakLinkedRecordId(storageKey: String): DataID? =
        (fields[storageKey] as? RecordValue.WeakLinkedRecordRef)?.dataId

    public fun setWeakLinkedRecordId(storageKey: String, dataId: DataID?) {
        fields[storageKey] = RecordValue.WeakLinkedRecordRef(dataId)
    }

    public fun getLinkedRecordIds(storageKey: String): List<DataID?>? =
        when (val v = fields[storageKey]) {
            is RecordValue.LinkedRecordListRef -> v.dataIds
            is RecordValue.WeakLinkedRecordListRef -> v.dataIds
            else -> null
        }

    public fun getWeakLinkedRecordIds(storageKey: String): List<DataID?>? =
        (fields[storageKey] as? RecordValue.WeakLinkedRecordListRef)?.dataIds

    public fun setWeakLinkedRecordIds(storageKey: String, dataIds: List<DataID?>) {
        fields[storageKey] = RecordValue.WeakLinkedRecordListRef(dataIds)
    }

    public fun setScalar(storageKey: String, value: Any?) {
        fields[storageKey] = RecordValue.ScalarValue(value)
    }

    public fun setLinkedRecordId(storageKey: String, dataId: DataID?) {
        fields[storageKey] = RecordValue.LinkedRecordRef(dataId)
    }

    /**
     * Clears any stored GraphQL field error (`__errors[storageKey]`) on
     * this record, removing `__errors` when no errored fields remain.
     */
    internal fun clearFieldError(storageKey: String) {
        val errors = getScalar("__errors") as? Map<*, *> ?: return
        if (!errors.containsKey(storageKey)) return
        val remaining = errors.entries
            .filter { it.key.toString() != storageKey }
            .associate { it.key.toString() to it.value }
        if (remaining.isEmpty()) {
            fields.remove("__errors")
        } else {
            setScalar("__errors", remaining)
        }
    }

    public fun setLinkedRecordIds(storageKey: String, dataIds: List<DataID?>) {
        fields[storageKey] = RecordValue.LinkedRecordListRef(dataIds)
    }
}

/**
 * In-memory map of DataID -> Record? (null indicates explicit deletion).
 */
public open class RecordSource(
    initialRecords: Map<DataID, Record?> = emptyMap(),
    copyInitialRecords: Boolean = true,
) {
    protected val records: MutableMap<DataID, Record?> = if (copyInitialRecords) {
        initialRecords.mapValues { (_, v) -> v?.copyDeep() }.toMutableMap()
    } else {
        // Adopting construction (parity item 25): the caller transfers
        // ownership of already-private records (e.g. an overlay delta
        // whose records are copy-on-write copies), so no deep copy.
        initialRecords.toMutableMap()
    }

    public companion object {
        /** Takes ownership of [records] without copying them; see above. */
        internal fun adopting(records: Map<DataID, Record?>): RecordSource =
            RecordSource(records, copyInitialRecords = false)
    }

    public open fun get(dataID: DataID): Record? = records[dataID]

    /**
     * Returns a mutable [Record] for writing. For [OverlayRecordSource], performs
     * copy-on-write for only this single [dataID] without copying the rest of the store.
     */
    public open fun getForWrite(dataID: DataID): Record? = records[dataID]

    public open fun has(dataID: DataID): Boolean = records.containsKey(dataID)

    public open fun isDeleted(dataID: DataID): Boolean = records.containsKey(dataID) && records[dataID] == null

    public open fun set(dataID: DataID, record: Record) {
        records[dataID] = record
    }

    public open fun delete(dataID: DataID) {
        records[dataID] = null
    }

    public open fun remove(dataID: DataID) {
        records.remove(dataID)
    }

    public open fun getRecordIDs(): Set<DataID> = records.keys.toSet()

    public open fun entries(): Map<DataID, Record?> = records.toMap()

    public open fun size(): Int = records.size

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
public class OverlayRecordSource(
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
    public fun deltaEntries(): Map<DataID, Record?> = records.toMap()

    public fun toDeltaRecordSource(): RecordSource = RecordSource.adopting(records)
}

/**
 * Deterministic storage key formatting per Relay specification.
 */
public object StorageKey {
    public fun format(fieldName: String, arguments: Map<String, Any?>? = null): String {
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
    public fun formatHandle(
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

    /**
     * Collision-free cache/dedup key (loop8): unlike [format], which
     * keeps the compiler storage-key shape (null arguments dropped for
     * compatibility with precomputed `storageKey`s and persisted
     * snapshots), this key is a canonical JSON object — keys sorted,
     * strings JSON-escaped, and null arguments retained — so
     * `{a: null}` vs `{}` and `{a: "x\",b:\"y"}` vs `{a: "x", b: "y"}`
     * never collide. Used for in-flight dedup and the query response
     * cache, where a collision would serve another query's response.
     */
    internal fun formatCacheKey(name: String, arguments: Map<String, Any?>? = null): String {
        if (arguments.isNullOrEmpty()) return name
        return "$name(${serializeCacheValue(arguments)})"
    }

    private fun serializeCacheValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> escapeJsonString(value)
        is Boolean -> value.toString()
        is Number -> serializeCacheNumber(value)
        is List<*> -> value.joinToString(",", "[", "]") { serializeCacheValue(it) }
        is Map<*, *> -> value.entries
            .sortedBy { it.key.toString() }
            .joinToString(",", "{", "}") { (k, v) ->
                "${escapeJsonString(k.toString())}:${serializeCacheValue(v)}"
            }
        // Non-JSON variable values (enums, custom scalars): tag with the
        // type so they cannot collide with the same text as a String.
        else -> escapeJsonString("${value::class.simpleName}:$value")
    }

    private fun serializeCacheNumber(value: Number): String {
        // 1, 1L and 1.0 are the same GraphQL number; canonicalize
        // integral values so they share a cache entry instead of missing.
        val asDouble = value.toDouble()
        return if (asDouble.isFinite() && asDouble == asDouble.toLong().toDouble() &&
            asDouble >= -9.007199254740992E15 && asDouble <= 9.007199254740992E15
        ) {
            asDouble.toLong().toString()
        } else {
            value.toString()
        }
    }

    private fun serializeValue(value: Any?): String = when (value) {
        null -> "null"
        // JSON-escaped, matching relay-compiler's precomputed storage
        // keys (e.g. term:"a\"b"): an unescaped quote would let
        // {a: "x\",b:\"y"} collide with {a: "x", b: "y"}.
        is String -> escapeJsonString(value)
        is Number, is Boolean -> value.toString()
        is List<*> -> value.joinToString(",", "[", "]") { serializeValue(it) }
        is Map<*, *> -> value.entries
            .sortedBy { it.key.toString() }
            .joinToString(",", "{", "}") { (k, v) -> "${escapeJsonString(k.toString())}:${serializeValue(v)}" }
        else -> escapeJsonString(value.toString())
    }

    private fun escapeJsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch < ' ') {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }
}
