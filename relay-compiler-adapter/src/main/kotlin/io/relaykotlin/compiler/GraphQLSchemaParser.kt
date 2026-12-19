package io.relaykotlin.compiler

sealed interface GraphQLTypeRef {
    val nonNull: Boolean

    data class Named(val name: String, override val nonNull: Boolean) : GraphQLTypeRef
    data class ListType(val element: GraphQLTypeRef, override val nonNull: Boolean) : GraphQLTypeRef

    fun toKotlinType(schema: GraphQLSchema): String {
        val base = when (this) {
            is Named -> when (name) {
                "ID", "String" -> "String"
                "Int" -> "Int"
                "Float" -> "Double"
                "Boolean" -> "Boolean"
                else -> if (schema.enums.containsKey(name) || schema.inputs.containsKey(name)) name else "Any"
            }
            is ListType -> "List<${element.toKotlinType(schema)}>"
        }
        return if (nonNull) base else "$base?"
    }
}

data class GraphQLSchema(
    val types: Map<String, Map<String, GraphQLTypeRef>> = emptyMap(),
    val enums: Map<String, List<String>> = emptyMap(),
    val inputs: Map<String, Map<String, GraphQLTypeRef>> = emptyMap(),
    /** Abstract type (interface/union) -> concrete possible types. */
    val possibleTypes: Map<String, Set<String>> = emptyMap(),
) {
    fun resolveFieldType(parentType: String, fieldName: String): GraphQLTypeRef? =
        types[parentType]?.get(fieldName)

    fun isAbstract(typeName: String): Boolean = possibleTypes.containsKey(typeName)
}

/**
 * Lightweight GraphQL SDL parser supporting `type`, `interface`, `enum`, and `input` definitions
 * for schema-aware type-safe Kotlin code generation, plus `implements` clauses and `union`
 * definitions to derive abstract-type possible types (parity item 05). Broader SDL hardening
 * (directives, block strings, nested braces) is parity item 12.
 */
object GraphQLSchemaParser {
    private val blockRegex = Regex("""(type|interface|input|enum)\s+(\w+)([^{]*)\{([^}]*)\}""", RegexOption.MULTILINE)
    private val unionRegex = Regex("""union\s+(\w+)\s*=\s*\|?\s*(\w+(?:\s*\|\s*\w+)*)""")
    private val implementsRegex = Regex("""implements\s+([\w\s&]+)""")
    private val fieldRegex = Regex("""(\w+)\s*(?:\([^)]*\))?\s*:\s*([\[\]\w!]+)""")

    fun parse(sdl: String): GraphQLSchema {
        val cleaned = sdl.lines()
            .map { line -> line.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        val types = mutableMapOf<String, MutableMap<String, GraphQLTypeRef>>()
        val enums = mutableMapOf<String, List<String>>()
        val inputs = mutableMapOf<String, MutableMap<String, GraphQLTypeRef>>()
        // type/interface name -> interfaces it implements
        val implements = mutableMapOf<String, List<String>>()
        val interfaceNames = mutableSetOf<String>()

        for (match in blockRegex.findAll(cleaned)) {
            val kind = match.groupValues[1]
            val name = match.groupValues[2]
            val header = match.groupValues[3]
            val body = match.groupValues[4]
            if (kind == "type" || kind == "interface") {
                if (kind == "interface") interfaceNames.add(name)
                implementsRegex.find(header)?.let { impl ->
                    implements[name] = impl.groupValues[1]
                        .split('&')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                }
            }

            when (kind) {
                "enum" -> {
                    val values = body.split(Regex("""[\s,]+"""))
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    enums[name] = values
                }
                "input" -> {
                    val fields = mutableMapOf<String, GraphQLTypeRef>()
                    for (fm in fieldRegex.findAll(body)) {
                        fields[fm.groupValues[1]] = parseTypeRef(fm.groupValues[2])
                    }
                    inputs[name] = fields
                }
                "type", "interface" -> {
                    val fields = types.getOrPut(name) { mutableMapOf() }
                    for (fm in fieldRegex.findAll(body)) {
                        fields[fm.groupValues[1]] = parseTypeRef(fm.groupValues[2])
                    }
                }
            }
        }
        val possibleTypes = mutableMapOf<String, MutableSet<String>>()
        for (match in unionRegex.findAll(cleaned)) {
            val unionName = match.groupValues[1]
            val members = match.groupValues[2].split('|').map { it.trim() }.filter { it.isNotEmpty() }
            possibleTypes.getOrPut(unionName) { mutableSetOf() }.addAll(members)
            types.getOrPut(unionName) { mutableMapOf() }
        }
        // Concrete types implementing each interface, transitively through
        // interface-implements-interface chains.
        fun interfacesOf(typeName: String, seen: MutableSet<String> = mutableSetOf()): Set<String> {
            val direct = implements[typeName].orEmpty()
            val result = mutableSetOf<String>()
            for (iface in direct) {
                if (seen.add(iface)) {
                    result.add(iface)
                    result.addAll(interfacesOf(iface, seen))
                }
            }
            return result
        }
        for ((typeName, _) in types) {
            if (typeName in interfaceNames) continue
            for (iface in interfacesOf(typeName)) {
                possibleTypes.getOrPut(iface) { mutableSetOf() }.add(typeName)
            }
        }
        // Interfaces with no known implementors are still abstract.
        for (iface in interfaceNames) {
            possibleTypes.getOrPut(iface) { mutableSetOf() }
        }

        return GraphQLSchema(
            types = types,
            enums = enums,
            inputs = inputs,
            possibleTypes = possibleTypes.mapValues { it.value.toSet() },
        )
    }

    fun parseTypeRef(raw: String): GraphQLTypeRef {
        val trimmed = raw.trim()
        val nonNull = trimmed.endsWith("!")
        val inner = if (nonNull) trimmed.dropLast(1) else trimmed
        return if (inner.startsWith("[") && inner.endsWith("]")) {
            GraphQLTypeRef.ListType(parseTypeRef(inner.substring(1, inner.length - 1)), nonNull)
        } else {
            GraphQLTypeRef.Named(inner, nonNull)
        }
    }
}
