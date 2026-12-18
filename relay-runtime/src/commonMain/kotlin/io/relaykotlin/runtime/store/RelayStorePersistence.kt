package io.relaykotlin.runtime.store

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

/**
 * Serializes and deserializes a [RecordSource] to/from JSON for offline persistence.
 */
object RelayStorePersistence {
    private val json = Json { ignoreUnknownKeys = true }

    fun serialize(source: RecordSource): String {
        val rootMap = mutableMapOf<String, JsonElement>()
        for ((id, record) in source.entries()) {
            if (record == null) {
                rootMap[id] = JsonNull
            } else {
                val fieldsMap = mutableMapOf<String, JsonElement>()
                for ((k, v) in record.fields) {
                    fieldsMap[k] = when (v) {
                        is RecordValue.ScalarValue -> JsonObject(
                            mapOf("k" to JsonPrimitive("s"), "v" to toJsonPrimitive(v.value)),
                        )
                        is RecordValue.LinkedRecordRef -> JsonObject(
                            mapOf("k" to JsonPrimitive("r"), "v" to (v.dataId?.let { JsonPrimitive(it) } ?: JsonNull)),
                        )
                        is RecordValue.LinkedRecordListRef -> JsonObject(
                            mapOf(
                                "k" to JsonPrimitive("l"),
                                "v" to JsonArray(v.dataIds.map { it?.let { idStr -> JsonPrimitive(idStr) } ?: JsonNull }),
                            ),
                        )
                    }
                }
                rootMap[id] = JsonObject(
                    mapOf(
                        "id" to JsonPrimitive(record.id),
                        "typename" to JsonPrimitive(record.typename),
                        "fields" to JsonObject(fieldsMap),
                    ),
                )
            }
        }
        return json.encodeToString(JsonObject.serializer(), JsonObject(rootMap))
    }

    fun deserialize(jsonText: String): RecordSource {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val source = RecordSource()
        for ((id, el) in root) {
            if (el is JsonNull) {
                source.delete(id)
            } else {
                val obj = el.jsonObject
                val typename = obj["typename"]!!.jsonPrimitive.content
                val fieldsObj = obj["fields"]!!.jsonObject
                val fields = mutableMapOf<String, RecordValue>()
                for ((fk, fv) in fieldsObj) {
                    val fObj = fv.jsonObject
                    val kind = fObj["k"]!!.jsonPrimitive.content
                    val rawVal = fObj["v"]!!
                    fields[fk] = when (kind) {
                        "r" -> RecordValue.LinkedRecordRef(rawVal.takeUnless { it is JsonNull }?.jsonPrimitive?.content)
                        "l" -> RecordValue.LinkedRecordListRef(
                            rawVal.jsonArray.map { it.takeUnless { x -> x is JsonNull }?.jsonPrimitive?.content },
                        )
                        else -> RecordValue.ScalarValue(fromJsonPrimitive(rawVal))
                    }
                }
                source.set(id, Record(id = id, typename = typename, fields = fields))
            }
        }
        return source
    }

    private fun toJsonPrimitive(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    private fun fromJsonPrimitive(el: JsonElement): Any? = when (el) {
        is JsonNull -> null
        is JsonPrimitive -> if (el.isString) el.content else el.booleanOrNull ?: el.intOrNull ?: el.doubleOrNull ?: el.content
        else -> el.toString()
    }
}
