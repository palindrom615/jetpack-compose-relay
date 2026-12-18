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

    fun generate(artifact: ParsedRelayArtifact, packageName: String): String = when (artifact) {
        is ParsedRelayArtifact.RequestArtifact -> generateRequest(artifact.request, packageName)
        is ParsedRelayArtifact.FragmentArtifact -> generateFragment(artifact.fragment, artifact.refetchMetadata, packageName)
    }

    private fun generateFragment(
        fragment: ReaderFragment,
        refetchMetadata: ParsedRefetchMetadata?,
        packageName: String,
    ): String {
        val name = fragment.name
        val dataClassName = "${name}_Data"
        val keyInterfaceName = "${name}_Key"
        val nestedClasses = mutableListOf<String>()
        val rootClass = emitDataClass(dataClassName, fragment.selections, nestedClasses)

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
            appendLine("        ${emitParseExpression(dataClassName, fragment.selections, "raw")}")
            appendLine("}")
        }
    }

    private fun generateRequest(request: ConcreteRequest, packageName: String): String {
        val name = request.params.name
        val superType = when (request.params.operationKind) {
            OperationKind.QUERY -> "RelayQuery"
            OperationKind.MUTATION -> "RelayMutation"
            OperationKind.SUBSCRIPTION -> "RelaySubscription"
        }
        val nestedClasses = mutableListOf<String>()
        val rootClass = emitDataClass("Data", request.fragment.selections, nestedClasses)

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
            appendLine("        ${emitParseExpression("Data", request.fragment.selections, "raw")}")
            appendLine("}")
        }
    }

    private fun emitDataClass(
        className: String,
        selections: List<ReaderSelection>,
        nestedClasses: MutableList<String>,
    ): String {
        val props = mutableListOf<String>()
        val spreadNames = selections.filterIsInstance<ReaderSelection.FragmentSpread>().map { it.name }

        for (sel in selections) {
            when (sel) {
                is ReaderSelection.ScalarField -> {
                    props.add("val ${sel.responseKey}: Any?")
                }
                is ReaderSelection.LinkedField -> {
                    val childClassName = "${className}_${sel.responseKey.replaceFirstChar { it.uppercase() }}"
                    nestedClasses.add(emitDataClass(childClassName, sel.selections, nestedClasses))
                    val type = if (sel.plural) "List<$childClassName?>?" else "$childClassName?"
                    props.add("val ${sel.responseKey}: $type")
                }
                is ReaderSelection.FragmentSpread -> Unit
                is ReaderSelection.InlineFragment -> Unit
                is ReaderSelection.RequiredField -> Unit
                is ReaderSelection.CatchField -> Unit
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

    private fun emitParseExpression(
        className: String,
        selections: List<ReaderSelection>,
        rawVar: String,
    ): String {
        val args = mutableListOf<String>()
        val spreadNames = selections.filterIsInstance<ReaderSelection.FragmentSpread>().map { it.name }

        for (sel in selections) {
            when (sel) {
                is ReaderSelection.ScalarField -> {
                    args.add("${sel.responseKey} = $rawVar[${quote(sel.responseKey)}]")
                }
                is ReaderSelection.LinkedField -> {
                    val childClassName = "${className}_${sel.responseKey.replaceFirstChar { it.uppercase() }}"
                    val childExpr = emitParseExpression(childClassName, sel.selections, "it")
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
            }
        }
        if (spreadNames.isNotEmpty()) {
            args.add("__id = ($rawVar[\"__id\"] as? String) ?: \"\"")
            args.add("__fragments = ($rawVar[\"__fragments\"] as? Map<String, Map<String, Any?>>) ?: emptyMap()")
        }
        return "$className(${args.joinToString(", ")})"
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
