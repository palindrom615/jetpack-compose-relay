package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationArgument
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderArgument
import io.relaykotlin.runtime.query.ReaderArgumentDefinition
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection

/**
 * Generates production-usable, type-safe Kotlin source code from parsed Meta `relay-compiler`
 * artifacts, including nested [ReaderSelection.LinkedField] data classes, full
 * [NormalizationSelection] trees, and compile-time Relay Data Masking via `FragmentRef`.
 */
object KotlinCodeGenerator {

    fun generate(
        artifact: ParsedRelayArtifact,
        packageName: String,
        schema: GraphQLSchema? = null,
    ): String = when (artifact) {
        is ParsedRelayArtifact.RequestArtifact -> generateRequest(artifact.request, packageName, schema)
        is ParsedRelayArtifact.FragmentArtifact -> generateFragment(artifact.fragment, artifact.refetchMetadata, packageName, schema)
        is ParsedRelayArtifact.SplitOperationArtifact -> generateSplitOperation(artifact.operation, packageName)
    }

    private fun generateSplitOperation(operation: io.relaykotlin.runtime.query.NormalizationOperation, packageName: String): String =
        buildString {
            appendLine("package $packageName")
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine()
            appendLine("object ${operation.name} {")
            appendLine("    val operation: NormalizationOperation = NormalizationOperation(")
            appendLine("        name = ${quote(operation.name)},")
            appendLine("        selections = listOf(")
            for (sel in operation.selections) {
                appendLine("            ${emitNormSelection(sel)},")
            }
            appendLine("        ),")
            appendLine("    )")
            appendLine("}")
        }

    fun generateSchemaTypes(schema: GraphQLSchema, packageName: String): String = buildString {
        appendLine("package $packageName")
        appendLine()
        for ((enumName, values) in schema.enums) {
            appendLine("enum class $enumName {")
            for (v in values) {
                appendLine("    $v,")
            }
            appendLine("    UNKNOWN__;")
            appendLine("    companion object {")
            appendLine("        fun safeValueOf(raw: String?): $enumName = entries.firstOrNull { it.name == raw } ?: UNKNOWN__")
            appendLine("    }")
            appendLine("}")
            appendLine()
        }
        for ((inputName, fields) in schema.inputs) {
            val params = fields.entries.joinToString(", ") { (k, v) ->
                val ktType = v.toKotlinType(schema)
                if (!v.nonNull) "val $k: $ktType = null" else "val $k: $ktType"
            }
            appendLine("data class $inputName($params) {")
            appendLine("    fun toVariablesMap(): Map<String, Any?> = mapOf(")
            for (k in fields.keys) {
                appendLine("        ${quote(k)} to $k,")
            }
            appendLine("    )")
            appendLine("}")
            appendLine()
        }
    }

    private fun generateFragment(
        fragment: ReaderFragment,
        refetchMetadata: ParsedRefetchMetadata?,
        packageName: String,
        schema: GraphQLSchema?,
    ): String {
        val name = fragment.name
        val dataClassName = "${name}_Data"
        val keyInterfaceName = "${name}_Key"
        val nestedClasses = mutableListOf<String>()
        val rootClass = emitDataClass(dataClassName, fragment.type, fragment.selections, nestedClasses, schema)

        val superInterface = when {
            refetchMetadata?.pagination != null -> "RelayPaginationFragment<$keyInterfaceName, $dataClassName>"
            refetchMetadata != null -> "RelayRefetchableFragment<$keyInterfaceName, $dataClassName>"
            else -> "RelayFragment<$keyInterfaceName, $dataClassName>"
        }

        return buildString {
            appendLine("package $packageName")
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine("import io.relaykotlin.runtime.store.DataID")
            appendLine()
            appendLine("interface $keyInterfaceName : FragmentRef<$dataClassName>")
            appendLine()
            for (nested in nestedClasses) {
                appendLine(nested)
            }
            appendLine(rootClass)
            appendLine()
            appendLine("object $name : $superInterface {")
            if (refetchMetadata != null) {
                appendLine("    override val refetchQuery: RelayQuery<*> = ${refetchMetadata.refetchQueryName}")
                val p = refetchMetadata.pagination
                if (p != null) {
                    appendLine("    override val paginationMetadata: PaginationMetadata = PaginationMetadata(")
                    appendLine("        connectionKey = ${quote(p.connectionKey)},")
                    appendLine("        countVariable = ${quote(p.countVariable)},")
                    appendLine("        cursorVariable = ${quote(p.cursorVariable)},")
                    appendLine("        backwardCountVariable = ${quoteOrNull(p.backwardCountVariable)},")
                    appendLine("        backwardCursorVariable = ${quoteOrNull(p.backwardCursorVariable)},")
                    appendLine("        connectionPath = listOf(${p.connectionPath.joinToString(", ") { quote(it) }}),")
                    appendLine("    )")
                }
            }
            appendLine("    override val fragment: ReaderFragment = ${emitReaderFragment(fragment, indent = "    ")}")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): $dataClassName =")
            appendLine("        ${emitParseExpression(dataClassName, fragment.type, fragment.selections, "raw", schema)}")
            appendLine("}")
        }
    }

    private fun generateRequest(
        request: ConcreteRequest,
        packageName: String,
        schema: GraphQLSchema?,
    ): String {
        val name = request.params.name
        val superType = when (request.params.operationKind) {
            OperationKind.QUERY -> "RelayQuery"
            OperationKind.MUTATION -> "RelayMutation"
            OperationKind.SUBSCRIPTION -> "RelaySubscription"
        }
        val nestedClasses = mutableListOf<String>()
        val rootClass = emitDataClass("Data", request.fragment.type, request.fragment.selections, nestedClasses, schema)

        return buildString {
            appendLine("package $packageName")
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine("import io.relaykotlin.runtime.store.DataID")
            appendLine()
            appendLine("object $name : $superType<$name.Data> {")
            for (nested in nestedClasses) {
                appendLine("    $nested")
            }
            appendLine("    $rootClass")
            appendLine()
            appendLine("    override val request: ConcreteRequest = ConcreteRequest(")
            appendLine("        params = RequestParameters(")
            appendLine("            name = ${quote(request.params.name)},")
            appendLine("            operationKind = OperationKind.${request.params.operationKind.name},")
            appendLine("            id = ${quoteOrNull(request.params.id)},")
            appendLine("            text = ${quoteOrNull(request.params.text)},")
            appendLine("        ),")
            appendLine("        operation = NormalizationOperation(")
            appendLine("            name = ${quote(request.operation.name)},")
            appendLine("            argumentDefinitions = listOf(${
                request.operation.argumentDefinitions.joinToString(", ") {
                    "NormalizationArgumentDefinition(${quote(it.name)}, ${emitLiteralValue(it.defaultValue)})"
                }
            }),")
            appendLine("            selections = listOf(")
            for (sel in request.operation.selections) {
                appendLine("                ${emitNormSelection(sel)},")
            }
            appendLine("            ),")
            appendLine("        ),")
            appendLine("        fragment = ${emitReaderFragment(request.fragment, indent = "        ")},")
            appendLine("    )")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): Data =")
            appendLine("        ${emitParseExpression("Data", request.fragment.type, request.fragment.selections, "raw", schema)}")
            appendLine("}")
        }
    }

    private fun emitDataClass(
        className: String,
        parentType: String,
        selections: List<ReaderSelection>,
        nestedClasses: MutableList<String>,
        schema: GraphQLSchema?,
    ): String {
        val inlineFragments = selections.filterIsInstance<ReaderSelection.InlineFragment>()
        if (inlineFragments.isNotEmpty()) {
            return emitPolymorphicSealedHierarchy(className, parentType, selections, inlineFragments, nestedClasses, schema)
        }

        val props = mutableListOf<String>()
        val spreadNames = selections.filterIsInstance<ReaderSelection.FragmentSpread>().map { it.name }

        for (sel in selections) {
            when (sel) {
                is ReaderSelection.ScalarField -> {
                    val ktType = schema?.resolveFieldType(parentType, sel.name)?.toKotlinType(schema) ?: "Any?"
                    props.add("val ${sel.responseKey}: $ktType")
                }
                is ReaderSelection.LinkedField -> {
                    val childClassName = "${className}_${sel.responseKey.replaceFirstChar { it.uppercase() }}"
                    val childGraphQLType = sel.concreteType
                        ?: (schema?.resolveFieldType(parentType, sel.name) as? GraphQLTypeRef.Named)?.name
                        ?: "Unknown"
                    nestedClasses.add(emitDataClass(childClassName, childGraphQLType, sel.selections, nestedClasses, schema))
                    val type = if (sel.plural) "List<$childClassName?>?" else "$childClassName?"
                    props.add("val ${sel.responseKey}: $type")
                }
                is ReaderSelection.FragmentSpread -> Unit
                is ReaderSelection.InlineFragment -> Unit
                is ReaderSelection.RequiredField -> Unit
                is ReaderSelection.CatchField -> Unit
                is ReaderSelection.ClientExtension -> Unit
                is ReaderSelection.RelayResolver -> Unit
            }
        }
        if (spreadNames.isNotEmpty()) {
            props.add("override val __id: DataID")
            props.add("override val __fragments: Map<String, Map<String, Any?>>")
        }

        val superInterfaces = if (spreadNames.isNotEmpty()) {
            " : " + spreadNames.joinToString(", ") { "${it}_Key" }
        } else {
            ""
        }
        return if (props.isEmpty()) {
            "class $className$superInterfaces"
        } else {
            "data class $className(${props.joinToString(", ")})$superInterfaces"
        }
    }

    private fun emitPolymorphicSealedHierarchy(
        className: String,
        parentType: String,
        selections: List<ReaderSelection>,
        inlineFragments: List<ReaderSelection.InlineFragment>,
        nestedClasses: MutableList<String>,
        schema: GraphQLSchema?,
    ): String {
        val commonScalars = selections.filterIsInstance<ReaderSelection.ScalarField>()
        val sb = StringBuilder()
        sb.appendLine("sealed interface $className {")
        sb.appendLine("        val __typename: String")
        for (sf in commonScalars) {
            val ktType = schema?.resolveFieldType(parentType, sf.name)?.toKotlinType(schema) ?: "Any?"
            sb.appendLine("        val ${sf.responseKey}: $ktType")
        }
        for (inlineFrag in inlineFragments) {
            val subProps = mutableListOf("override val __typename: String = ${quote(inlineFrag.type)}")
            for (sf in commonScalars) {
                val ktType = schema?.resolveFieldType(parentType, sf.name)?.toKotlinType(schema) ?: "Any?"
                subProps.add("override val ${sf.responseKey}: $ktType")
            }
            for (subSel in inlineFrag.selections.filterIsInstance<ReaderSelection.ScalarField>()) {
                val ktType = schema?.resolveFieldType(inlineFrag.type, subSel.name)?.toKotlinType(schema) ?: "Any?"
                subProps.add("val ${subSel.responseKey}: $ktType")
            }
            sb.appendLine("        data class As${inlineFrag.type}(${subProps.joinToString(", ")}) : $className")
        }
        val unknownProps = mutableListOf("override val __typename: String")
        for (sf in commonScalars) {
            val ktType = schema?.resolveFieldType(parentType, sf.name)?.toKotlinType(schema) ?: "Any?"
            unknownProps.add("override val ${sf.responseKey}: $ktType")
        }
        sb.appendLine("        data class Unknown(${unknownProps.joinToString(", ")}) : $className")
        sb.append("    }")
        return sb.toString()
    }

    private fun emitParseExpression(
        className: String,
        parentType: String,
        selections: List<ReaderSelection>,
        rawVar: String,
        schema: GraphQLSchema?,
    ): String {
        val inlineFragments = selections.filterIsInstance<ReaderSelection.InlineFragment>()
        if (inlineFragments.isNotEmpty()) {
            val commonScalars = selections.filterIsInstance<ReaderSelection.ScalarField>()
            return buildString {
                append("when ($rawVar[\"__typename\"] as? String) { ")
                for (inlineFrag in inlineFragments) {
                    val args = mutableListOf<String>()
                    for (sf in commonScalars) {
                        val typeRef = schema?.resolveFieldType(parentType, sf.name)
                        args.add("${sf.responseKey} = ${emitScalarParseExpr("$rawVar[${quote(sf.responseKey)}]", typeRef, schema)}")
                    }
                    for (subSel in inlineFrag.selections.filterIsInstance<ReaderSelection.ScalarField>()) {
                        val typeRef = schema?.resolveFieldType(inlineFrag.type, subSel.name)
                        args.add("${subSel.responseKey} = ${emitScalarParseExpr("$rawVar[${quote(subSel.responseKey)}]", typeRef, schema)}")
                    }
                    append("${quote(inlineFrag.type)} -> $className.As${inlineFrag.type}(${args.joinToString(", ")}); ")
                }
                val unknownArgs = mutableListOf("__typename = ($rawVar[\"__typename\"] as? String) ?: \"\"")
                for (sf in commonScalars) {
                    val typeRef = schema?.resolveFieldType(parentType, sf.name)
                    unknownArgs.add("${sf.responseKey} = ${emitScalarParseExpr("$rawVar[${quote(sf.responseKey)}]", typeRef, schema)}")
                }
                append("else -> $className.Unknown(${unknownArgs.joinToString(", ")}) }")
            }
        }

        val args = mutableListOf<String>()
        val spreadNames = selections.filterIsInstance<ReaderSelection.FragmentSpread>().map { it.name }

        for (sel in selections) {
            when (sel) {
                is ReaderSelection.ScalarField -> {
                    val typeRef = schema?.resolveFieldType(parentType, sel.name)
                    val expr = emitScalarParseExpr("$rawVar[${quote(sel.responseKey)}]", typeRef, schema)
                    args.add("${sel.responseKey} = $expr")
                }
                is ReaderSelection.LinkedField -> {
                    val childClassName = "${className}_${sel.responseKey.replaceFirstChar { it.uppercase() }}"
                    val childGraphQLType = sel.concreteType
                        ?: (schema?.resolveFieldType(parentType, sel.name) as? GraphQLTypeRef.Named)?.name
                        ?: "Unknown"
                    val childExpr = emitParseExpression(childClassName, childGraphQLType, sel.selections, "it", schema)
                    if (sel.plural) {
                        args.add("${sel.responseKey} = ($rawVar[${quote(sel.responseKey)}] as? List<Map<String, Any?>?>)?.map { item -> item?.let { $childExpr } }")
                    } else {
                        args.add("${sel.responseKey} = ($rawVar[${quote(sel.responseKey)}] as? Map<String, Any?>)?.let { $childExpr }")
                    }
                }
                is ReaderSelection.FragmentSpread -> Unit
                is ReaderSelection.InlineFragment -> Unit
                is ReaderSelection.RequiredField -> Unit
                is ReaderSelection.CatchField -> Unit
                is ReaderSelection.ClientExtension -> Unit
                is ReaderSelection.RelayResolver -> Unit
            }
        }
        if (spreadNames.isNotEmpty()) {
            args.add("__id = ($rawVar[\"__id\"] as? String) ?: \"\"")
            args.add("__fragments = ($rawVar[\"__fragments\"] as? Map<String, Map<String, Any?>>) ?: emptyMap()")
        }
        return "$className(${args.joinToString(", ")})"
    }

    private fun emitScalarParseExpr(rawAccess: String, typeRef: GraphQLTypeRef?, schema: GraphQLSchema?): String {
        if (typeRef == null || schema == null) return rawAccess
        return when (typeRef) {
            is GraphQLTypeRef.Named -> when (typeRef.name) {
                "ID", "String" -> if (typeRef.nonNull) "($rawAccess as? String) ?: \"\"" else "$rawAccess as? String"
                "Int" -> if (typeRef.nonNull) "($rawAccess as? Number)?.toInt() ?: 0" else "($rawAccess as? Number)?.toInt()"
                "Float" -> if (typeRef.nonNull) "($rawAccess as? Number)?.toDouble() ?: 0.0" else "($rawAccess as? Number)?.toDouble()"
                "Boolean" -> if (typeRef.nonNull) "($rawAccess as? Boolean) ?: false" else "$rawAccess as? Boolean"
                else -> if (schema.enums.containsKey(typeRef.name)) {
                    "${typeRef.name}.safeValueOf($rawAccess as? String)"
                } else {
                    rawAccess
                }
            }
            is GraphQLTypeRef.ListType -> rawAccess
        }
    }

    private fun emitReaderFragment(fragment: ReaderFragment, indent: String): String {
        val argDefs = fragment.argumentDefinitions.joinToString(", ") { def ->
            when (def) {
                is ReaderArgumentDefinition.LocalArgument ->
                    "ReaderArgumentDefinition.LocalArgument(${quote(def.name)}, ${emitLiteralValue(def.defaultValue)})"
                is ReaderArgumentDefinition.RootArgument ->
                    "ReaderArgumentDefinition.RootArgument(${quote(def.name)})"
            }
        }
        val sels = fragment.selections.joinToString(", ") { emitReaderSelection(it) }
        return "ReaderFragment(name = ${quote(fragment.name)}, type = ${quote(fragment.type)}, argumentDefinitions = listOf($argDefs), selections = listOf($sels))"
    }

    private fun emitReaderSelection(sel: ReaderSelection): String = when (sel) {
        is ReaderSelection.ScalarField ->
            "ReaderSelection.ScalarField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)})"
        is ReaderSelection.LinkedField ->
            "ReaderSelection.LinkedField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, plural = ${sel.plural}, concreteType = ${quoteOrNull(sel.concreteType)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it) }}))"
        is ReaderSelection.FragmentSpread ->
            "ReaderSelection.FragmentSpread(name = ${quote(sel.name)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}))"
        is ReaderSelection.InlineFragment ->
            "ReaderSelection.InlineFragment(type = ${quote(sel.type)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it) }}))"
        is ReaderSelection.RequiredField ->
            "ReaderSelection.RequiredField(field = ${emitReaderSelection(sel.field)}, action = RequiredAction.${sel.action.name}, path = ${quote(sel.path)})"
        is ReaderSelection.CatchField ->
            "ReaderSelection.CatchField(field = ${emitReaderSelection(sel.field)}, to = CatchTo.${sel.to.name})"
        is ReaderSelection.ClientExtension ->
            "ReaderSelection.ClientExtension(selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it) }}))"
        is ReaderSelection.RelayResolver ->
            "ReaderSelection.RelayResolver(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, resolverFunction = { null })"
    }

    private fun emitReaderArg(arg: ReaderArgument): String = when (arg) {
        is ReaderArgument.Literal -> "ReaderArgument.Literal(${quote(arg.name)}, ${emitLiteralValue(arg.value)})"
        is ReaderArgument.Variable -> "ReaderArgument.Variable(${quote(arg.name)}, ${quote(arg.variableName)})"
    }

    private fun emitNormSelection(sel: NormalizationSelection): String = when (sel) {
        is NormalizationSelection.ScalarField ->
            "NormalizationSelection.ScalarField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)})"
        is NormalizationSelection.LinkedField ->
            "NormalizationSelection.LinkedField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, plural = ${sel.plural}, concreteType = ${quoteOrNull(sel.concreteType)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it) }}))"
        is NormalizationSelection.LinkedHandle ->
            "NormalizationSelection.LinkedHandle(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), handle = ${quote(sel.handle)}, key = ${quote(sel.key)}, filters = ${sel.filters?.let { f -> "listOf(${f.joinToString(", ") { quote(it) }})" } ?: "null"})"
        is NormalizationSelection.InlineFragment ->
            "NormalizationSelection.InlineFragment(type = ${quote(sel.type)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it) }}))"
        is NormalizationSelection.Condition ->
            "NormalizationSelection.Condition(condition = ${quote(sel.condition)}, passingValue = ${sel.passingValue}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it) }}))"
        is NormalizationSelection.ClientExtension ->
            "NormalizationSelection.ClientExtension(selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it) }}))"
        is NormalizationSelection.ScalarHandle ->
            "NormalizationSelection.ScalarHandle(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), handle = ${quote(sel.handle)}, key = ${quote(sel.key)}, filters = ${sel.filters?.let { f -> "listOf(${f.joinToString(", ") { quote(it) }})" } ?: "null"})"
        is NormalizationSelection.Defer ->
            "NormalizationSelection.Defer(label = ${quote(sel.label)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it) }}))"
        is NormalizationSelection.Stream ->
            "NormalizationSelection.Stream(label = ${quote(sel.label)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it) }}))"
    }

    private fun emitNormArg(arg: NormalizationArgument): String = when (arg) {
        is NormalizationArgument.Literal -> "NormalizationArgument.Literal(${quote(arg.name)}, ${emitLiteralValue(arg.value)})"
        is NormalizationArgument.Variable -> "NormalizationArgument.Variable(${quote(arg.name)}, ${quote(arg.variableName)})"
    }

    private fun emitLiteralValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean, is Int, is Long, is Double -> value.toString()
        else -> quote(value.toString())
    }

    private fun quote(s: String): String = "\"${s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")}\""
    private fun quoteOrNull(s: String?): String = s?.let { quote(it) } ?: "null"
}
