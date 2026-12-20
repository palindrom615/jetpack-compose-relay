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
public object KotlinCodeGenerator {

    public fun generate(
        artifact: ParsedRelayArtifact,
        packageName: String,
        schema: GraphQLSchema? = null,
        /**
         * `@inline` fragment definitions synthesized from
         * `InlineDataFragmentSpread`s across the artifact set (the
         * InlineDataFragment artifact itself carries only a name).
         * [RelayCompilerRunner] builds this map automatically.
         */
        inlineFragments: Map<String, ReaderFragment> = emptyMap(),
    ): String = when (artifact) {
        is ParsedRelayArtifact.RequestArtifact -> generateRequest(artifact.request, packageName, schema)
        is ParsedRelayArtifact.FragmentArtifact -> generateFragment(artifact.fragment, artifact.refetchMetadata, packageName, schema)
        is ParsedRelayArtifact.SplitOperationArtifact -> generateSplitOperation(artifact.operation, packageName, schema)
        is ParsedRelayArtifact.InlineDataFragmentArtifact -> generateFragment(
            // Fail fast (loop5 L5-11): the InlineDataFragment artifact
            // carries only a name; without a synthesized definition from
            // an InlineDataFragmentSpread in the generated set, the old
            // behavior silently emitted an empty Query fragment whose
            // Data type had no fields. The runner path (whole directory)
            // always synthesizes it; direct generate() callers must pass
            // inlineFragments.
            inlineFragments[artifact.name] ?: error(
                "@inline fragment '${artifact.name}' has no synthesized definition: " +
                    "generate the whole artifact directory via RelayCompilerRunner " +
                    "(which recovers @inline definitions from spread sites) or pass " +
                    "inlineFragments to KotlinCodeGenerator.generate",
            ),
            refetchMetadata = null,
            packageName = packageName,
            schema = schema,
        )
    }

    private fun generateSplitOperation(operation: io.relaykotlin.runtime.query.NormalizationOperation, packageName: String, schema: GraphQLSchema?): String =
        buildString {
            appendLine(packageLine(packageName))
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine()
            appendLine("object ${kotlinIdentifier(operation.name)} {")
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

    public fun generateSchemaTypes(schema: GraphQLSchema, packageName: String): String = buildString {
        appendLine(packageLine(packageName))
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
            val fallback = unknownEnumValueName(values)
            appendLine("enum class ${kotlinIdentifier(enumName)} {")
            for (v in values) {
                appendLine("    ${kotlinIdentifier(v)},")
            }
            appendLine("    $fallback;")
            appendLine("    companion object {")
            appendLine(
                "        fun safeValueOf(raw: String?): ${kotlinIdentifier(enumName)} = " +
                    "entries.firstOrNull { it.name == raw } ?: $fallback",
            )
            appendLine("    }")
            appendLine("}")
            appendLine()
        }
        for ((inputName, fields) in schema.inputs) {
            val params = fields.entries.joinToString(", ") { (k, v) ->
                val ktType = v.toKotlinType(schema)
                val sdlDefault = schema.inputDefaults[inputName]?.get(k)
                when {
                    // SDL default (e.g. `limit: Int = 10`) becomes the
                    // Kotlin default so toVariablesMap() does not send an
                    // explicit null over the server-side default.
                    sdlDefault != null ->
                        "val ${kotlinIdentifier(k)}: $ktType = ${emitDefaultValue(sdlDefault, v, schema)}"
                    !v.nonNull -> "val ${kotlinIdentifier(k)}: $ktType = null"
                    else -> "val ${kotlinIdentifier(k)}: $ktType"
                }
            }
            appendLine("data class ${kotlinIdentifier(inputName)}($params) {")
            appendLine("    fun toVariablesMap(): Map<String, Any?> = mapOf(")
            for ((k, v) in fields) {
                // Enum/input/list field values must be converted to their
                // wire form (enum name, nested map), not passed through raw.
                appendLine("        ${quote(k)} to ${convertValueExpr(kotlinIdentifier(k), v, schema)},")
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
        // ResolverData classes are namespaced per artifact (loop4 L4-3):
        // two artifacts in one package returning the same GraphQL type
        // must not redeclare a shared top-level `<Type>_ResolverData`.
        nestedClasses.addAll(collectResolverDataClasses(fragment.selections, fragment.type, name, schema))
        val rootClass = emitDataClass(dataClassName, fragment.type, fragment.selections, nestedClasses, schema, name)

        val superInterface = when {
            refetchMetadata?.pagination != null -> "RelayPaginationFragment<$keyInterfaceName, $dataClassName>"
            refetchMetadata != null -> "RelayRefetchableFragment<$keyInterfaceName, $dataClassName>"
            else -> "RelayFragment<$keyInterfaceName, $dataClassName>"
        }

        return buildString {
            appendLine(packageLine(packageName))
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
            appendLine("object ${kotlinIdentifier(name)} : $superInterface {")
            if (refetchMetadata != null) {
                appendLine("    override val refetchQuery: RelayQuery<*> = ${kotlinIdentifier(refetchMetadata.refetchQueryName)}")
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
            emitFragmentVariables(fragment)?.let { appendLine(it) }
            appendLine("    override val fragment: ReaderFragment = ${emitReaderFragment(fragment, indent = "    ", schema = schema)}")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): $dataClassName =")
            appendLine("        ${emitParseExpression(dataClassName, fragment.type, fragment.selections, "raw", schema, name)}")
            emitResolverRegistrationHelpers(fragment.selections, fragment.type, schema, name)
                .forEach { appendLine(it) }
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
        nestedClasses.addAll(
            collectResolverDataClasses(request.fragment.selections, request.fragment.type, name, schema),
        )
        val rootClass = emitDataClass("Data", request.fragment.type, request.fragment.selections, nestedClasses, schema, name)

        return buildString {
            appendLine(packageLine(packageName))
            appendLine()
            appendLine("import io.relaykotlin.runtime.query.*")
            appendLine("import io.relaykotlin.runtime.store.DataID")
            appendLine()
            appendLine("object ${kotlinIdentifier(name)} : $superType<${kotlinIdentifier(name)}.Data> {")
            for (nested in nestedClasses) {
                appendLine("    $nested")
            }
            appendLine("    $rootClass")
            emitRequestVariables(request, schema)?.let { appendLine(it) }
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
                appendLine("                ${emitNormSelection(sel, schema, request.fragment.type)},")
            }
            appendLine("            ),")
            appendLine("        ),")
            appendLine("        fragment = ${emitReaderFragment(request.fragment, indent = "        ", schema = schema)},")
            appendLine("    )")
            appendLine()
            appendLine("    @Suppress(\"UNCHECKED_CAST\")")
            appendLine("    override fun parseData(raw: Map<String, Any?>): Data =")
            appendLine("        ${emitParseExpression("Data", request.fragment.type, request.fragment.selections, "raw", schema, name)}")
            emitResolverRegistrationHelpers(request.fragment.selections, request.fragment.type, schema, name)
                .forEach { appendLine(it) }
            appendLine("}")
        }
    }

    /** A Relay Resolver selection plus the GraphQL type it is selected on. */
    private data class FoundResolver(val parent: String, val sel: ReaderSelection.RelayResolver)

    /**
     * Every Relay Resolver selection reachable from [selections], tracking
     * the parent GraphQL type through linked fields (unwrapping nested
     * lists), inline fragments, and the directive wrappers. Fragment
     * spreads are not walked: the spread fragment's own artifact carries
     * its fields, helpers, and ResolverData classes.
     */
    private fun findRelayResolvers(
        selections: List<ReaderSelection>,
        parentType: String,
        schema: GraphQLSchema?,
    ): List<FoundResolver> {
        val found = mutableListOf<FoundResolver>()
        fun walk(sels: List<ReaderSelection>, parent: String) {
            for (sel in sels) {
                when (sel) {
                    is ReaderSelection.RelayResolver -> found.add(FoundResolver(parent, sel))
                    is ReaderSelection.LinkedField -> {
                        val child = sel.concreteType
                            ?: baseTypeName(schema?.resolveFieldType(parent, sel.name))
                            ?: parent
                        walk(sel.selections, child)
                    }
                    is ReaderSelection.InlineFragment -> walk(sel.selections, sel.type)
                    is ReaderSelection.Condition -> walk(sel.selections, parent)
                    is ReaderSelection.ClientExtension -> walk(sel.selections, parent)
                    is ReaderSelection.InlineDataFragmentSpread -> walk(sel.selections, parent)
                    is ReaderSelection.RequiredField -> walk(listOf(sel.field), parent)
                    is ReaderSelection.CatchField -> walk(listOf(sel.field), parent)
                    else -> Unit
                }
            }
        }
        walk(selections, parentType)
        return found
    }

    /**
     * Typed `register<Field>Resolver` helpers for every Relay Resolver
     * selection reachable from [selections] (parity item 16). The dep
     * parameter is the root fragment's typed Data (parsed via the generated
     * fragment object in the same package) and the return type comes from
     * the `@relayField` docblock type merged into [schema]; both degrade to
     * untyped maps/`Any?` when unknown. Object return types resolve to the
     * same per-artifact namespaced ResolverData class that
     * [collectResolverDataClasses] emits and `parseData` parses into.
     */
    private fun emitResolverRegistrationHelpers(
        selections: List<ReaderSelection>,
        parentType: String,
        schema: GraphQLSchema?,
        resolverNamespace: String,
    ): List<String> {
        val found = findRelayResolvers(selections, parentType, schema)
        if (found.isEmpty()) return emptyList()
        val distinct = found.distinctBy { it.parent to it.sel.name }
        val nameCounts = distinct.groupingBy { it.sel.name }.eachCount()
        return distinct.flatMap { (parent, sel) ->
            val suffix = if ((nameCounts[sel.name] ?: 0) > 1) {
                parent.replaceFirstChar { it.uppercase() }
            } else {
                ""
            }
            val fnName = "register${sel.name.replaceFirstChar { it.uppercase() }}${suffix}Resolver"
            val resolved = schema?.resolveFieldType(parent, sel.name)
            val returnType = if (resolved != null && schema != null) {
                resolverReturnKotlinType(resolved, schema, resolverNamespace)
            } else {
                "Any?"
            }
            val depType = sel.fragmentName?.let { "${it}_Data?" } ?: "Map<String, Any?>?"
            val depExpr = sel.fragmentName?.let {
                "dep?.let { raw -> ${kotlinIdentifier(it)}.parseData(raw) }"
            } ?: "dep"
            listOf(
                "",
                "    /** Registers the `$parent.${sel.name}` Relay Resolver implementation. */",
                "    fun $fnName(",
                "        registry: io.relaykotlin.runtime.store.RelayResolverRegistry,",
                "        resolver: (dep: $depType, args: Map<String, Any?>) -> $returnType,",
                "    ) {",
                "        registry.register(${quote(parent)}, ${quote(sel.name)}) { dep, args ->",
                "            resolver($depExpr, args)",
                "        }",
                "    }",
            )
        }
    }

    /** True for GraphQL object/interface/union types (not scalars/enums/inputs). */
    private fun isResolverObjectType(typeName: String, schema: GraphQLSchema): Boolean =
        schema.types.containsKey(typeName) &&
            !schema.enums.containsKey(typeName) &&
            !schema.inputs.containsKey(typeName)

    /**
     * Per-artifact ResolverData class name (loop4 L4-3). Namespacing by
     * artifact name means two artifacts generated into one package that
     * return the same GraphQL type emit distinct classes instead of a
     * redeclaration; the trade-off is that the types are not identical
     * across artifacts (same as generated fragment `Data` classes).
     */
    private fun resolverDataClassName(namespace: String, typeName: String): String =
        kotlinIdentifier("${namespace}_${typeName}_ResolverData")

    private fun resolverReturnKotlinType(
        resolved: GraphQLTypeRef,
        schema: GraphQLSchema,
        resolverNamespace: String,
    ): String {
        return when (resolved) {
            is GraphQLTypeRef.Named -> {
                if (isResolverObjectType(resolved.name, schema)) {
                    val cls = resolverDataClassName(resolverNamespace, resolved.name)
                    if (resolved.nonNull) cls else "$cls?"
                } else {
                    resolved.toKotlinType(schema)
                }
            }
            is GraphQLTypeRef.ListType -> {
                val elem = resolverReturnKotlinType(resolved.element, schema, resolverNamespace)
                if (resolved.nonNull) "List<$elem>" else "List<$elem>?"
            }
        }
    }

    /**
     * Fields exposed on a ResolverData class for [typeName]: the type's
     * schema fields merged over inherited interface fields (partial SDL
     * may omit the repetitions GraphQL requires), minus fields declaring
     * a required argument, which a static data class cannot satisfy.
     * The artifact carries no sub-selection for a resolver return value,
     * so — unlike fragment `Data` — this is all schema fields, not only
     * selected ones.
     */
    private fun resolverDataFields(
        typeName: String,
        schema: GraphQLSchema,
    ): Map<String, GraphQLTypeRef> {
        val merged = linkedMapOf<String, GraphQLTypeRef>()
        val owners = mutableListOf(typeName)
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(schema.interfaces[typeName].orEmpty())
        while (queue.isNotEmpty()) {
            val iface = queue.removeFirst()
            if (!seen.add(iface)) continue
            owners.add(iface)
            merged.putAll(schema.types[iface].orEmpty())
            queue.addAll(schema.interfaces[iface].orEmpty())
        }
        merged.putAll(schema.types[typeName].orEmpty())
        val excluded = owners.flatMap { schema.fieldsWithRequiredArguments[it].orEmpty() }.toSet()
        return merged.filterKeys { it !in excluded }
    }

    /**
     * All ResolverData classes one artifact needs: the transitive closure
     * of object types reachable from its resolver return types through
     * nested object/list fields. The visited set is the cycle guard —
     * recursive types (e.g. `Node { child: Node }`) emit one class whose
     * fields reference itself by name.
     */
    private fun collectResolverDataClasses(
        selections: List<ReaderSelection>,
        parentType: String,
        resolverNamespace: String,
        schema: GraphQLSchema?,
    ): List<String> {
        if (schema == null) return emptyList()
        val queue = ArrayDeque<String>()
        for ((parent, sel) in findRelayResolvers(selections, parentType, schema)) {
            val base = baseTypeName(schema.resolveFieldType(parent, sel.name))
            if (base != null && isResolverObjectType(base, schema)) queue.add(base)
        }
        val visited = linkedSetOf<String>()
        while (queue.isNotEmpty()) {
            val typeName = queue.removeFirst()
            if (!visited.add(typeName)) continue
            for ((_, fieldType) in resolverDataFields(typeName, schema)) {
                val base = baseTypeName(fieldType)
                if (base != null && isResolverObjectType(base, schema) && base !in visited) {
                    queue.add(base)
                }
            }
        }
        return visited.map { typeName ->
            emitResolverObjectClass(
                resolverDataClassName(resolverNamespace, typeName),
                typeName,
                resolverNamespace,
                schema,
            )
        }
    }

    /**
     * One `<Artifact>_<Type>_ResolverData` class. Nested object fields are
     * typed recursively (including nested lists and self-references).
     * Abstract types expose `__typename` plus their common (interface)
     * fields only — concrete-only fields are not modeled; a union (or a
     * type whose fields all require arguments) has no common fields and
     * retains the raw map so no data is lost.
     */
    private fun emitResolverObjectClass(
        className: String,
        typeName: String,
        resolverNamespace: String,
        schema: GraphQLSchema,
    ): String {
        val fields = resolverDataFields(typeName, schema)
        val abstract = schema.isAbstract(typeName)
        val hasTypename = abstract && "__typename" !in fields
        return buildString {
            appendLine(
                "/** Typed Relay Resolver return data for GraphQL type `$typeName`. " +
                    "Fields requiring arguments are excluded" +
                    (if (abstract) "; abstract type: `__typename` + common fields only" else "") +
                    ". */",
            )
            if (fields.isEmpty()) {
                val props = listOfNotNull(
                    if (hasTypename) "val __typename: String? = null" else null,
                    "val raw: Map<String, Any?> = emptyMap()",
                ).joinToString(", ")
                appendLine("data class $className($props) {")
                appendLine("    companion object {")
                val args = listOfNotNull(
                    if (hasTypename) "__typename = raw[${quote("__typename")}] as? String" else null,
                    "raw = raw",
                ).joinToString(", ")
                appendLine("        fun fromMap(raw: Map<String, Any?>): $className = $className($args)")
                appendLine("    }")
                append("}")
            } else {
                appendLine("data class $className(")
                if (hasTypename) {
                    appendLine("    val __typename: String? = null,")
                }
                for ((fieldName, fieldType) in fields) {
                    val ktType = resolverReturnKotlinType(fieldType, schema, resolverNamespace)
                    val defaultVal = when {
                        ktType.endsWith("?") -> " = null"
                        fieldType is GraphQLTypeRef.ListType -> " = emptyList()"
                        else -> ""
                    }
                    appendLine("    val ${kotlinIdentifier(fieldName)}: $ktType$defaultVal,")
                }
                appendLine(") {")
                appendLine("    companion object {")
                appendLine("        fun fromMap(raw: Map<String, Any?>): $className = $className(")
                if (hasTypename) {
                    appendLine("            __typename = raw[${quote("__typename")}] as? String,")
                }
                for ((fieldName, fieldType) in fields) {
                    val expr = emitResolverParseExpr(
                        "raw[${quote(fieldName)}]", fieldType, resolverNamespace, schema,
                        fieldLabel = fieldName, topRequired = false,
                    )
                    appendLine("            ${kotlinIdentifier(fieldName)} = $expr,")
                }
                appendLine("        )")
                appendLine("    }")
                append("}")
            }
        }
    }

    /**
     * Recursive parse expression for a resolver return value (loop4 L4-3):
     * typed ResolverData instances pass through, maps convert via
     * `fromMap`, and lists nest to any depth (`[[Badge]]` included) with
     * per-level nullability — a null in a non-null position is an error,
     * never a silently-null non-null element. [topRequired] applies only
     * to the outermost level (`@required`): it makes the result nullable
     * so the caller's wrapper can throw/convert, while inner non-null
     * positions keep their checks.
     */
    private fun emitResolverParseExpr(
        access: String,
        typeRef: GraphQLTypeRef,
        resolverNamespace: String,
        schema: GraphQLSchema,
        fieldLabel: String,
        topRequired: Boolean,
    ): String = when (typeRef) {
        is GraphQLTypeRef.Named -> {
            if (isResolverObjectType(typeRef.name, schema)) {
                val cls = resolverDataClassName(resolverNamespace, typeRef.name)
                val single = "($access as? $cls) ?: ($access as? Map<String, Any?>)?.let { $cls.fromMap(it) }"
                if (typeRef.nonNull && !topRequired) {
                    "($single) ?: error(${quote("Relay resolver field '$fieldLabel' was null")})"
                } else {
                    single
                }
            } else {
                emitScalarParseExpr(
                    access,
                    if (topRequired) nullableTypeRef(typeRef) else typeRef,
                    schema,
                )
            }
        }
        is GraphQLTypeRef.ListType -> {
            val elementExpr = emitResolverParseExpr(
                "item", typeRef.element, resolverNamespace, schema,
                fieldLabel = fieldLabel, topRequired = false,
            )
            val mapped = "($access as? List<*>)?.map { item -> $elementExpr }"
            if (typeRef.nonNull && !topRequired) "$mapped ?: emptyList()" else mapped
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
     * - Relay Resolver ([ReaderSelection.RelayResolver]): typed from the
     *   `@relayField` docblock return type merged into the schema
     *   ([RelayResolverDocblocks]); object return types resolve to the
     *   per-artifact ResolverData class, unknown fields degrade to
     *   `Any?`. Client-extension fields are typed from the
     *   client schema SDL merged into the schema the same way.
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
        resolverNamespace: String,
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
                        inCondition, required, catchTo, resolverNamespace,
                    ),
                )
                is ReaderSelection.FragmentSpread -> spreadNames.add(sel.name)
                is ReaderSelection.InlineFragment -> Unit // handled by sealed hierarchy
                is ReaderSelection.Condition -> collectTypedFields(
                    className, parentType, sel.selections, rawVar, nestedClasses, schema, resolverNamespace,
                    inCondition = true, required = required, catchTo = catchTo,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.RequiredField -> collectTypedFields(
                    className, parentType, listOf(sel.field), rawVar, nestedClasses, schema, resolverNamespace,
                    inCondition = inCondition, required = true, catchTo = catchTo,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.CatchField -> collectTypedFields(
                    className, parentType, listOf(sel.field), rawVar, nestedClasses, schema, resolverNamespace,
                    inCondition = inCondition, required = required, catchTo = sel.to,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.ClientExtension -> collectTypedFields(
                    className, parentType, sel.selections, rawVar, nestedClasses, schema, resolverNamespace,
                    inCondition = inCondition, required = required, catchTo = catchTo,
                    fields = fields, spreadNames = spreadNames,
                )
                is ReaderSelection.InlineDataFragmentSpread -> {
                    // @inline: parent Data implements the inline fragment's
                    // Key (for readInlineData) but does not carry its fields,
                    // matching the relay-runtime snapshot shape.
                    spreadNames.add(sel.name)
                }
            }
        }
        // The compiler normally merges duplicate selections, but a field
        // selected both plainly and via a wrapper (or in a common + branch
        // position) must not produce duplicate constructor properties.
        return fields.distinctBy { it.responseKey } to spreadNames.distinct()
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
        resolverNamespace: String,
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
                // Parse through the nullable type only for @required, so
                // null stays detectable there (the wrapper below throws,
                // which @catch then converts) instead of defaulting to
                // ""/0/false. @catch/@include alone keep schema nullability:
                // a non-null field must parse to a non-null value or the
                // generated RelayResult<T>/T? property would not type-check.
                val parseTypeRef = if (required) nullableTypeRef(resolved) else resolved
                parseValue = { access -> emitScalarParseExpr(access, parseTypeRef, schema) }
            }
            is ReaderSelection.LinkedField -> {
                responseKey = sel.responseKey
                val childClassName = "${className}_${sel.responseKey.replaceFirstChar { it.uppercase() }}"
                val resolved = schema?.resolveFieldType(parentType, sel.name)
                val resolvedNamed = when (resolved) {
                    is GraphQLTypeRef.Named -> resolved
                    is GraphQLTypeRef.ListType -> resolved.element as? GraphQLTypeRef.Named
                    null -> null
                }
                val childGraphQLType = sel.concreteType ?: resolvedNamed?.name ?: "Unknown"
                if (nestedClasses != null) {
                    nestedClasses.add(
                        emitDataClass(childClassName, childGraphQLType, sel.selections, nestedClasses, schema, resolverNamespace),
                    )
                }
                // Schema nullability drives the typed property: [Post!]! is
                // List<Child>, [Post] is List<Child?>?, Post! is Child.
                // Without a schema field (e.g. the synthetic
                // __<key>_connection field) fall back to fully nullable.
                // @required parses through nullable so its wrapper can throw
                // (and @catch can convert); otherwise a schema-non-null
                // value that arrives null is an error/empty, never a
                // silently-null non-null property.
                val listType = resolved as? GraphQLTypeRef.ListType
                baseType = if (sel.plural) {
                    val elementNullable = listType?.let { !it.element.nonNull } ?: true
                    val listNullable = listType?.let { !it.nonNull } ?: true
                    "List<$childClassName${if (elementNullable) "?" else ""}>${if (listNullable) "?" else ""}"
                } else {
                    val nullable = (resolved as? GraphQLTypeRef.Named)?.let { !it.nonNull } ?: true
                    "$childClassName${if (nullable) "?" else ""}"
                }
                val childExpr = emitParseExpression(childClassName, childGraphQLType, sel.selections, "it", schema, resolverNamespace)
                parseValue = { access ->
                    if (sel.plural) {
                        val elementNullable = listType?.let { !it.element.nonNull } ?: true
                        val listNullable = listType?.let { !it.nonNull } ?: true
                        val itemExpr = if (elementNullable || required) {
                            "(item as? Map<String, Any?>)?.let { $childExpr }"
                        } else {
                            "((item as? Map<String, Any?>)?.let { $childExpr }) " +
                                "?: error(${quote("Relay list field '$responseKey' contained a null element")})"
                        }
                        val mapped = "($access as? List<*>)?.map { item -> $itemExpr }"
                        if (!listNullable && !required) "$mapped ?: emptyList()" else mapped
                    } else {
                        val nullable = (resolved as? GraphQLTypeRef.Named)?.let { !it.nonNull } ?: true
                        val single = "($access as? Map<String, Any?>)?.let { $childExpr }"
                        if (!nullable && !required) {
                            "($single) ?: error(${quote("Relay field '$responseKey' was null")})"
                        } else {
                            single
                        }
                    }
                }
            }
            is ReaderSelection.RelayResolver -> {
                responseKey = sel.responseKey
                // Typed from the @relayField docblock return type merged
                // into the schema (see RelayResolverDocblocks). Object
                // (output) return types resolve to the per-artifact
                // namespaced ResolverData class emitted by
                // collectResolverDataClasses (loop3 L3-4, loop4 L4-3)
                // instead of degrading to Any?; parsing is recursive so
                // nested lists ([[Badge]]) and nested objects convert
                // maps at every level.
                val resolved = schema?.resolveFieldType(parentType, sel.name)
                if (resolved == null || schema == null) {
                    baseType = "Any?"
                    parseValue = { access -> access }
                } else {
                    baseType = resolverReturnKotlinType(resolved, schema, resolverNamespace)
                    parseValue = { access ->
                        emitResolverParseExpr(
                            access, resolved, resolverNamespace, schema,
                            fieldLabel = responseKey, topRequired = required,
                        )
                    }
                }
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
            prop = "val ${kotlinIdentifier(responseKey)}: $type",
            parseArg = "${kotlinIdentifier(responseKey)} = $parseExpr",
            responseKey = responseKey,
        )
    }

    private fun emitDataClass(
        className: String,
        parentType: String,
        selections: List<ReaderSelection>,
        nestedClasses: MutableList<String>,
        schema: GraphQLSchema?,
        resolverNamespace: String,
    ): String {
        val inlineFragments = selections.filterIsInstance<ReaderSelection.InlineFragment>()
        if (inlineFragments.isNotEmpty()) {
            return emitPolymorphicSealedHierarchy(className, parentType, selections, inlineFragments, nestedClasses, schema, resolverNamespace)
        }

        val (fields, spreadNames) = collectTypedFields(
            className, parentType, selections, rawVar = "raw",
            nestedClasses = nestedClasses, schema = schema, resolverNamespace = resolverNamespace,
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
        resolverNamespace: String,
    ): String {
        val commonSelections = selections.filter {
            it !is ReaderSelection.InlineFragment && !it.isTypenameScalar()
        }
        val (commonFields, _) = collectTypedFields(
            className, parentType, commonSelections, rawVar = "raw",
            nestedClasses = nestedClasses, schema = schema, resolverNamespace = resolverNamespace,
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
                nestedClasses = nestedClasses, schema = schema, resolverNamespace = resolverNamespace,
            )
            val subProps = mutableListOf(
                if (isAbstractInlineFragment(inlineFrag, schema)) {
                    "override val __typename: String"
                } else {
                    "override val __typename: String = ${quote(inlineFrag.type)}"
                },
            )
            subProps.addAll(commonFields.map { "override ${it.prop}" })
            val commonKeys = commonFields.map { it.responseKey }.toSet()
            subProps.addAll(subFields.filter { it.responseKey !in commonKeys }.map { it.prop })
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
        resolverNamespace: String,
    ): String {
        val inlineFragments = selections.filterIsInstance<ReaderSelection.InlineFragment>()
        if (inlineFragments.isNotEmpty()) {
            val commonSelections = selections.filter {
                it !is ReaderSelection.InlineFragment && !it.isTypenameScalar()
            }
            val (commonFields, _) = collectTypedFields(
                className, parentType, commonSelections, rawVar,
                nestedClasses = null, schema = schema, resolverNamespace = resolverNamespace,
            )
            // Concrete inline fragments first so they win over abstract
            // fragments whose possible types include them.
            val ordered = inlineFragments.sortedBy { isAbstractInlineFragment(it, schema) }
            val branchFields = ordered.associateWith { inlineFrag ->
                collectTypedFields(
                    className, inlineFrag.type,
                    inlineFrag.selections.filter { !it.isTypenameScalar() },
                    rawVar,
                    nestedClasses = null, schema = schema, resolverNamespace = resolverNamespace,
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
                        } + (commonFields + subFields.filter { it.responseKey !in commonKeys })
                            .map { it.parseArg }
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
            nestedClasses = null, schema = schema, resolverNamespace = resolverNamespace,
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
                    // Nullable enum stays null; only a present-but-unknown
                    // value maps to the UNKNOWN__ fallback.
                    if (typeRef.nonNull) {
                        "${kotlinIdentifier(typeRef.name)}.safeValueOf($rawAccess as? String)"
                    } else {
                        "($rawAccess as? String)?.let { ${kotlinIdentifier(typeRef.name)}.safeValueOf(it) }"
                    }
                } else {
                    // Custom scalar: typed as Any (no Kotlin mapping known).
                    // A non-null scalar must not parse to a nullable Any?.
                    if (typeRef.nonNull) {
                        "$rawAccess ?: error(${quote("Relay field of non-null custom scalar '${typeRef.name}' was null")})"
                    } else {
                        rawAccess
                    }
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

    /** Base named type of a schema field type ref, unwrapping lists. */
    private fun baseTypeName(ref: GraphQLTypeRef?): String? = when (ref) {
        is GraphQLTypeRef.Named -> ref.name
        is GraphQLTypeRef.ListType -> baseTypeName(ref.element)
        null -> null
    }

    /**
     * Custom-scalar type name for a scalar selection (loop2 L2-5): from
     * the AST if present, else schema field type when it is a declared
     * custom scalar. Drives ScalarCodec decode at normalization.
     */
    private fun scalarConcreteType(
        existing: String?,
        parentType: String?,
        fieldName: String,
        schema: GraphQLSchema?,
    ): String? = existing ?: run {
        if (parentType == null || schema == null) return@run null
        val base = baseTypeName(schema.resolveFieldType(parentType, fieldName))
        base?.takeIf { it in schema.scalars }
    }

    private fun childParentType(
        concreteType: String?,
        parentType: String?,
        fieldName: String,
        schema: GraphQLSchema?,
    ): String? = concreteType ?: run {
        if (parentType == null || schema == null) return@run null
        baseTypeName(schema.resolveFieldType(parentType, fieldName))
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
        val sels = fragment.selections.joinToString(", ") { emitReaderSelection(it, schema, fragment.type) }
        return "ReaderFragment(name = ${quote(fragment.name)}, type = ${quote(fragment.type)}, argumentDefinitions = listOf($argDefs), selections = listOf($sels))"
    }

    private fun emitReaderSelection(sel: ReaderSelection, schema: GraphQLSchema?, parentType: String? = null): String = when (sel) {
        is ReaderSelection.ScalarField ->
            "ReaderSelection.ScalarField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, concreteType = ${quoteOrNull(scalarConcreteType(sel.concreteType, parentType, sel.name, schema))})"
        is ReaderSelection.LinkedField ->
            "ReaderSelection.LinkedField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, plural = ${sel.plural}, concreteType = ${quoteOrNull(sel.concreteType)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema, childParentType(sel.concreteType, parentType, sel.name, schema)) }}))"
        is ReaderSelection.FragmentSpread ->
            "ReaderSelection.FragmentSpread(name = ${quote(sel.name)}, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}))"
        is ReaderSelection.InlineFragment ->
            "ReaderSelection.InlineFragment(type = ${quote(sel.type)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema, sel.type) }}), abstractKey = ${quoteOrNull(sel.abstractKey)}${emitPossibleTypes(inlineFragmentPossibleTypes(sel, schema))})"
        is ReaderSelection.RequiredField ->
            "ReaderSelection.RequiredField(field = ${emitReaderSelection(sel.field, schema, parentType)}, action = RequiredAction.${sel.action.name}, path = ${quote(sel.path)})"
        is ReaderSelection.CatchField ->
            "ReaderSelection.CatchField(field = ${emitReaderSelection(sel.field, schema, parentType)}, to = CatchTo.${sel.to.name})"
        is ReaderSelection.ClientExtension ->
            "ReaderSelection.ClientExtension(selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema, parentType) }}))"
        is ReaderSelection.Condition ->
            "ReaderSelection.Condition(condition = ${quote(sel.condition)}, passingValue = ${sel.passingValue}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema, parentType) }}))"
        is ReaderSelection.RelayResolver -> {
            // fragmentName resolves to the generated root-fragment object in
            // the same package (artifacts are generated as a set); the
            // implementation is registered in RelayResolverRegistry.
            val fragmentExpr = sel.fragment?.let { emitReaderFragment(it, indent = "", schema = schema) }
                ?: sel.fragmentName?.let { "${kotlinIdentifier(it)}.fragment" }
                ?: "null"
            "ReaderSelection.RelayResolver(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, fragment = $fragmentExpr, args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), fragmentName = ${quoteOrNull(sel.fragmentName)}, resolverModule = ${quoteOrNull(sel.resolverModule)}, path = ${quoteOrNull(sel.path)})"
        }
        is ReaderSelection.InlineDataFragmentSpread ->
            "ReaderSelection.InlineDataFragmentSpread(name = ${quote(sel.name)}, selections = listOf(${sel.selections.joinToString(", ") { emitReaderSelection(it, schema, parentType) }}), args = listOf(${sel.args.joinToString(", ") { emitReaderArg(it) }}), argumentDefinitions = listOf(${sel.argumentDefinitions.joinToString(", ") { def -> when (def) { is ReaderArgumentDefinition.LocalArgument -> "ReaderArgumentDefinition.LocalArgument(${quote(def.name)}, ${emitLiteralValue(def.defaultValue)})"; is ReaderArgumentDefinition.RootArgument -> "ReaderArgumentDefinition.RootArgument(${quote(def.name)})" } }}))"
    }

    private fun emitReaderArg(arg: ReaderArgument): String = when (arg) {
        is ReaderArgument.Literal -> "ReaderArgument.Literal(${quote(arg.name)}, ${emitLiteralValue(arg.value)})"
        is ReaderArgument.Variable -> "ReaderArgument.Variable(${quote(arg.name)}, ${quote(arg.variableName)})"
    }

    private fun emitNormSelection(sel: NormalizationSelection, schema: GraphQLSchema?, parentType: String? = null): String = when (sel) {
        is NormalizationSelection.ScalarField ->
            "NormalizationSelection.ScalarField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, concreteType = ${quoteOrNull(scalarConcreteType(sel.concreteType, parentType, sel.name, schema))})"
        is NormalizationSelection.LinkedField ->
            "NormalizationSelection.LinkedField(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, plural = ${sel.plural}, concreteType = ${quoteOrNull(sel.concreteType)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema, childParentType(sel.concreteType, parentType, sel.name, schema)) }}))"
        is NormalizationSelection.LinkedHandle ->
            "NormalizationSelection.LinkedHandle(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), handle = ${quote(sel.handle)}, key = ${quote(sel.key)}, filters = ${sel.filters?.let { f -> "listOf(${f.joinToString(", ") { quote(it) }})" } ?: "null"}, handleArgs = listOf(${sel.handleArgs.joinToString(", ") { emitNormArg(it) }}))"
        is NormalizationSelection.InlineFragment ->
            "NormalizationSelection.InlineFragment(type = ${quote(sel.type)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema, sel.type) }}), abstractKey = ${quoteOrNull(sel.abstractKey)}${emitPossibleTypes(sel.possibleTypes.ifEmpty { schema?.possibleTypes?.get(sel.type) ?: emptySet() })})"
        is NormalizationSelection.TypeDiscriminator ->
            "NormalizationSelection.TypeDiscriminator(abstractKey = ${quote(sel.abstractKey)})"
        is NormalizationSelection.Condition ->
            "NormalizationSelection.Condition(condition = ${quote(sel.condition)}, passingValue = ${sel.passingValue}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema, parentType) }}))"
        is NormalizationSelection.ClientExtension ->
            "NormalizationSelection.ClientExtension(selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema, parentType) }}))"
        is NormalizationSelection.ScalarHandle ->
            "NormalizationSelection.ScalarHandle(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), handle = ${quote(sel.handle)}, key = ${quote(sel.key)}, filters = ${sel.filters?.let { f -> "listOf(${f.joinToString(", ") { quote(it) }})" } ?: "null"}, handleArgs = listOf(${sel.handleArgs.joinToString(", ") { emitNormArg(it) }}))"
        is NormalizationSelection.Defer ->
            "NormalizationSelection.Defer(label = ${quote(sel.label)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema, parentType) }}))"
        is NormalizationSelection.Stream ->
            "NormalizationSelection.Stream(label = ${quote(sel.label)}, selections = listOf(${sel.selections.joinToString(", ") { emitNormSelection(it, schema, parentType) }}))"
        is NormalizationSelection.RelayResolver ->
            "NormalizationSelection.RelayResolver(name = ${quote(sel.name)}, alias = ${quoteOrNull(sel.alias)}, args = listOf(${sel.args.joinToString(", ") { emitNormArg(it) }}), storageKey = ${quoteOrNull(sel.storageKey)}, fragment = ${sel.fragment?.let { emitNormSelection(it, schema) } ?: "null"}, isOutputType = ${sel.isOutputType})"
    }

    private fun emitNormArg(arg: NormalizationArgument): String = when (arg) {
        is NormalizationArgument.Literal -> "NormalizationArgument.Literal(${quote(arg.name)}, ${emitLiteralValue(arg.value)})"
        is NormalizationArgument.Variable -> "NormalizationArgument.Variable(${quote(arg.name)}, ${quote(arg.variableName)})"
    }


    private fun packageLine(packageName: String): String =
        "package " + packageName.split('.').joinToString(".") { kotlinIdentifier(it) }

    /** Fallback enum entry name, avoiding collision with a schema value literally named UNKNOWN__. */
    private fun unknownEnumValueName(values: List<String>): String {
        var candidate = "UNKNOWN__"
        while (candidate in values) candidate += "_"
        return candidate
    }

    /**
     * Converts a typed Kotlin value to its GraphQL wire form for a variables
     * map: enums to their name (the UNKNOWN__ fallback is not a valid wire
     * value and becomes null), input objects to nested maps, lists elementwise.
     * Built-in/custom scalars pass through unchanged.
     */
    private fun convertValueExpr(expr: String, typeRef: GraphQLTypeRef, schema: GraphQLSchema, depth: Int = 0): String =
        when (typeRef) {
            is GraphQLTypeRef.Named -> when {
                schema.enums.containsKey(typeRef.name) -> {
                    val fallback = unknownEnumValueName(schema.enums.getValue(typeRef.name))
                    val enumName = kotlinIdentifier(typeRef.name)
                    if (typeRef.nonNull) {
                        "$expr.takeUnless { it == $enumName.$fallback }?.name"
                    } else {
                        "$expr?.takeUnless { it == $enumName.$fallback }?.name"
                    }
                }
                schema.inputs.containsKey(typeRef.name) ->
                    if (typeRef.nonNull) "$expr.toVariablesMap()" else "$expr?.toVariablesMap()"
                else -> expr
            }
            is GraphQLTypeRef.ListType -> {
                val item = "item$depth"
                val inner = convertValueExpr(item, typeRef.element, schema, depth + 1)
                if (typeRef.nonNull) {
                    "$expr.map { $item -> $inner }"
                } else {
                    "$expr?.map { $item -> $inner }"
                }
            }
        }

    /**
     * Renders an artifact-carried default value (from `argumentDefinitions`)
     * as a Kotlin literal of the declared [typeRef]: enum names become enum
     * entries, input-object maps become input constructor calls, lists are
     * elementwise (a single value is coerced to a one-element list, as
     * GraphQL input coercion allows).
     */
    private fun emitDefaultValue(value: Any?, typeRef: GraphQLTypeRef?, schema: GraphQLSchema?): String {
        if (value == null) return "null"
        return when (typeRef) {
            is GraphQLTypeRef.Named -> when {
                schema != null && schema.enums.containsKey(typeRef.name) && value is String ->
                    "${kotlinIdentifier(typeRef.name)}." +
                        kotlinIdentifier(
                            if (value in schema.enums.getValue(typeRef.name)) {
                                value
                            } else {
                                unknownEnumValueName(schema.enums.getValue(typeRef.name))
                            },
                        )
                schema != null && schema.inputs.containsKey(typeRef.name) && value is Map<*, *> -> {
                    val fields = schema.inputs.getValue(typeRef.name)
                    val args = value.entries
                        .filter { (k, _) -> k.toString() in fields }
                        .joinToString(", ") { (k, v) ->
                            "${kotlinIdentifier(k.toString())} = " +
                                emitDefaultValue(v, fields[k.toString()], schema)
                        }
                    "${kotlinIdentifier(typeRef.name)}($args)"
                }
                typeRef.name == "Float" && (value is Int || value is Long) -> "$value.0"
                else -> emitLiteralValue(value)
            }
            is GraphQLTypeRef.ListType -> {
                val items = if (value is List<*>) value else listOf(value)
                "listOf(${items.joinToString(", ") { emitDefaultValue(it, typeRef.element, schema) }})"
            }
            null -> emitLiteralValue(value)
        }
    }

    /**
     * Typed `Variables` data class for an operation, or null when the
     * operation declares no variables.
     *
     * Variable *types* are read from the compiler-printed operation text
     * (`params.text`): artifacts carry only names + defaults in
     * `argumentDefinitions`, and the text is the compiler's own validated
     * printing of the variable definitions — this extracts types/defaults,
     * it does not re-validate the document. For persisted queries with no
     * text, types fall back to inference from the default value (Any?
     * when there is none). Enum/input types require the schema (and the
     * generated schema-types file in the same package); without a schema
     * they degrade to Any/Any?.
     */
    private fun emitRequestVariables(request: ConcreteRequest, schema: GraphQLSchema?): String? {
        val argDefs = request.operation.argumentDefinitions
        if (argDefs.isEmpty()) return null
        val textTypes = request.params.text
            ?.let { parseOperationVariableTypes(it, request.params.name) }
            .orEmpty()
        // Declaration order from the operation text; any argumentDefinition
        // the text did not mention (should not happen) is appended.
        val orderedNames = textTypes.keys.filter { name -> argDefs.any { it.name == name } } +
            argDefs.map { it.name }.filter { it !in textTypes }
        val params = mutableListOf<String>()
        val mapEntries = mutableListOf<String>()
        for (name in orderedNames) {
            val def = argDefs.first { it.name == name }
            val typeRef = textTypes[name]
            val ktType = typeRef?.toKotlinType(schema ?: GraphQLSchema())
                ?: inferredKotlinType(def.defaultValue)
            val default = when {
                def.defaultValue != null -> " = ${emitDefaultValue(def.defaultValue, typeRef, schema)}"
                typeRef != null && !typeRef.nonNull -> " = null"
                typeRef == null -> " = null"
                else -> ""
            }
            params.add("val ${kotlinIdentifier(name)}: $ktType$default")
            val converted = if (typeRef != null && schema != null) {
                convertValueExpr(kotlinIdentifier(name), typeRef, schema)
            } else {
                kotlinIdentifier(name)
            }
            mapEntries.add("            ${quote(name)} to $converted,")
        }
        return buildString {
            appendLine("    data class Variables(${params.joinToString(", ")}) {")
            appendLine("        fun toVariablesMap(): Map<String, Any?> = mapOf(")
            for (entry in mapEntries) appendLine(entry)
            appendLine("        )")
            appendLine("    }")
        }.trimEnd()
    }

    /**
     * Typed `Variables` for a fragment's `@argumentDefinitions`, or null when
     * it declares none. Artifacts do not carry fragment argument *types*
     * (only names + defaults), so the Kotlin type is inferred from the
     * default value and is Any? for arguments without one — unlike operation
     * variables, whose types come from the printed operation text.
     */
    private fun emitFragmentVariables(fragment: ReaderFragment): String? {
        if (fragment.argumentDefinitions.isEmpty()) return null
        val params = mutableListOf<String>()
        val mapEntries = mutableListOf<String>()
        for (def in fragment.argumentDefinitions) {
            when (def) {
                is ReaderArgumentDefinition.LocalArgument -> {
                    val ktType = inferredKotlinType(def.defaultValue)
                    val default = if (def.defaultValue != null) {
                        " = ${emitLiteralValue(def.defaultValue)}"
                    } else {
                        " = null"
                    }
                    params.add("val ${kotlinIdentifier(def.name)}: $ktType$default")
                }
                is ReaderArgumentDefinition.RootArgument ->
                    params.add("val ${kotlinIdentifier(def.name)}: Any?")
            }
            mapEntries.add("            ${quote(def.name)} to ${kotlinIdentifier(def.name)},")
        }
        return buildString {
            appendLine("    data class Variables(${params.joinToString(", ")}) {")
            appendLine("        fun toVariablesMap(): Map<String, Any?> = mapOf(")
            for (entry in mapEntries) appendLine(entry)
            appendLine("        )")
            appendLine("    }")
        }.trimEnd()
    }

    private fun inferredKotlinType(defaultValue: Any?): String = when (defaultValue) {
        is Boolean -> "Boolean"
        is Int -> "Int"
        is Long -> "Long"
        is Double, is Float -> "Double"
        is String -> "String"
        is List<*> -> "List<Any?>"
        is Map<*, *> -> "Map<String, Any?>"
        else -> "Any?"
    }

    /**
     * Extracts variable name -> type from the compiler-printed operation
     * text header, e.g. `query Foo($id: ID!, $filter: Filter = {...})`.
     * Only the header of the named operation is scanned; defaults and
     * variable directives are skipped (defaults come from the artifact's
     * `argumentDefinitions`). Returns empty for anonymous/textless input.
     */
    private fun parseOperationVariableTypes(text: String, operationName: String): Map<String, GraphQLTypeRef> {
        val header = Regex(
            """(?:query|mutation|subscription)\s+${Regex.escape(operationName)}\s*\(""",
        ).find(text) ?: return emptyMap()
        var i = header.range.last + 1
        val result = linkedMapOf<String, GraphQLTypeRef>()
        fun skipIgnorable() {
            while (i < text.length) {
                when {
                    text[i].isWhitespace() || text[i] == ',' -> i++
                    text[i] == '#' -> while (i < text.length && text[i] != '\n') i++
                    else -> return
                }
            }
        }
        fun skipString() {
            if (text.startsWith("\"\"\"", i)) {
                val end = text.indexOf("\"\"\"", i + 3)
                i = if (end < 0) text.length else end + 3
            } else {
                i++ // opening quote
                while (i < text.length) {
                    if (text[i] == '\\') i += 2 else if (text[i] == '"') { i++; return } else i++
                }
            }
        }
        fun skipBalanced(open: Char, close: Char) {
            var depth = 0
            while (i < text.length) {
                when (text[i]) {
                    '"' -> skipString()
                    '#' -> skipIgnorable()
                    open -> { depth++; i++ }
                    close -> { depth--; i++; if (depth == 0) return }
                    else -> i++
                }
            }
        }
        fun skipValue() {
            skipIgnorable()
            if (i >= text.length) return
            when (text[i]) {
                '"' -> skipString()
                '[' -> skipBalanced('[', ']')
                '{' -> skipBalanced('{', '}')
                else -> while (i < text.length && (text[i].isLetterOrDigit() || text[i] in "_-+.eE")) i++
            }
        }
        fun parseType(): GraphQLTypeRef? {
            skipIgnorable()
            if (i >= text.length) return null
            val base: GraphQLTypeRef = if (text[i] == '[') {
                i++
                val element = parseType() ?: return null
                skipIgnorable()
                if (i < text.length && text[i] == ']') i++
                GraphQLTypeRef.ListType(element, nonNull = false)
            } else {
                val start = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                if (start == i) return null
                GraphQLTypeRef.Named(text.substring(start, i), nonNull = false)
            }
            skipIgnorable()
            return if (i < text.length && text[i] == '!') {
                i++
                when (base) {
                    is GraphQLTypeRef.Named -> base.copy(nonNull = true)
                    is GraphQLTypeRef.ListType -> base.copy(nonNull = true)
                }
            } else {
                base
            }
        }
        while (true) {
            skipIgnorable()
            if (i >= text.length || text[i] == ')') break
            if (text[i] != '$') break
            i++
            val nameStart = i
            while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
            val varName = text.substring(nameStart, i)
            skipIgnorable()
            if (i >= text.length || text[i] != ':') break
            i++
            val typeRef = parseType() ?: break
            result[varName] = typeRef
            skipIgnorable()
            if (i < text.length && text[i] == '=') {
                i++
                skipValue()
            }
            // Variable directives, e.g. @live(if: ...) — not modeled.
            while (true) {
                skipIgnorable()
                if (i < text.length && text[i] == '@') {
                    i++
                    while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                    skipIgnorable()
                    if (i < text.length && text[i] == '(') skipBalanced('(', ')')
                } else {
                    break
                }
            }
        }
        return result
    }

    private fun emitLiteralValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Char -> quote(value.toString())
        is Boolean, is Int -> value.toString()
        // Keep the Long type: a bare 5 would be inferred as Int and would
        // not equal the artifact's Long literal in argument maps.
        is Long -> "${value}L"
        is Double -> when {
            value.isNaN() -> "Double.NaN"
            value == Double.POSITIVE_INFINITY -> "Double.POSITIVE_INFINITY"
            value == Double.NEGATIVE_INFINITY -> "Double.NEGATIVE_INFINITY"
            else -> value.toString()
        }
        is Float -> when {
            value.isNaN() -> "Float.NaN"
            value == Float.POSITIVE_INFINITY -> "Float.POSITIVE_INFINITY"
            value == Float.NEGATIVE_INFINITY -> "Float.NEGATIVE_INFINITY"
            else -> "${value}f"
        }
        // Empty collections need explicit type arguments: inside an Any?
        // literal there is nothing for the compiler to infer T from.
        is List<*> -> if (value.isEmpty()) {
            "listOf<Any?>()"
        } else {
            "listOf(${value.joinToString(", ") { emitLiteralValue(it) }})"
        }
        is Map<*, *> -> if (value.isEmpty()) {
            "mapOf<String, Any?>()"
        } else {
            "mapOf(${value.entries.joinToString(", ") { (k, v) -> "${quote(k.toString())} to ${emitLiteralValue(v)}" }})"
        }
        else -> quote(value.toString())
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                // Operation text contains $variables; an unescaped $ would
                // start a Kotlin string template in the generated source.
                '$' -> append("\\u0024")
                else -> if (c.code < 0x20 || c.code == 0x7f) {
                    append("\\u%04x".format(c.code))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }
    private fun quoteOrNull(s: String?): String = s?.let { quote(it) } ?: "null"
}
