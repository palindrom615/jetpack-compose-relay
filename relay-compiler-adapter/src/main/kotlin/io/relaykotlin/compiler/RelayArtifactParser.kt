package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.CatchTo
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationArgument
import io.relaykotlin.runtime.query.NormalizationArgumentDefinition
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.PaginationMetadata
import io.relaykotlin.runtime.query.ReaderArgument
import io.relaykotlin.runtime.query.ReaderArgumentDefinition
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.query.RequiredAction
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class ParsedRefetchMetadata(
    val refetchQueryName: String,
    val pagination: PaginationMetadata? = null,
)

sealed interface ParsedRelayArtifact {
    data class RequestArtifact(val request: ConcreteRequest) : ParsedRelayArtifact
    data class FragmentArtifact(
        val fragment: ReaderFragment,
        val refetchMetadata: ParsedRefetchMetadata? = null,
        val isPlural: Boolean = false,
        val isInline: Boolean = false,
    ) : ParsedRelayArtifact
    data class SplitOperationArtifact(val operation: NormalizationOperation) : ParsedRelayArtifact
}

/**
 * Parses Meta `relay-compiler` (Rust) JSON or JS (`module.exports = ...`) artifacts
 * into `relay-runtime` AST models ([ConcreteRequest] / [ReaderFragment]).
 */
object RelayArtifactParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(content: String): ParsedRelayArtifact {
        val jsonText = extractJsonObject(content)
        val root = json.parseToJsonElement(jsonText).jsonObject
        val kind = root["kind"]?.jsonPrimitive?.content
            ?: error("Relay artifact missing 'kind' field")

        return when (kind) {
            "Request" -> ParsedRelayArtifact.RequestArtifact(parseConcreteRequest(root))
            "Fragment" -> {
                val meta = root["metadata"]?.takeUnless { it is JsonNull }?.jsonObject
                ParsedRelayArtifact.FragmentArtifact(
                    fragment = parseReaderFragment(root),
                    refetchMetadata = parseRefetchMetadata(meta),
                    isPlural = meta?.get("plural")?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false,
                    isInline = meta?.get("inline")?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false,
                )
            }
            "SplitOperation" -> ParsedRelayArtifact.SplitOperationArtifact(parseNormalizationOperation(root))
            else -> error("Unsupported Relay artifact kind: $kind")
        }
    }

    /**
     * Extracts the JSON object from either raw JSON or a `relay-compiler` JS artifact.
     */
    internal fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) return trimmed
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            return trimmed.substring(firstBrace, lastBrace + 1)
        }
        error("Could not extract JSON AST from Relay artifact")
    }

    private fun parseConcreteRequest(obj: JsonObject): ConcreteRequest {
        val paramsObj = obj["params"]!!.jsonObject
        val kindStr = paramsObj["operationKind"]?.jsonPrimitive?.content ?: "query"
        val opKind = when (kindStr.lowercase()) {
            "query" -> OperationKind.QUERY
            "mutation" -> OperationKind.MUTATION
            "subscription" -> OperationKind.SUBSCRIPTION
            else -> error("Unknown operationKind: $kindStr")
        }
        val params = RequestParameters(
            name = paramsObj["name"]!!.jsonPrimitive.content,
            operationKind = opKind,
            id = paramsObj["id"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
            text = paramsObj["text"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
        )
        val operation = parseNormalizationOperation(obj["operation"]!!.jsonObject)
        val fragment = parseReaderFragment(obj["fragment"]!!.jsonObject)
        return ConcreteRequest(params = params, operation = operation, fragment = fragment)
    }

    private fun parseReaderFragment(obj: JsonObject): ReaderFragment {
        val name = obj["name"]!!.jsonPrimitive.content
        val type = obj["type"]?.jsonPrimitive?.content ?: "Query"
        val argDefs = obj["argumentDefinitions"]?.jsonArray?.map { el ->
            val a = el.jsonObject
            val argName = a["name"]!!.jsonPrimitive.content
            when (a["kind"]?.jsonPrimitive?.content) {
                "LocalArgument" -> ReaderArgumentDefinition.LocalArgument(
                    name = argName,
                    defaultValue = a["defaultValue"]?.toKotlinValue(),
                )
                else -> ReaderArgumentDefinition.RootArgument(name = argName)
            }
        } ?: emptyList()

        val selections = obj["selections"]?.jsonArray?.mapNotNull { parseReaderSelection(it.jsonObject) }
            ?: emptyList()

        return ReaderFragment(
            name = name,
            type = type,
            argumentDefinitions = argDefs,
            selections = selections,
        )
    }

    private fun parseReaderSelection(obj: JsonObject): ReaderSelection? {
        return when (obj["kind"]?.jsonPrimitive?.content) {
            "ScalarField" -> ReaderSelection.ScalarField(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseReaderArg(it.jsonObject) } ?: emptyList(),
                storageKey = obj["storageKey"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
            )
            "LinkedField" -> ReaderSelection.LinkedField(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseReaderArg(it.jsonObject) } ?: emptyList(),
                storageKey = obj["storageKey"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                plural = obj["plural"]?.jsonPrimitive?.booleanOrNull ?: false,
                concreteType = obj["concreteType"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseReaderSelection(it.jsonObject) } ?: emptyList(),
            )
            "FragmentSpread" -> ReaderSelection.FragmentSpread(
                name = obj["name"]!!.jsonPrimitive.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseReaderArg(it.jsonObject) } ?: emptyList(),
            )
            "InlineFragment" -> ReaderSelection.InlineFragment(
                type = obj["type"]!!.jsonPrimitive.content,
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseReaderSelection(it.jsonObject) } ?: emptyList(),
            )
            "RequiredField" -> {
                val inner = parseReaderSelection(obj["field"]!!.jsonObject) ?: return null
                val action = when (obj["action"]?.jsonPrimitive?.content?.uppercase()) {
                    "THROW" -> RequiredAction.THROW
                    "LOG" -> RequiredAction.LOG
                    else -> RequiredAction.NONE
                }
                ReaderSelection.RequiredField(
                    field = inner,
                    action = action,
                    path = obj["path"]?.jsonPrimitive?.content ?: "",
                )
            }
            "CatchField" -> {
                val inner = parseReaderSelection(obj["field"]!!.jsonObject) ?: return null
                val to = when (obj["to"]?.jsonPrimitive?.content?.uppercase()) {
                    "NULL" -> CatchTo.NULL
                    else -> CatchTo.RESULT
                }
                ReaderSelection.CatchField(field = inner, to = to)
            }
            "ClientExtension" -> ReaderSelection.ClientExtension(
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseReaderSelection(it.jsonObject) } ?: emptyList(),
            )
            "RelayResolver" -> ReaderSelection.RelayResolver(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                fragment = obj["fragment"]?.takeUnless { it is JsonNull }?.jsonObject
                    ?.let { parseReaderFragment(it) },
                // No resolver registration model yet (parity item 16): the
                // selection and its typed field are preserved, the function
                // is a stub returning null until registration lands.
                resolverFunction = { null },
            )
            "Condition" -> ReaderSelection.Condition(
                condition = obj["condition"]!!.jsonPrimitive.content,
                passingValue = obj["passingValue"]!!.jsonPrimitive.boolean,
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseReaderSelection(it.jsonObject) } ?: emptyList(),
            )
            else -> null
        }
    }

    private fun parseRefetchMetadata(metadata: JsonObject?): ParsedRefetchMetadata? {
        val refetch = metadata?.get("refetch")?.takeUnless { it is JsonNull }?.jsonObject ?: return null
        val opName = refetch["operation"]?.jsonPrimitive?.content
            ?.removeSuffix(".graphql")
            ?: return null
        val connObj = refetch["connection"]?.takeUnless { it is JsonNull }?.jsonObject
        val pagination = if (connObj != null) {
            val path = connObj["path"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
            val forward = connObj["forward"]?.takeUnless { it is JsonNull }?.jsonObject
            val backward = connObj["backward"]?.takeUnless { it is JsonNull }?.jsonObject
            PaginationMetadata(
                connectionKey = connObj["key"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content ?: path.joinToString("_"),
                countVariable = forward?.get("count")?.jsonPrimitive?.content ?: "count",
                cursorVariable = forward?.get("cursor")?.jsonPrimitive?.content ?: "cursor",
                backwardCountVariable = backward?.get("count")?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                backwardCursorVariable = backward?.get("cursor")?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                connectionPath = path,
            )
        } else {
            null
        }
        return ParsedRefetchMetadata(refetchQueryName = opName, pagination = pagination)
    }

    private fun parseReaderArg(obj: JsonObject): ReaderArgument {
        val name = obj["name"]!!.jsonPrimitive.content
        return when (obj["kind"]?.jsonPrimitive?.content) {
            "Variable" -> ReaderArgument.Variable(
                name = name,
                variableName = obj["variableName"]!!.jsonPrimitive.content,
            )
            else -> ReaderArgument.Literal(
                name = name,
                value = obj["value"]?.toKotlinValue(),
            )
        }
    }

    private fun parseNormalizationOperation(obj: JsonObject): NormalizationOperation {
        val name = obj["name"]!!.jsonPrimitive.content
        val argDefs = obj["argumentDefinitions"]?.jsonArray?.map { el ->
            val a = el.jsonObject
            NormalizationArgumentDefinition(
                name = a["name"]!!.jsonPrimitive.content,
                defaultValue = a["defaultValue"]?.toKotlinValue(),
            )
        } ?: emptyList()

        val selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) }
            ?: emptyList()

        return NormalizationOperation(
            name = name,
            argumentDefinitions = argDefs,
            selections = selections,
        )
    }

    private fun parseNormSelection(obj: JsonObject): NormalizationSelection? {
        return when (obj["kind"]?.jsonPrimitive?.content) {
            "ScalarField" -> NormalizationSelection.ScalarField(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseNormArg(it.jsonObject) } ?: emptyList(),
                storageKey = obj["storageKey"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
            )
            "LinkedField" -> NormalizationSelection.LinkedField(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseNormArg(it.jsonObject) } ?: emptyList(),
                storageKey = obj["storageKey"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                plural = obj["plural"]?.jsonPrimitive?.booleanOrNull ?: false,
                concreteType = obj["concreteType"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) } ?: emptyList(),
            )
            "LinkedHandle" -> NormalizationSelection.LinkedHandle(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseNormArg(it.jsonObject) } ?: emptyList(),
                handle = obj["handle"]!!.jsonPrimitive.content,
                key = obj["key"]!!.jsonPrimitive.content,
                filters = obj["filters"]?.takeUnless { it is JsonNull }?.jsonArray?.map { it.jsonPrimitive.content },
            )
            "InlineFragment" -> NormalizationSelection.InlineFragment(
                type = obj["type"]!!.jsonPrimitive.content,
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) } ?: emptyList(),
            )
            "Condition" -> NormalizationSelection.Condition(
                condition = obj["condition"]!!.jsonPrimitive.content,
                passingValue = obj["passingValue"]!!.jsonPrimitive.boolean,
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) } ?: emptyList(),
            )
            "ClientExtension" -> NormalizationSelection.ClientExtension(
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) } ?: emptyList(),
            )
            "ScalarHandle" -> NormalizationSelection.ScalarHandle(
                name = obj["name"]!!.jsonPrimitive.content,
                alias = obj["alias"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content,
                args = obj["args"]?.takeUnless { it is JsonNull }?.jsonArray?.map { parseNormArg(it.jsonObject) } ?: emptyList(),
                handle = obj["handle"]!!.jsonPrimitive.content,
                key = obj["key"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content ?: "",
                filters = obj["filters"]?.takeUnless { it is JsonNull }?.jsonArray?.map { it.jsonPrimitive.content },
            )
            "Defer" -> NormalizationSelection.Defer(
                label = obj["label"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content ?: "",
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) } ?: emptyList(),
            )
            "Stream" -> NormalizationSelection.Stream(
                label = obj["label"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content ?: "",
                selections = obj["selections"]?.jsonArray?.mapNotNull { parseNormSelection(it.jsonObject) } ?: emptyList(),
            )
            else -> null
        }
    }

    private fun parseNormArg(obj: JsonObject): NormalizationArgument {
        val name = obj["name"]!!.jsonPrimitive.content
        return when (obj["kind"]?.jsonPrimitive?.content) {
            "Variable" -> NormalizationArgument.Variable(
                name = name,
                variableName = obj["variableName"]!!.jsonPrimitive.content,
            )
            else -> NormalizationArgument.Literal(
                name = name,
                value = obj["value"]?.toKotlinValue(),
            )
        }
    }

    private fun JsonElement.toKotlinValue(): Any? = when (this) {
        is JsonNull -> null
        is JsonPrimitive -> {
            if (isString) content
            else booleanOrNull ?: intOrNull ?: doubleOrNull ?: content
        }
        is JsonArray -> map { it.toKotlinValue() }
        is JsonObject -> mapValues { (_, v) -> v.toKotlinValue() }
    }
}
