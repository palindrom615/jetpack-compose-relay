package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.query.RequestParameters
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
 * Encodes GraphQL HTTP requests (supporting both query text and Persisted Query `id`)
 * and decodes standard GraphQL JSON responses (`data`, `errors`, `incremental`, `hasNext`).
 */
object GraphQLJsonCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encodeRequest(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): String {
        val map = mutableMapOf<String, JsonElement>()
        map["operationName"] = JsonPrimitive(params.name)
        if (params.id != null) {
            map["id"] = JsonPrimitive(params.id)
        }
        if (params.text != null) {
            map["query"] = JsonPrimitive(params.text)
        }
        map["variables"] = toJsonElement(variables)
        return json.encodeToString(JsonObject.serializer(), JsonObject(map))
    }

    fun decodeResponse(jsonText: String): GraphQLResponse {
        val root = json.parseToJsonElement(jsonText).jsonObject
        @Suppress("UNCHECKED_CAST")
        val data = root["data"]?.takeUnless { it is JsonNull }?.let { fromJsonElement(it) as? Map<String, Any?> }

        val errors = parseErrors(root["errors"])

        val incremental = root["incremental"]?.takeUnless { it is JsonNull }?.jsonArray?.map { el ->
            val obj = el.jsonObject
            val label = obj["label"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
            val path = obj["path"]?.takeUnless { it is JsonNull }?.jsonArray?.mapNotNull { fromJsonElement(it) } ?: emptyList()
            @Suppress("UNCHECKED_CAST")
            val incData = obj["data"]?.takeUnless { it is JsonNull }?.let { fromJsonElement(it) as? Map<String, Any?> }
            @Suppress("UNCHECKED_CAST")
            val items = obj["items"]?.takeUnless { it is JsonNull }?.let { fromJsonElement(it) as? List<Map<String, Any?>?> }
            IncrementalPayload(label = label, path = path, data = incData, items = items, errors = parseErrors(obj["errors"]))
        }

        val hasNext = root["hasNext"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false
        return GraphQLResponse(data = data, errors = errors, incremental = incremental, hasNext = hasNext)
    }

    private fun parseErrors(element: JsonElement?): List<GraphQLError>? =
        element?.takeUnless { it is JsonNull }?.jsonArray?.map { el ->
            val obj = el.jsonObject
            val msg = obj["message"]?.jsonPrimitive?.content ?: "Unknown GraphQL error"
            val path = obj["path"]?.takeUnless { it is JsonNull }?.jsonArray?.mapNotNull { fromJsonElement(it) }
            @Suppress("UNCHECKED_CAST")
            val ext = obj["extensions"]?.takeUnless { it is JsonNull }?.let { fromJsonElement(it) as? Map<String, Any?> }
            GraphQLError(message = msg, path = path, extensions = ext)
        }

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is List<*> -> JsonArray(value.map { toJsonElement(it) })
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJsonElement(v) })
        else -> JsonPrimitive(value.toString())
    }

    private fun fromJsonElement(el: JsonElement): Any? = when (el) {
        is JsonNull -> null
        is JsonPrimitive -> if (el.isString) el.content else el.booleanOrNull ?: el.intOrNull ?: el.doubleOrNull ?: el.content
        is JsonArray -> el.map { fromJsonElement(it) }
        is JsonObject -> el.mapValues { (_, v) -> fromJsonElement(v) }
    }
}

fun interface HttpTransport {
    suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String
}

object HttpGraphQLNetwork {
    fun create(
        url: String,
        headers: Map<String, String> = emptyMap(),
        transport: HttpTransport,
    ): Network = Network.create(
        fetchFn = { params, variables ->
            val body = GraphQLJsonCodec.encodeRequest(params, variables)
            val defaultHeaders = mapOf("Content-Type" to "application/json") + headers
            val raw = transport.post(url, defaultHeaders, body)
            GraphQLJsonCodec.decodeResponse(raw)
        },
    )
}
