package io.relaykotlin.compiler

/**
 * One Relay Resolver field definition extracted from a JS/TS docblock:
 *
 *     @relayField User.greeting: String
 *     @rootFragment UserGreeting_user
 *
 * [returnType] is the parsed GraphQL type; [rootFragment] may be null for
 * resolvers without fragment dependencies.
 */
public data class RelayResolverFieldDef(
    val parentType: String,
    val fieldName: String,
    val returnType: GraphQLTypeRef,
    val rootFragment: String? = null,
)

/**
 * Extracts `@relayField` docblock definitions from JS/TS source text
 * (parity item 16).
 *
 * Why this exists: the official relay-compiler validates resolver docblocks
 * and adds the fields to its internal client schema, but artifacts carry no
 * return type — a `RelayResolver` reader selection has only name/args/
 * fragment/resolverModule. Without the type, generated Kotlin resolver
 * fields would degrade to `Any?`. This parser recovers exactly the type
 * information (and root fragment name) from the same docblocks the compiler
 * consumed; it performs no validation of its own. Malformed `@relayField`
 * lines fail fast instead of silently degrading the field to `Any?`.
 *
 * Supported: `@relayField Type.field: TypeRef` and
 * `@relayField Type.field(arg: Type, ...): TypeRef` (argument types are
 * skipped — resolver args reach Kotlin as a resolved map), plus an optional
 * `@rootFragment Name` in the same docblock. Object (output) return types
 * parse fine but codegen types them `Any?`: linked resolver results are not
 * modeled yet.
 */
public object RelayResolverDocblocks {

    private val docblockRegex = Regex("""/\*\*(.*?)\*/""", RegexOption.DOT_MATCHES_ALL)
    private val relayFieldRegex = Regex(
        """@relayField\s+([A-Za-z_][A-Za-z0-9_]*)\.([A-Za-z_][A-Za-z0-9_]*)\s*(\([^)]*\))?\s*:\s*([^\s*]+)""",
    )
    private val rootFragmentRegex = Regex("""@rootFragment\s+([A-Za-z_][A-Za-z0-9_]*)""")

    public fun parse(sourceText: String): List<RelayResolverFieldDef> {
        val defs = mutableListOf<RelayResolverFieldDef>()
        for (block in docblockRegex.findAll(sourceText)) {
            val body = block.groupValues[1]
            if (!body.contains("@relayField")) continue
            val match = relayFieldRegex.find(body)
                ?: error(
                    "Malformed @relayField docblock (expected " +
                        "'@relayField Type.field: ReturnType'): ${body.trim().take(200)}",
                )
            defs.add(
                RelayResolverFieldDef(
                    parentType = match.groupValues[1],
                    fieldName = match.groupValues[2],
                    returnType = parseTypeRef(match.groupValues[4]),
                    rootFragment = rootFragmentRegex.find(body)?.groupValues?.get(1),
                ),
            )
        }
        return defs
    }

    /** Parses a GraphQL type reference string: `String`, `[String!]!`, … */
    public fun parseTypeRef(text: String): GraphQLTypeRef {
        var pos = 0
        fun parseInner(): GraphQLTypeRef {
            val base: GraphQLTypeRef = if (pos < text.length && text[pos] == '[') {
                pos++
                val element = parseInner()
                require(pos < text.length && text[pos] == ']') {
                    "Malformed GraphQL type reference: $text"
                }
                pos++
                GraphQLTypeRef.ListType(element, nonNull = false)
            } else {
                val start = pos
                while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] == '_')) pos++
                require(pos > start) { "Malformed GraphQL type reference: $text" }
                GraphQLTypeRef.Named(text.substring(start, pos), nonNull = false)
            }
            return if (pos < text.length && text[pos] == '!') {
                pos++
                when (base) {
                    is GraphQLTypeRef.Named -> base.copy(nonNull = true)
                    is GraphQLTypeRef.ListType -> base.copy(nonNull = true)
                }
            } else {
                base
            }
        }
        val result = parseInner()
        require(pos == text.length) { "Malformed GraphQL type reference: $text" }
        return result
    }
}

/**
 * Returns a copy of this schema with Relay Resolver fields merged into the
 * field-type map, so codegen can type resolver selections exactly like
 * scalar fields. Client schema extension fields are merged separately by
 * parsing server + client SDL together (the SDL parser merges `extend`).
 */
public fun GraphQLSchema.withResolverFields(defs: List<RelayResolverFieldDef>): GraphQLSchema {
    if (defs.isEmpty()) return this
    val merged = types.mapValues { it.value.toMutableMap() }.toMutableMap()
    for (def in defs) {
        merged.getOrPut(def.parentType) { mutableMapOf() }[def.fieldName] = def.returnType
    }
    return copy(types = merged.mapValues { it.value.toMap() })
}
