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
) {
    fun resolveFieldType(parentType: String, fieldName: String): GraphQLTypeRef? =
        types[parentType]?.get(fieldName)
}

/**
 * Lightweight GraphQL SDL parser supporting `type`, `interface`, `enum`, and `input` definitions
 * for schema-aware type-safe Kotlin code generation.
 */
object GraphQLSchemaParser {
    private val blockRegex = Regex("""(type|interface|input|enum)\s+(\w+)[^{]*\{([^}]*)\}""", RegexOption.MULTILINE)
    private val fieldRegex = Regex("""(\w+)\s*(?:\([^)]*\))?\s*:\s*([\[\]\w!]+)""")

    fun parse(sdl: String): GraphQLSchema {
        val cleaned = sdl.lines()
            .map { line -> line.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        val types = mutableMapOf<String, MutableMap<String, GraphQLTypeRef>>()
        val enums = mutableMapOf<String, List<String>>()
        val inputs = mutableMapOf<String, MutableMap<String, GraphQLTypeRef>>()

        for (match in blockRegex.findAll(cleaned)) {
            val kind = match.groupValues[1]
            val name = match.groupValues[2]
            val body = match.groupValues[3]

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
        return GraphQLSchema(types = types, enums = enums, inputs = inputs)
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
