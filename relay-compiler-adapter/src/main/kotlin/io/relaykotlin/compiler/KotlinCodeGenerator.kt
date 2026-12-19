package io.relaykotlin.compiler

import io.relaykotlin.runtime.query.CatchTo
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
        is ParsedRelayArtifact.SplitOperationArtifact -> generateSplitOperation(artifact.operation, packageName, schema)
    }

    private fun generateSplitOperation(operation: io.relaykotlin.runtime.query.NormalizationOperation, packageName: String, schema: GraphQLSchema?): String =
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
                appendLine("            ${emitNormSelection(sel, schema)},")
            }
            appendLine("        ),")
            appendLine("    )")
            appendLine("}")
        }

    fun generateSchemaTypes(schema: GraphQLSchema, packageName: String): String = buildString {
        appendLine("package $packageName")
        appendLine()
        if (schema.possibleTypes.isNotEmpty()) {
            appendLine("import io.relaykotlin.runtime.query.PossibleTypesRegistry")
            appendLine()
            appendLine("/** Abstract type -> concrete possible types, derived from the schema. */")
            appendLine("object RelayPossibleTypes {")
            appendLine("    val map: Map<String, Set<String>> = mapOf(")
            for ((abstractType, concretes) in schema.possibleTypes.toSortedMap()) {
                appendLine(
                    "        ${quote(abstractType)} to setOf(${concretes.sorted().joinToString(", ") { quote(it) }}),",
                )
            }
            appendLine("    )")
            appendLine()
            appendLine("    fun register() = PossibleTypesRegistry.registerAll(map)")
            appendLine("}")
            appendLine()
        }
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
                    appendLine("        idVariable = ${quoteOrNull(p.idVariable)},")
                    appendLine("    )")
                }
            }
            appendLine("    override val fragment: ReaderFragment = ${emitReaderFragment(fragment, indent = "    ", schema = schema)}")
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
            appendLine("            cacheID = ${quoteOrNull(request.params.cacheID)},")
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
                appendLine("                ${emitNormSelection(sel, schema)},")
            }
            appendLine("            ),")
            appendLine("        ),")
            appendLine("        fragment = ${emitReaderFragment(request.fragment, indent = "        ", schema = schema)},")
            appendLine("    )")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): Data =")
            appendLine("        ${emitParseExpression("Data", request.fragment.type, request.fragment.selections, "raw", schema)}")
            appendLine("}")
        }
    }

    private fun ReaderSelection.isTypenameScalar(): Boolean =
        this is ReaderSelection.ScalarField && name == "__typename" && alias == null

    private fun nullableType(type: String): String =
        if (type.endsWith("?")) type else "$type?"

    private fun nonNullType(type: String): String = type.removeSuffix("?")

    private fun nullableTypeRef(typeRef: GraphQLTypeRef?): GraphQLTypeRef? = when (typeRef) {
        null -> null
        is GraphQLTypeRef.Named -> typeRef.copy(nonNull = false)
        is GraphQLTypeRef.ListType -> typeRef.copy(nonNull = false)
    }

    /** A generated typed property plus its `parseData` constructor argument. */
    private data class TypedField(val prop: String, val parseArg: String, val responseKey: String = "")

    /**
     * Collects typed fields for [selections], unwrapping the directive
     * wrappers that used to drop fields entirely (parity item 03):
     *
     * - `@required` ([ReaderSelection.RequiredField]): non-null property;
     *   `parseData` throws if the value is null (the reader's THROW action
     *   normally fires first on the store path).
     * - `@catch(to: RESULT)`: `RelayResult<T>` property; a reader-produced
     *   [io.relaykotlin.runtime.query.RelayResult] is unwrapped/re-wrapped
     *   around the parsed value, a plain raw value is wrapped in `Ok`, and a
     *   required-field failure becomes `Err`. `@catch(to: NULL)`: nullable
     *   property parsed as a plain value (the reader already nulls failures).
     * - `@client` ([ReaderSelection.ClientExtension]): inner fields are
     *   ordinary typed fields (schema lookup may miss client-only fields,
     *   which then fall back to `Any?` / the linked concrete type).
     * - `@relay_resolver` ([ReaderSelection.RelayResolver]): `Any?` property
     *   (no resolver return-type model yet; see parity item 16).
     * - `@include`/`@skip` ([ReaderSelection.Condition]): nullable property,
     *   absent key parses as null.
     *
     * Pass [nestedClasses] only from data-class emission; parse-expression
     * emission passes null and merely references the same class names.
     */
    private fun collectTypedFields(
        className: String,
        parentType: String,
        selections: List<ReaderSelection>,
        rawVar: String,
        nestedClasses: MutableList<String>?,
        schema: GraphQLSchema?,
        inCondition: Boolean = false,
        required: Boolean = false,
        catchTo: CatchTo? = null,
        fields: MutableList<TypedField> = mutableListOf(),
        spreadNames: MutableList<String> = mutableListOf(),
    ): Pair<List<TypedField>, List<String>> {
        for (sel in selections) {
            when (sel) {
                is ReaderSelection.ScalarField,
                is ReaderSelection.LinkedField,
                is ReaderSelection.RelayResolver,
                -> fields.add(
                    typedLeafField(
                        className, parentType, sel, rawVar, nestedClasses, schema,
                        inCondition, required, catchTo,
                    ),
                )
                is ReaderSelection.FragmentSpread -> spreadNames.add(sel.name)
                is ReaderSelection.InlineFragment -> Unit // handled by sealed hierarchy
                is ReaderSelection.Condition -> collectTypedFields(
                    className, parentType, sel.selections, rawVar, nestedClasses, schema,
                    inCondition = true, required = required, catchTo = catchTo,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.RequiredField -> collectTypedFields(
                    className, parentType, listOf(sel.field), rawVar, nestedClasses, schema,
                    inCondition = inCondition, required = true, catchTo = catchTo,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.CatchField -> collectTypedFields(
                    className, parentType, listOf(sel.field), rawVar, nestedClasses, schema,
                    inCondition = inCondition, required = required, catchTo = sel.to,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.ClientExtension -> collectTypedFields(
                    className, parentType, sel.selections, rawVar, nestedClasses, schema,
                    inCondition = inCondition, required = required, catchTo = catchTo,
                    fields = fields, spreadNames = spreadNames,
                )
            }
        }
        return fields to spreadNames
    }

    private fun typedLeafField(
        className: String,
        parentType: String,
        sel: ReaderSelection,
        rawVar: String,
        nestedClasses: MutableList<String>?,
        schema: GraphQLSchema?,
        inCondition: Boolean,
        required: Boolean,
        catchTo: CatchTo?,
    ): TypedField {
        val responseKey: String
        val baseType: String
        // Parses a value accessed by the given expression (raw map lookup or
        // the inside of a reader-produced RelayResult.Ok).
        val parseValue: (String) -> String
        when (sel) {
            is ReaderSelection.ScalarField -> {
                responseKey = sel.responseKey
                val resolved = schema?.resolveFieldType(parentType, sel.name)
                baseType = resolved?.toKotlinType(schema!!) ?: "Any?"
                // Parse through the nullable type so null stays detectable
                // for @required/@catch instead of defaulting to ""/0/false.
                val parseTypeRef = if (required || catchTo != null || inCondition) {
                    nullableTypeRef(resolved)
                } else {
                    resolved
                }
                parseValue = { access -> emitScalarParseExpr(access, parseTypeRef, schema) }
            }
            is ReaderSelection.LinkedField -> {
                responseKey = sel.responseKey
                val childClassName = "${className}_${sel.responseKey.replaceFirstChar { it.uppercase() }}"
                val childGraphQLType = sel.concreteType
                    ?: (schema?.resolveFieldType(parentType, sel.name) as? GraphQLTypeRef.Named)?.name
                    ?: "Unknown"
                if (nestedClasses != null) {
                    nestedClasses.add(
                        emitDataClass(childClassName, childGraphQLType, sel.selections, nestedClasses, schema),
                    )
                }
                baseType = if (sel.plural) "List<$childClassName?>?" else "$childClassName?"
                val childExpr = emitParseExpression(childClassName, childGraphQLType, sel.selections, "it", schema)
                parseValue = { access ->
                    if (sel.plural) {
                        "($access as? List<Map<String, Any?>?>)?.map { item -> item?.let { $childExpr } }"
                    } else {
                        "($access as? Map<String, Any?>)?.let { $childExpr }"
                    }
                }
            }
            is ReaderSelection.RelayResolver -> {
                responseKey = sel.responseKey
                baseType = "Any?"
                parseValue = { access -> access }
            }
            else -> error("typedLeafField called with non-leaf selection: $sel")
        }

        var type = baseType
        if (required) type = nonNullType(type)
        type = when (catchTo) {
            CatchTo.RESULT -> "RelayResult<$type>"
            CatchTo.NULL -> nullableType(type)
            null -> type
        }
        if (inCondition) type = nullableType(type)

        val rawAccess = "$rawVar[${quote(responseKey)}]"
        // @required only throws when the field is actually selected: inside
        // @include/@skip an absent key is legitimate, and @catch(to: NULL)
        // converts the failure to null instead.
        val requiredThrows = required && catchTo != CatchTo.NULL
        fun parseLeaf(access: String): String {
            val expr = parseValue(access)
            return if (requiredThrows) {
                "($expr) ?: error(${quote("Relay @required field '$responseKey' was null")})"
            } else {
                expr
            }
        }
        var parseExpr = when (catchTo) {
            CatchTo.RESULT ->
                "($rawAccess as? RelayResult<*>)?.let { result -> when (result) { " +
                    "is RelayResult.Ok -> RelayResult.Ok(${parseLeaf("result.value")}); " +
                    "is RelayResult.Err -> result } } " +
                    "?: runCatching { RelayResult.Ok(${parseLeaf(rawAccess)}) } " +
                    ".getOrElse { RelayResult.Err(listOf(it)) }"
            CatchTo.NULL, null -> parseLeaf(rawAccess)
        }
        if (inCondition) {
            parseExpr = "if ($rawVar.containsKey(${quote(responseKey)})) $parseExpr else null"
        }
        return TypedField(
            prop = "val $responseKey: $type",
            parseArg = "$responseKey = $parseExpr",
            responseKey = responseKey,
        )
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

        val (fields, spreadNames) = collectTypedFields(
            className, parentType, selections, rawVar = "raw",
            nestedClasses = nestedClasses, schema = schema,
        )
        val props = fields.map { it.prop }.toMutableList()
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
        val commonSelections = selections.filter {
            it !is ReaderSelection.InlineFragment && !it.isTypenameScalar()
        }
        val (commonFields, _) = collectTypedFields(
            className, parentType, commonSelections, rawVar = "raw",
            nestedClasses = nestedClasses, schema = schema,
        )
        val sb = StringBuilder()
        sb.appendLine("sealed interface $className {")
        sb.appendLine("        val __typename: String")
        for (field in commonFields) {
            sb.appendLine("        ${field.prop}")
        }
        for (inlineFrag in inlineFragments) {
            val (subFields, _) = collectTypedFields(
                className, inlineFrag.type,
                inlineFrag.selections.filter { !it.isTypenameScalar() },
                rawVar = "raw",
                nestedClasses = nestedClasses, schema = schema,
            )
            val subProps = mutableListOf(
                if (isAbstractInlineFragment(inlineFrag, schema)) {
                    "override val __typename: String"
                } else {
                    "override val __typename: String = ${quote(inlineFrag.type)}"
                },
            )
            subProps.addAll(commonFields.map { "override ${it.prop}" })
            subProps.addAll(subFields.map { it.prop })
            sb.appendLine("        data class As${inlineFrag.type}(${subProps.joinToString(", ")}) : $className")
        }
        val unknownProps = mutableListOf("override val __typename: String")
        unknownProps.addAll(commonFields.map { "override ${it.prop}" })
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
            val commonSelections = selections.filter {
                it !is ReaderSelection.InlineFragment && !it.isTypenameScalar()
            }
            val (commonFields, _) = collectTypedFields(
                className, parentType, commonSelections, rawVar,
                nestedClasses = null, schema = schema,
            )
            // Concrete inline fragments first so they win over abstract
            // fragments whose possible types include them.
            val ordered = inlineFragments.sortedBy { isAbstractInlineFragment(it, schema) }
            val branchFields = ordered.associateWith { inlineFrag ->
                collectTypedFields(
                    className, inlineFrag.type,
                    inlineFrag.selections.filter { !it.isTypenameScalar() },
                    rawVar,
                    nestedClasses = null, schema = schema,
                ).first
            }
            val commonKeys = commonFields.map { it.responseKey }.toSet()
            return buildString {
                append("when { ")
                for (inlineFrag in ordered) {
                    val subFields = branchFields.getValue(inlineFrag)
                    val abstract = isAbstractInlineFragment(inlineFrag, schema)
                    val possible = inlineFragmentPossibleTypes(inlineFrag, schema)
                    val typenameCondition = when {
                        !abstract -> "$rawVar[\"__typename\"] == ${quote(inlineFrag.type)}"
                        possible.isNotEmpty() ->
                            "$rawVar[\"__typename\"] in setOf(${possible.sorted().joinToString(", ") { quote(it) }})"
                        inlineFrag.abstractKey != null ->
                            "$rawVar[${quote(inlineFrag.abstractKey!!)}] != null"
                        else -> "false"
                    }
                    // The reader only emits __typename when selected; when it
                    // is absent, a field selected by exactly one branch is
                    // still enough to dispatch to that branch.
                    val otherKeys = branchFields.entries
                        .filter { it.key !== inlineFrag }
                        .flatMap { it.value.map { field -> field.responseKey } }
                        .toSet()
                    val distinctiveKeys = subFields.map { it.responseKey }
                        .filter { it.isNotEmpty() && it !in commonKeys && it !in otherKeys }
                    val condition = if (distinctiveKeys.isEmpty()) {
                        typenameCondition
                    } else {
                        val presence = distinctiveKeys.joinToString(" || ") {
                            "$rawVar.containsKey(${quote(it)})"
                        }
                        "($typenameCondition) || ($rawVar[\"__typename\"] == null && ($presence))"
                    }
                    val args = (
                        if (abstract) {
                            listOf("__typename = ($rawVar[\"__typename\"] as? String) ?: \"\"")
                        } else {
                            emptyList()
                        } + (commonFields + subFields).map { it.parseArg }
                        )
                    append("$condition -> $className.As${inlineFrag.type}(${args.joinToString(", ")}); ")
                }
                val unknownArgs = listOf(
                    "__typename = ($rawVar[\"__typename\"] as? String) ?: \"\"",
                ) + commonFields.map { it.parseArg }
                append("else -> $className.Unknown(${unknownArgs.joinToString(", ")}) }")
            }
        }

        val (fields, spreadNames) = collectTypedFields(
            className, parentType, selections, rawVar,
            nestedClasses = null, schema = schema,
        )
        val args = fields.map { it.parseArg }.toMutableList()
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
            is GraphQLTypeRef.ListType -> {
                val elementExpr = emitScalarParseExpr("item", typeRef.element, schema)
                val mapped = "($rawAccess as? List<*>)?.map { item -> $elementExpr }"
                if (typeRef.nonNull) "$mapped ?: emptyList()" else mapped
            }
        }
    }

    private fun inlineFragmentPossibleTypes(
        sel: ReaderSelection.InlineFragment,
        schema: GraphQLSchema?,
    ): Set<String> = sel.possibleTypes.ifEmpty { schema?.possibleTypes?.get(sel.type) ?: emptySet() }

    private fun isAbstractInlineFragment(
        sel: ReaderSelection.InlineFragment,
        schema: GraphQLSchema?,
    ): Boolean {
        val possible = inlineFragmentPossibleTypes(sel, schema)
        return sel.abstractKey != null ||
            (schema?.isAbstract(sel.type) == true) ||
            (possible.isNotEmpty() && sel.type !in possible)
    }

    private fun emitPossibleTypes(possible: Set<String>): String =
        if (possible.isEmpty()) {
            ""
        } else {
            ", possibleTypes = setOf(${possible.sorted().joinToString(", ") { quote(it) }})"
        }

    private fun emitReaderFragment(fragment: ReaderFragment, indent: String, schema: GraphQLSchema?): String {
        val argDefs = fragment.argumentDefinitions.joinToString(", ") { def ->
            when (def) {
                is ReaderArgumentDefinition.LocalArgument ->
                    "ReaderArgumentDefinition.LocalArgument(${quote(def.name)}, ${emitLiteralValue(def.defaultValue)})"
                is ReaderArgumentDefinition.RootArgument ->
                    "ReaderArgumentDefinition.RootArgument(${quote(def.name)})"
            }
        }
        val sels = fragment.selections.joinToString(", ") { emitReaderSelection(it, schema) }
        return "ReaderFragment(name = ${quote(fragment.name)}, type = ${quote(fragment.type)}, argumentDefinitions = listOf($argDefs), selections = listOf($sels))"
    }

    private fun emitReaderSelection(sel: ReaderSelection, schema: GraphQLSchema?): String = when (sel) {
        is ReaderSelection.ScalarField ->
            "ReaderSelection.ScalarField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)})"
        is ReaderSelection.LinkedField ->
            "ReaderSelection.LinkedField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, plural = ${sel.plural}, concreteType = ${quoteOrNull(sel.concreteType)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema) }}))"
        is ReaderSelection.FragmentSpread ->
            "ReaderSelection.FragmentSpread(name = ${quote(sel.name)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}))"
        is ReaderSelection.InlineFragment ->
            "ReaderSelection.InlineFragment(type = ${quote(sel.type)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema) }}), abstractKey = ${quoteOrNull(sel.abstractKey)}${emitPossibleTypes(inlineFragmentPossibleTypes(sel, schema))})"
        is ReaderSelection.RequiredField ->
            "ReaderSelection.RequiredField(field = ${emitReaderSelection(sel.field, schema)}, action = RequiredAction.${sel.action.name}, path = ${quote(sel.path)})"
        is ReaderSelection.CatchField ->
            "ReaderSelection.CatchField(field = ${emitReaderSelection(sel.field, schema)}, to = CatchTo.${sel.to.name})"
        is ReaderSelection.ClientExtension ->
            "ReaderSelection.ClientExtension(selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema) }}))"
        is ReaderSelection.Condition ->
            "ReaderSelection.Condition(condition = ${quote(sel.condition)}, passingValue = ${sel.passingValue}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema) }}))"
        is ReaderSelection.RelayResolver ->
            "ReaderSelection.RelayResolver(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, fragment = ${sel.fragment?.let { emitReaderFragment(it, indent = "", schema = schema) } ?: "null"}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), resolverFunction = { null })"
    }

    private fun emitReaderArg(arg: ReaderArgument): String = when (arg) {
        is ReaderArgument.Literal -> "ReaderArgument.Literal(${quote(arg.name)}, ${emitLiteralValue(arg.value)})"
        is ReaderArgument.Variable -> "ReaderArgument.Variable(${quote(arg.name)}, ${quote(arg.variableName)})"
    }

    private fun emitNormSelection(sel: NormalizationSelection, schema: GraphQLSchema?): String = when (sel) {
        is NormalizationSelection.ScalarField ->
            "NormalizationSelection.ScalarField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)})"
        is NormalizationSelection.LinkedField ->
            "NormalizationSelection.LinkedField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, plural = ${sel.plural}, concreteType = ${quoteOrNull(sel.concreteType)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema) }}))"
        is NormalizationSelection.LinkedHandle ->
            "NormalizationSelection.LinkedHandle(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), handle = ${quote(sel.handle)}, key = ${quote(sel.key)}, filters = ${sel.filters?.let { f -> "listOf(${f.joinToString(", ") { quote(it) }})" } ?: "null"}, handleArgs = listOf(${sel.handleArgs.joinToString(", ") { emitNormArg(it) }}))"
        is NormalizationSelection.InlineFragment ->
            "NormalizationSelection.InlineFragment(type = ${quote(sel.type)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema) }}), abstractKey = ${quoteOrNull(sel.abstractKey)}${emitPossibleTypes(sel.possibleTypes.ifEmpty { schema?.possibleTypes?.get(sel.type) ?: emptySet() })})"
        is NormalizationSelection.TypeDiscriminator ->
            "NormalizationSelection.TypeDiscriminator(abstractKey = ${quote(sel.abstractKey)})"
        is NormalizationSelection.Condition ->
            "NormalizationSelection.Condition(condition = ${quote(sel.condition)}, passingValue = ${sel.passingValue}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema) }}))"
        is NormalizationSelection.ClientExtension ->
            "NormalizationSelection.ClientExtension(selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema) }}))"
        is NormalizationSelection.ScalarHandle ->
            "NormalizationSelection.ScalarHandle(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), handle = ${quote(sel.handle)}, key = ${quote(sel.key)}, filters = ${sel.filters?.let { f -> "listOf(${f.joinToString(", ") { quote(it) }})" } ?: "null"}, handleArgs = listOf(${sel.handleArgs.joinToString(", ") { emitNormArg(it) }}))"
        is NormalizationSelection.Defer ->
            "NormalizationSelection.Defer(label = ${quote(sel.label)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema) }}))"
        is NormalizationSelection.Stream ->
            "NormalizationSelection.Stream(label = ${quote(sel.label)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema) }}))"
    }

    private fun emitNormArg(arg: NormalizationArgument): String = when (arg) {
        is NormalizationArgument.Literal -> "NormalizationArgument.Literal(${quote(arg.name)}, ${emitLiteralValue(arg.value)})"
        is NormalizationArgument.Variable -> "NormalizationArgument.Variable(${quote(arg.name)}, ${quote(arg.variableName)})"
    }

    private fun emitLiteralValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean, is Int, is Long, is Double -> value.toString()
        is List<*> -> "listOf(${value.joinToString(", ") { emitLiteralValue(it) }})"
        is Map<*, *> -> "mapOf(${value.entries.joinToString(", ") { (k, v) -> "${quote(k.toString())} to ${emitLiteralValue(v)}" }})"
        else -> quote(value.toString())
    }

    private fun quote(s: String): String = "\"" + s
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")
        // Operation text contains $variables; an unescaped $ would start a
        // Kotlin string template in the generated source.
        .replace("$", "\\u0024") + "\""
    private fun quoteOrNull(s: String?): String = s?.let { quote(it) } ?: "null"
}
