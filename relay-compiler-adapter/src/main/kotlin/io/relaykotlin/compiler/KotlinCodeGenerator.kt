package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection

/**
 * Generates type-safe Kotlin source code from parsed Meta `relay-compiler` artifacts,
 * enforcing Relay Data Masking via opaque `FragmentRef` marker interfaces.
 */
object KotlinCodeGenerator {

    fun generate(artifact: ParsedRelayArtifact, packageName: String): String = when (artifact) {
        is ParsedRelayArtifact.RequestArtifact -> generateRequest(artifact.request, packageName)
        is ParsedRelayArtifact.FragmentArtifact -> generateFragment(artifact.fragment, packageName)
    }

    private fun generateFragment(fragment: ReaderFragment, packageName: String): String {
        val name = fragment.name
        val dataClassName = "${name}_Data"
        val keyInterfaceName = "${name}_Key"
        val spreadNames = fragment.selections.filterIsInstance<ReaderSelection.FragmentSpread>().map { it.name }
        val scalarFields = fragment.selections.filterIsInstance<ReaderSelection.ScalarField>()

        return buildString {
            appendLine("package $packageName")
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine("import io.relaykotlin.runtime.store.DataID")
            appendLine()
            appendLine("interface $keyInterfaceName : FragmentRef<$dataClassName>")
            appendLine()
            append("data class $dataClassName(")
            val props = mutableListOf<String>()
            for (field in scalarFields) {
                props.add("val ${field.responseKey}: Any?")
            }
            if (spreadNames.isNotEmpty()) {
                props.add("override val __id: DataID")
                props.add("override val __fragments: Map<String, Map<String, Any?>>")
            }
            append(props.joinToString(", "))
            append(")")
            if (spreadNames.isNotEmpty()) {
                append(" : ")
                append(spreadNames.joinToString(", ") { "${it}_Key" })
            }
            appendLine()
            appendLine()
            appendLine("object $name : RelayFragment<$keyInterfaceName, $dataClassName> {")
            appendLine("    override val fragment: ReaderFragment = ReaderFragment(")
            appendLine("        name = \"$name\",")
            appendLine("        type = \"${fragment.type}\",")
            appendLine("        selections = listOf(")
            for (sel in fragment.selections) {
                appendLine("            ${emitReaderSelection(sel)},")
            }
            appendLine("        ),")
            appendLine("    )")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): $dataClassName = $dataClassName(")
            for (field in scalarFields) {
                appendLine("        ${field.responseKey} = raw[\"${field.responseKey}\"],")
            }
            if (spreadNames.isNotEmpty()) {
                appendLine("        __id = (raw[\"__id\"] as? String) ?: \"\",")
                appendLine("        __fragments = (raw[\"__fragments\"] as? Map<String, Map<String, Any?>>) ?: emptyMap(),")
            }
            appendLine("    )")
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
        val scalarFields = request.fragment.selections.filterIsInstance<ReaderSelection.ScalarField>()
        val spreadNames = request.fragment.selections.filterIsInstance<ReaderSelection.FragmentSpread>().map { it.name }

        return buildString {
            appendLine("package $packageName")
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine("import io.relaykotlin.runtime.store.DataID")
            appendLine()
            appendLine("object $name : $superType<$name.Data> {")
            append("    data class Data(")
            val props = mutableListOf<String>()
            for (field in scalarFields) {
                props.add("val ${field.responseKey}: Any?")
            }
            if (spreadNames.isNotEmpty()) {
                props.add("override val __id: DataID")
                props.add("override val __fragments: Map<String, Map<String, Any?>>")
            }
            append(props.joinToString(", "))
            append(")")
            if (spreadNames.isNotEmpty()) {
                append(" : ")
                append(spreadNames.joinToString(", ") { "${it}_Key" })
            }
            appendLine()
            appendLine()
            appendLine("    override val request: ConcreteRequest = ConcreteRequest(")
            appendLine("        params = RequestParameters(")
            appendLine("            name = \"${request.params.name}\",")
            appendLine("            operationKind = OperationKind.${request.params.operationKind.name},")
            appendLine("            id = ${request.params.id?.let { "\"$it\"" } ?: "null"},")
            appendLine("            text = ${request.params.text?.let { "\"\"\"$it\"\"\"" } ?: "null"},")
            appendLine("        ),")
            appendLine("        operation = NormalizationOperation(name = \"${request.operation.name}\"),")
            appendLine("        fragment = ReaderFragment(")
            appendLine("            name = \"${request.fragment.name}\",")
            appendLine("            type = \"${request.fragment.type}\",")
            appendLine("            selections = listOf(")
            for (sel in request.fragment.selections) {
                appendLine("                ${emitReaderSelection(sel)},")
            }
            appendLine("            ),")
            appendLine("        ),")
            appendLine("    )")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): Data = Data(")
            for (field in scalarFields) {
                appendLine("        ${field.responseKey} = raw[\"${field.responseKey}\"],")
            }
            if (spreadNames.isNotEmpty()) {
                appendLine("        __id = (raw[\"__id\"] as? String) ?: \"\",")
                appendLine("        __fragments = (raw[\"__fragments\"] as? Map<String, Map<String, Any?>>) ?: emptyMap(),")
            }
            appendLine("    )")
            appendLine("}")
        }
    }

    private fun emitReaderSelection(sel: ReaderSelection): String = when (sel) {
        is ReaderSelection.ScalarField ->
            "ReaderSelection.ScalarField(name = \"${sel.name}\", alias = ${sel.alias?.let { "\"$it\"" } ?: "null"})"
        is ReaderSelection.FragmentSpread ->
            "ReaderSelection.FragmentSpread(name = \"${sel.name}\")"
        is ReaderSelection.LinkedField ->
            "ReaderSelection.LinkedField(name = \"${sel.name}\", plural = ${sel.plural})"
        is ReaderSelection.InlineFragment ->
            "ReaderSelection.InlineFragment(type = \"${sel.type}\")"
    }
}
