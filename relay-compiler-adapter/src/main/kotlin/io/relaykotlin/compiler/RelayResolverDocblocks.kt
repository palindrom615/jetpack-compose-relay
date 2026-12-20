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
 * One Relay Resolver client type definition from a docblock
 * (loop6 L6-1): `@relayType SavedFilter` (strong: model resolver
 * function keyed by id) or `@relayType LocalProfile` + `@weak`
 * (weak: edges return the full model object, no id).
 */
public data class RelayResolverTypeDef(
    val typeName: String,
    val weak: Boolean = false,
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
 * `@rootFragment Name` in the same docblock. `@relayType TypeName`
 * (optionally `@weak`) client type definitions are extracted by
 * [parseTypes] so codegen can type client-edge models: strong types
 * gain an `id: ID!` field in the merged schema (their ResolverData
 * must carry the id an edge returns), weak types do not.
 */
public object RelayResolverDocblocks {

    private val docblockRegex = Regex("""/\*\*(.*?)\*/""", RegexOption.DOT_MATCHES_ALL)
    private val relayFieldRegex = Regex(
        """@relayField\s+([A-Za-z_][A-Za-z0-9_]*)\.([A-Za-z_][A-Za-z0-9_]*)\s*(\([^)]*\))?\s*:\s*([^\s*]+)""",
    )
    private val rootFragmentRegex = Regex("""@rootFragment\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val relayTypeRegex = Regex("""@relayType\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val weakRegex = Regex("""@weak\b""")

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

    /** Extracts `@relayType` client type definitions (strong and `@weak`). */
    public fun parseTypes(sourceText: String): List<RelayResolverTypeDef> {
        val defs = mutableListOf<RelayResolverTypeDef>()
        for (block in docblockRegex.findAll(sourceText)) {
            val body = block.groupValues[1]
            if (!body.contains("@relayType")) continue
            val match = relayTypeRegex.find(body)
                ?: error(
                    "Malformed @relayType docblock (expected '@relayType TypeName'): " +
                        body.trim().take(200),
                )
            defs.add(
                RelayResolverTypeDef(
                    typeName = match.groupValues[1],
                    weak = weakRegex.containsMatchIn(body),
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
public fun GraphQLSchema.withResolverFields(defs: List<RelayResolverFieldDef>): GraphQLSchema =
    withResolverFields(defs, emptyList())

/**
 * [withResolverFields] plus `@relayType` client types (loop6 L6-1):
 * strong types are merged with an `id: ID!` field (unless already
 * declared) so their generated ResolverData can carry the id a
 * client edge returns; weak types merge as-is.
 */
public fun GraphQLSchema.withResolverFields(
    defs: List<RelayResolverFieldDef>,
    typeDefs: List<RelayResolverTypeDef>,
): GraphQLSchema {
    if (defs.isEmpty() && typeDefs.isEmpty()) return this
    val merged = types.mapValues { it.value.toMutableMap() }.toMutableMap()
    for (def in defs) {
        merged.getOrPut(def.parentType) { mutableMapOf() }[def.fieldName] = def.returnType
    }
    for (typeDef in typeDefs) {
        val fields = merged.getOrPut(typeDef.typeName) { mutableMapOf() }
        if (!typeDef.weak && "id" !in fields) {
            fields["id"] = GraphQLTypeRef.Named("ID", nonNull = true)
        }
    }
    return copy(types = merged.mapValues { it.value.toMap() })
}
