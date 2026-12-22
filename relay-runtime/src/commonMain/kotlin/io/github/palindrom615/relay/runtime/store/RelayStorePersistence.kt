package io.github.palindrom615.relay.runtime.store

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
 * Serializes and deserializes a [RecordSource] to/from JSON for offline
 * persistence and hydration (parity item 22).
 *
 * Format version 2 (current): `{"version":2,"records":{...}}` where every
 * scalar carries an explicit type tag, so values round-trip with fidelity:
 * `Int` vs `Long` (including > 2^53), `Float` vs `Double`, `Boolean`,
 * `String`, null, and nested lists/maps (e.g. stored `__errors`). Numbers
 * are encoded as strings to avoid JSON number precision loss. Custom
 * scalar values of other types are stored via `toString()` and restore as
 * `String` (documented lossy case; register a converter at the app layer
 * if a custom scalar must round-trip typed).
 *
 * [deserialize] also reads the legacy unversioned v1 format (bare records
 * map, untyped scalars: integers restore as `Int`, decimals as `Double`).
 * An unknown future version fails fast instead of silently misreading.
 * Malformed input throws [IllegalArgumentException] with context.
 */
public object RelayStorePersistence {
    public const val CURRENT_VERSION: Int = 2

    private val json = Json { ignoreUnknownKeys = true }

    public fun serialize(source: RecordSource, scalarCodecs: ScalarCodecRegistry? = null): String {
        val recordsMap = mutableMapOf<String, JsonElement>()
        for ((id, record) in source.entries()) {
            if (record == null) {
                recordsMap[id] = JsonNull
            } else {
                val fieldsMap = mutableMapOf<String, JsonElement>()
                for ((k, v) in record.fields) {
                    fieldsMap[k] = when (v) {
                        is RecordValue.ScalarValue -> JsonObject(
                            mapOf("k" to JsonPrimitive("s"), "v" to encodeScalar(v.value, scalarCodecs)),
                        )
                        is RecordValue.LinkedRecordRef -> JsonObject(
                            mapOf("k" to JsonPrimitive("r"), "v" to (v.dataId?.let { JsonPrimitive(it) } ?: JsonNull)),
                        )
                        is RecordValue.WeakLinkedRecordRef -> JsonObject(
                            mapOf("k" to JsonPrimitive("w"), "v" to (v.dataId?.let { JsonPrimitive(it) } ?: JsonNull)),
                        )
                        is RecordValue.WeakLinkedRecordListRef -> JsonObject(
                            mapOf(
                                "k" to JsonPrimitive("wl"),
                                "v" to JsonArray(v.dataIds.map { it?.let { idStr -> JsonPrimitive(idStr) } ?: JsonNull }),
                            ),
                        )
                        is RecordValue.LinkedRecordListRef -> JsonObject(
                            mapOf(
                                "k" to JsonPrimitive("l"),
                                "v" to JsonArray(v.dataIds.map { it?.let { idStr -> JsonPrimitive(idStr) } ?: JsonNull }),
                            ),
                        )
                    }
                }
                recordsMap[id] = JsonObject(
                    mapOf(
                        "typename" to JsonPrimitive(record.typename),
                        "fields" to JsonObject(fieldsMap),
                    ),
                )
            }
        }
        val root = JsonObject(
            mapOf(
                "version" to JsonPrimitive(CURRENT_VERSION),
                "records" to JsonObject(recordsMap),
            ),
        )
        return json.encodeToString(JsonObject.serializer(), root)
    }

    public fun deserialize(jsonText: String, scalarCodecs: ScalarCodecRegistry? = null): RecordSource {
        // Generous cap: snapshot encoding adds nesting per scalar
        // level, so this only stops stack-overflow territory.
        checkJsonNestingDepth(jsonText, maxDepth = 10_000)
        val root = try {
            json.parseToJsonElement(jsonText).jsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Relay store snapshot JSON: ${e.message}", e)
        }
        val versionElement = root["version"]
        return if (versionElement == null) {
            // Legacy v1: the root itself is the records map.
            decodeRecords(root, legacy = true, scalarCodecs)
        } else {
            val version = (versionElement as? JsonPrimitive)?.intOrNull
                ?: throw IllegalArgumentException("Relay store snapshot version is not an integer: $versionElement")
            if (version != CURRENT_VERSION) {
                // IllegalArgumentException, like every other malformed
                // snapshot failure (loop8: was IllegalStateException,
                // so callers catching the documented type missed it).
                throw IllegalArgumentException(
                    "Unsupported Relay store snapshot version $version " +
                        "(this build reads version $CURRENT_VERSION and legacy unversioned snapshots)",
                )
            }
            val records = root["records"] as? JsonObject
                ?: throw IllegalArgumentException("Relay store snapshot v$version has no \"records\" object")
            decodeRecords(records, legacy = false, scalarCodecs)
        }
    }

    private fun decodeRecords(records: JsonObject, legacy: Boolean, scalarCodecs: ScalarCodecRegistry?): RecordSource =
        try {
            decodeRecordsInternal(records, legacy, scalarCodecs)
        } catch (e: IllegalStateException) {
            // kotlinx .jsonArray/.jsonPrimitive accessors throw
            // IllegalStateException on shape mismatches; the documented
            // malformed-snapshot type is IllegalArgumentException.
            throw IllegalArgumentException("Malformed Relay store snapshot: ${e.message}", e)
        }

    private fun decodeRecordsInternal(records: JsonObject, legacy: Boolean, scalarCodecs: ScalarCodecRegistry?): RecordSource {
        val source = RecordSource()
        for ((id, el) in records) {
            if (el is JsonNull) {
                source.delete(id)
                continue
            }
            val obj = el as? JsonObject
                ?: throw IllegalArgumentException("Snapshot record \"$id\" is not an object")
            val typename = (obj["typename"] as? JsonPrimitive)?.content
                ?: throw IllegalArgumentException("Snapshot record \"$id\" has no typename")
            val fieldsObj = obj["fields"] as? JsonObject
                ?: throw IllegalArgumentException("Snapshot record \"$id\" has no fields object")
            val fields = mutableMapOf<String, RecordValue>()
            for ((fk, fv) in fieldsObj) {
                val fObj = fv as? JsonObject
                    ?: throw IllegalArgumentException("Snapshot field \"$id.$fk\" is not an object")
                val kind = (fObj["k"] as? JsonPrimitive)?.content
                    ?: throw IllegalArgumentException("Snapshot field \"$id.$fk\" has no kind")
                val rawVal = fObj["v"]
                    ?: throw IllegalArgumentException("Snapshot field \"$id.$fk\" has no value")
                fields[fk] = when (kind) {
                    "r" -> RecordValue.LinkedRecordRef(
                        rawVal.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                    )
                    "w" -> RecordValue.WeakLinkedRecordRef(
                        rawVal.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                    )
                    "wl" -> RecordValue.WeakLinkedRecordListRef(
                        rawVal.jsonArray.map { it.takeUnless { x -> x is JsonNull }?.jsonPrimitive?.content },
                    )
                    "l" -> RecordValue.LinkedRecordListRef(
                        rawVal.jsonArray.map { it.takeUnless { x -> x is JsonNull }?.jsonPrimitive?.content },
                    )
                    "s" -> RecordValue.ScalarValue(
                        if (legacy) fromLegacyPrimitive(rawVal) else decodeScalar(rawVal, "$id.$fk", scalarCodecs),
                    )
                    else -> throw IllegalArgumentException(
                        "Snapshot field \"$id.$fk\" has unknown kind \"$kind\"",
                    )
                }
            }
            source.set(id, Record(id = id, typename = typename, fields = fields))
        }
        return source
    }

    private fun encodeScalar(value: Any?, scalarCodecs: ScalarCodecRegistry? = null): JsonElement {
        val codec = scalarCodecs?.codecForValue(value)
        if (codec != null) {
            return typed("codec:${codec.typeName}", encodeScalar(codec.encode(value), scalarCodecs))
        }
        return when (value) {
        null -> JsonObject(mapOf("t" to JsonPrimitive("null")))
        is String -> typed("string", JsonPrimitive(value))
        is Boolean -> typed("boolean", JsonPrimitive(value))
        is Int -> typed("int", JsonPrimitive(value.toString()))
        is Long -> typed("long", JsonPrimitive(value.toString()))
        is Float -> typed("float", JsonPrimitive(value.toString()))
        is Double -> typed("double", JsonPrimitive(value.toString()))
        is Short -> typed("int", JsonPrimitive(value.toInt().toString()))
        is Byte -> typed("int", JsonPrimitive(value.toInt().toString()))
        is List<*> -> typed("list", JsonArray(value.map { encodeScalar(it, scalarCodecs) }))
        is Map<*, *> -> typed(
            "map",
            JsonObject(value.entries.associate { (k, v) -> k.toString() to encodeScalar(v, scalarCodecs) }),
        )
        // Custom scalar of an unmodeled type: lossy toString (see KDoc).
        else -> typed("string", JsonPrimitive(value.toString()))
        }
    }

    private fun typed(type: String, value: JsonElement): JsonObject =
        JsonObject(mapOf("t" to JsonPrimitive(type), "v" to value))

    private fun decodeScalar(el: JsonElement, context: String, scalarCodecs: ScalarCodecRegistry? = null): Any? {
        val obj = el as? JsonObject
            ?: throw IllegalArgumentException("Snapshot scalar \"$context\" is not a typed object")
        val type = (obj["t"] as? JsonPrimitive)?.content
            ?: throw IllegalArgumentException("Snapshot scalar \"$context\" has no type tag")
        val raw = obj["v"]
        fun text(): String = (raw as? JsonPrimitive)?.content
            ?: throw IllegalArgumentException("Snapshot scalar \"$context\" ($type) has no string value")
        return try {
            when (type) {
                "null" -> null
                "string" -> text()
                "boolean" -> (raw as? JsonPrimitive)?.booleanOrNull
                    ?: throw IllegalArgumentException("Snapshot scalar \"$context\" is not a boolean")
                "int" -> text().toInt()
                "long" -> text().toLong()
                "float" -> text().toFloat()
                "double" -> text().toDouble()
                "list" -> (raw as? JsonArray
                    ?: throw IllegalArgumentException("Snapshot scalar \"$context\" is not a list"))
                    .map { decodeScalar(it, context, scalarCodecs) }
                "map" -> (raw as? JsonObject
                    ?: throw IllegalArgumentException("Snapshot scalar \"$context\" is not a map"))
                    .entries.associateTo(LinkedHashMap()) { (k, v) -> k to decodeScalar(v, context, scalarCodecs) }
                else -> {
                    val codec = if (type.startsWith("codec:")) {
                        scalarCodecs?.codecFor(type.removePrefix("codec:"))
                    } else {
                        null
                    } ?: throw IllegalArgumentException(
                        "Snapshot scalar \"$context\" has unknown type tag \"$type\" " +
                            "(register its ScalarCodec to restore typed custom scalars)",
                    )
                    codec.decode(decodeScalar(raw ?: JsonNull, context, scalarCodecs))
                }
            }
        } catch (e: NumberFormatException) {
            throw IllegalArgumentException("Snapshot scalar \"$context\" ($type) is malformed: ${e.message}", e)
        }
    }

    private fun fromLegacyPrimitive(el: JsonElement): Any? = when (el) {
        is JsonNull -> null
        is JsonPrimitive ->
            if (el.isString) el.content
            else el.booleanOrNull ?: el.intOrNull ?: el.doubleOrNull ?: el.content
        else -> el.toString()
    }
}
