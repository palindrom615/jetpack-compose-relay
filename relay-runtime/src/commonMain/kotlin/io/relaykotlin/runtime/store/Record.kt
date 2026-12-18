package io.relaykotlin.runtime.store

typealias DataID = String

const val ROOT_ID: DataID = "client:root"
const val ROOT_TYPE: String = "__Root"
const val CLIENT_ID_PREFIX: String = "client:"

sealed interface RecordValue {
    data class ScalarValue(val value: Any?) : RecordValue
    data class LinkedRecordRef(val dataId: DataID?) : RecordValue
    data class LinkedRecordListRef(val dataIds: List<DataID?>) : RecordValue
}

data class Record(
    val id: DataID,
    val typename: String,
    val fields: MutableMap<String, RecordValue> = mutableMapOf(),
) {
    fun copyDeep(): Record = Record(
        id = id,
        typename = typename,
        fields = fields.toMutableMap(),
    )

    fun getScalar(storageKey: String): Any? =
        (fields[storageKey] as? RecordValue.ScalarValue)?.value

    fun getLinkedRecordId(storageKey: String): DataID? =
        (fields[storageKey] as? RecordValue.LinkedRecordRef)?.dataId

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
class RecordSource(
    initialRecords: Map<DataID, Record?> = emptyMap(),
) {
    private val records: MutableMap<DataID, Record?> = initialRecords.mapValues { (_, v) ->
        v?.copyDeep()
    }.toMutableMap()

    fun get(dataID: DataID): Record? = records[dataID]

    fun has(dataID: DataID): Boolean = records.containsKey(dataID)

    fun isDeleted(dataID: DataID): Boolean = records.containsKey(dataID) && records[dataID] == null

    fun set(dataID: DataID, record: Record) {
        records[dataID] = record
    }

    fun delete(dataID: DataID) {
        records[dataID] = null
    }

    fun remove(dataID: DataID) {
        records.remove(dataID)
    }

    fun getRecordIDs(): Set<DataID> = records.keys.toSet()

    fun entries(): Map<DataID, Record?> = records.toMap()

    fun size(): Int = records.size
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

    fun formatHandle(handleKey: String, filters: Map<String, Any?>? = null): String {
        val base = "__$handleKey"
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
