package io.relaykotlin.compiler

public sealed interface GraphQLTypeRef {
    public val nonNull: Boolean

    public data class Named(val name: String, override val nonNull: Boolean) : GraphQLTypeRef
    public data class ListType(val element: GraphQLTypeRef, override val nonNull: Boolean) : GraphQLTypeRef

    public fun toKotlinType(schema: GraphQLSchema): String {
        val base = when (this) {
            is Named -> when (name) {
                "ID", "String" -> "String"
                "Int" -> "Int"
                "Float" -> "Double"
                "Boolean" -> "Boolean"
                // Custom scalar with a configured Kotlin type mapping
                // (loop5 L5-7, GraphQLSchema.scalarTypes) wins; enum/input
                // names become generated Kotlin types; unmapped custom
                // scalars and object types degrade to Any.
                else -> schema.scalarTypes[name]
                    ?: if (schema.enums.containsKey(name) || schema.inputs.containsKey(name)) {
                        kotlinIdentifier(name)
                    } else {
                        "Any"
                    }
            }
            is ListType -> "List<${element.toKotlinType(schema)}>"
        }
        return if (nonNull) base else "$base?"
    }
}

public data class GraphQLSchema(
    /** Object/interface/union type name -> field name -> field type. */
    val types: Map<String, Map<String, GraphQLTypeRef>> = emptyMap(),
    val enums: Map<String, List<String>> = emptyMap(),
    val inputs: Map<String, Map<String, GraphQLTypeRef>> = emptyMap(),
    /** Input name -> field name -> SDL default value (only fields declaring one). */
    val inputDefaults: Map<String, Map<String, Any?>> = emptyMap(),
    /** Custom scalar names declared in the SDL. Typed via [scalarTypes] when mapped, else Any/Any?. */
    val scalars: Set<String> = emptySet(),
    /** Type/interface name -> interfaces it directly implements. */
    val interfaces: Map<String, List<String>> = emptyMap(),
    /** Abstract type (interface/union) -> concrete possible types. */
    val possibleTypes: Map<String, Set<String>> = emptyMap(),
    /** Directive name -> locations, from directive definitions. */
    val directiveDefinitions: Map<String, List<String>> = emptyMap(),
    /** Root operation kind ("query"/"mutation"/"subscription") -> root type name. */
    val rootTypes: Map<String, String> = emptyMap(),
    /**
     * Type name -> fields declaring at least one required argument
     * (non-null argument without a default). Such fields cannot be
     * represented as static properties of a generated ResolverData class,
     * so codegen excludes them there (loop4 L4-3).
     */
    val fieldsWithRequiredArguments: Map<String, Set<String>> = emptyMap(),
    /**
     * Custom scalar type mapping (loop5 L5-7): GraphQL scalar name ->
     * fully-qualified Kotlin type name (e.g. `"DateTime" to
     * "java.time.Instant"`). Configured via Gradle `relay.scalarTypes`,
     * CLI `--scalar-type`, or the runner/generator `scalarTypes`
     * parameter — never parsed from SDL. Unmapped custom scalars stay
     * `Any`/`Any?`. See `KotlinCodeGenerator` for the decode/encode
     * contract of mapped types.
     */
    val scalarTypes: Map<String, String> = emptyMap(),
    /**
     * `@semanticNonNull` field annotations (loop6 L6-4): type name ->
     * field name -> semantically-non-null levels (0 = the field itself,
     * 1 = list elements, 2 = nested-list elements, ...; a bare
     * `@semanticNonNull` means level 0). Preserved from SDL because
     * relay-compiler 21.0.1 artifacts carry no per-field semantic
     * nullability metadata — only the query/fragment-level
     * `@throwOnFieldError` flag (`metadata.throwOnFieldError`), under
     * which codegen types these levels as non-null, matching the
     * compiler's TypeScript typegen.
     */
    val semanticNonNullLevels: Map<String, Map<String, Set<Int>>> = emptyMap(),
    /**
     * Fields annotated `@throwOnFieldError` in SDL (loop6 L6-4): type
     * name -> field names. relay-compiler 21.0.1 defines the directive
     * only on QUERY | FRAGMENT_DEFINITION and ignores field-definition
     * usage; codegen preserves it onto the reader selection as a
     * Kotlin-side extension so such fields throw on a stored field
     * error instead of reading as null.
     */
    val throwOnFieldErrorFields: Map<String, Set<String>> = emptyMap(),
) {
    public fun resolveFieldType(parentType: String, fieldName: String): GraphQLTypeRef? {
        types[parentType]?.get(fieldName)?.let { return it }
        // Fall back through implemented interfaces (transitively): SDL
        // requires concrete types to repeat interface fields, but
        // hand-maintained or partial SDL may not.
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(interfaces[parentType].orEmpty())
        while (queue.isNotEmpty()) {
            val iface = queue.removeFirst()
            if (!seen.add(iface)) continue
            types[iface]?.get(fieldName)?.let { return it }
            queue.addAll(interfaces[iface].orEmpty())
        }
        return null
    }

    public fun isAbstract(typeName: String): Boolean = possibleTypes.containsKey(typeName)

    /**
     * `@semanticNonNull` levels for [parentType].[fieldName], falling
     * back through implemented interfaces like [resolveFieldType];
     * empty when the field is not annotated.
     */
    public fun semanticNonNullLevels(parentType: String, fieldName: String): Set<Int> {
        semanticNonNullLevels[parentType]?.get(fieldName)?.let { return it }
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(interfaces[parentType].orEmpty())
        while (queue.isNotEmpty()) {
            val iface = queue.removeFirst()
            if (!seen.add(iface)) continue
            semanticNonNullLevels[iface]?.get(fieldName)?.let { return it }
            queue.addAll(interfaces[iface].orEmpty())
        }
        return emptySet()
    }

    /** Whether SDL annotates [parentType].[fieldName] `@throwOnFieldError` (interface fallback included). */
    public fun isThrowOnFieldErrorField(parentType: String, fieldName: String): Boolean {
        if (fieldName in throwOnFieldErrorFields[parentType].orEmpty()) return true
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(interfaces[parentType].orEmpty())
        while (queue.isNotEmpty()) {
            val iface = queue.removeFirst()
            if (!seen.add(iface)) continue
            if (fieldName in throwOnFieldErrorFields[iface].orEmpty()) return true
            queue.addAll(interfaces[iface].orEmpty())
        }
        return false
    }
}

/**
 * GraphQL SDL parser for the subset Kotlin code generation needs — and only
 * that subset. The official relay-compiler has already validated documents
 * against this schema; this parser performs no validation and extracts just
 * what artifacts do not carry:
 *
 * - object/interface field types (typed data classes),
 * - enum values and input-object fields + defaults (generated types),
 * - custom scalar names, `implements` clauses and union members
 *   (abstract-type possible types),
 * - directive definitions (name -> locations) and root type names,
 * - `@semanticNonNull(levels:)` and field-level `@throwOnFieldError`
 *   field annotations (loop6 L6-4), which artifacts do not carry.
 *
 * Everything else in the SDL is parsed and skipped correctly rather than
 * modeled: descriptions (string and block-string, including ones containing
 * braces, `#`, or fake definitions), directives on any definition/field/
 * enum value/input field (with nested object/list/string arguments),
 * field argument definitions with defaults, `extend` definitions (merged
 * into the base definition), and `schema`/`extend schema` blocks.
 * Field argument types are not retained (only which fields declare a
 * required argument, for ResolverData codegen): typed operation
 * variables come from the compiler-printed operation text, not the schema.
 *
 * Malformed SDL fails fast with a line/column error instead of silently
 * producing wrong types.
 */
public object GraphQLSchemaParser {

    public fun parse(sdl: String): GraphQLSchema = SdlParser(sdl).parseSchema()

    public fun parseTypeRef(raw: String): GraphQLTypeRef {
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

private sealed interface SdlToken {
    val line: Int
    val column: Int

    data class Name(val value: String, override val line: Int, override val column: Int) : SdlToken
    data class StringValue(val value: String, override val line: Int, override val column: Int) : SdlToken
    data class IntValue(val value: Number, override val line: Int, override val column: Int) : SdlToken
    data class FloatValue(val value: Double, override val line: Int, override val column: Int) : SdlToken
    data class Punct(val value: Char, override val line: Int, override val column: Int) : SdlToken
    data class End(override val line: Int, override val column: Int) : SdlToken
}

private class SdlLexer(private val sdl: String) {
    private var index = 0
    private var line = 1
    private var column = 1

    fun tokenize(): List<SdlToken> {
        val tokens = mutableListOf<SdlToken>()
        while (true) {
            skipIgnorable()
            if (index >= sdl.length) {
                tokens.add(SdlToken.End(line, column))
                return tokens
            }
            val startLine = line
            val startColumn = column
            val c = sdl[index]
            tokens.add(
                when {
                    c == '"' -> SdlToken.StringValue(readString(), startLine, startColumn)
                    c == '_' || c.isLetter() -> {
                        val start = index
                        while (index < sdl.length && (sdl[index] == '_' || sdl[index].isLetterOrDigit())) {
                            advance()
                        }
                        SdlToken.Name(sdl.substring(start, index), startLine, startColumn)
                    }
                    c == '-' || c.isDigit() -> readNumber(startLine, startColumn)
                    c in "{}()[]:=@|!&$" -> {
                        advance()
                        SdlToken.Punct(c, startLine, startColumn)
                    }
                    else -> error("Unexpected character '$c' in SDL at $startLine:$startColumn")
                },
            )
        }
    }

    private fun advance(): Char {
        val c = sdl[index++]
        if (c == '\n') {
            line++
            column = 1
        } else {
            column++
        }
        return c
    }

    private fun skipIgnorable() {
        while (index < sdl.length) {
            when (sdl[index]) {
                ' ', '\t', '\n', '\r', ',', '\uFEFF' -> advance()
                '#' -> while (index < sdl.length && sdl[index] != '\n') advance()
                else -> return
            }
        }
    }

    private fun readString(): String {
        // Block string: """...""" with \""" escape; spec dedent applied.
        if (sdl.startsWith("\"\"\"", index)) {
            repeat(3) { advance() }
            val raw = StringBuilder()
            while (index < sdl.length) {
                if (sdl.startsWith("\\\"\"\"", index)) {
                    raw.append("\"\"\"")
                    repeat(4) { advance() }
                } else if (sdl.startsWith("\"\"\"", index)) {
                    repeat(3) { advance() }
                    return dedentBlockString(raw.toString())
                } else {
                    raw.append(advance())
                }
            }
            error("Unterminated block string in SDL")
        }
        advance() // opening quote
        val sb = StringBuilder()
        while (index < sdl.length) {
            when (val c = advance()) {
                '"' -> return sb.toString()
                '\n', '\r' -> error("Unterminated string in SDL at $line:$column")
                '\\' -> {
                    if (index >= sdl.length) break
                    when (val esc = advance()) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> sb.append(readUnicodeEscape())
                        else -> error("Invalid string escape '\\$esc' in SDL at $line:$column")
                    }
                }
                else -> sb.append(c)
            }
        }
        error("Unterminated string in SDL")
    }

    private fun readUnicodeEscape(): String {
        if (index < sdl.length && sdl[index] == '{') {
            advance()
            val start = index
            while (index < sdl.length && sdl[index] != '}') advance()
            val hex = sdl.substring(start, index)
            if (index < sdl.length) advance() // }
            val codePoint = hex.toIntOrNull(16)
                ?: error("Invalid unicode escape '\\u{$hex}' in SDL at $line:$column")
            return String(Character.toChars(codePoint))
        }
        if (index + 4 > sdl.length) error("Truncated unicode escape in SDL at $line:$column")
        val hex = sdl.substring(index, index + 4)
        repeat(4) { advance() }
        val code = hex.toIntOrNull(16)
            ?: error("Invalid unicode escape '\\u$hex' in SDL at $line:$column")
        return code.toChar().toString()
    }

    /** GraphQL block-string dedent: strip common indent, trim blank edge lines. */
    private fun dedentBlockString(raw: String): String {
        val lines = raw.split('\n').map { it.removeSuffix("\r") }
        val commonIndent = lines.drop(1)
            .filter { it.isNotBlank() }
            .minOfOrNull { line -> line.takeWhile { it == ' ' || it == '\t' }.length }
            ?: 0
        val dedented = lines.mapIndexed { i, line ->
            if (i == 0) line else line.drop(minOf(commonIndent, line.length))
        }
        return dedented
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
            .joinToString("\n")
    }

    private fun readNumber(startLine: Int, startColumn: Int): SdlToken {
        val start = index
        if (sdl[index] == '-') advance()
        while (index < sdl.length && sdl[index].isDigit()) advance()
        var isFloat = false
        if (index < sdl.length && sdl[index] == '.') {
            isFloat = true
            advance()
            while (index < sdl.length && sdl[index].isDigit()) advance()
        }
        if (index < sdl.length && (sdl[index] == 'e' || sdl[index] == 'E')) {
            isFloat = true
            advance()
            if (index < sdl.length && (sdl[index] == '+' || sdl[index] == '-')) advance()
            while (index < sdl.length && sdl[index].isDigit()) advance()
        }
        val text = sdl.substring(start, index)
        return if (isFloat) {
            SdlToken.FloatValue(
                text.toDoubleOrNull() ?: error("Invalid float '$text' in SDL at $startLine:$startColumn"),
                startLine,
                startColumn,
            )
        } else {
            val value: Number = text.toIntOrNull() ?: text.toLongOrNull()
                ?: error("Invalid int '$text' in SDL at $startLine:$startColumn")
            SdlToken.IntValue(value, startLine, startColumn)
        }
    }
}

private class SdlParser(sdl: String) {
    private val tokens = SdlLexer(sdl).tokenize()
    private var pos = 0

    private val types = mutableMapOf<String, MutableMap<String, GraphQLTypeRef>>()
    private val enums = mutableMapOf<String, MutableList<String>>()
    private val inputs = mutableMapOf<String, MutableMap<String, GraphQLTypeRef>>()
    private val inputDefaults = mutableMapOf<String, MutableMap<String, Any?>>()
    private val scalars = mutableSetOf<String>()
    private val interfaces = mutableMapOf<String, MutableList<String>>()
    private val interfaceNames = mutableSetOf<String>()
    private val unionMembers = mutableMapOf<String, MutableSet<String>>()
    private val directiveDefinitions = mutableMapOf<String, List<String>>()
    private val rootTypes = mutableMapOf<String, String>()
    private val fieldsWithRequiredArguments = mutableMapOf<String, MutableSet<String>>()
    private val semanticNonNullLevels = mutableMapOf<String, MutableMap<String, Set<Int>>>()
    private val throwOnFieldErrorFields = mutableMapOf<String, MutableSet<String>>()

    private fun peek(): SdlToken = tokens[pos]
    private fun next(): SdlToken = tokens[pos++]

    private fun fail(message: String, token: SdlToken = peek()): Nothing =
        error("$message in SDL at ${token.line}:${token.column}")

    private fun peekName(value: String? = null): Boolean =
        (peek() as? SdlToken.Name)?.let { value == null || it.value == value } ?: false

    private fun peekPunct(value: Char): Boolean =
        (peek() as? SdlToken.Punct)?.value == value

    private fun expectPunct(value: Char) {
        if (!peekPunct(value)) fail("Expected '$value' but found ${describe(peek())}")
        next()
    }

    private fun expectName(what: String = "a name"): String {
        val token = next()
        return (token as? SdlToken.Name)?.value
            ?: fail("Expected $what but found ${describe(token)}", token)
    }

    private fun describe(token: SdlToken): String = when (token) {
        is SdlToken.Name -> "'${token.value}'"
        is SdlToken.StringValue -> "a string"
        is SdlToken.IntValue -> "'${token.value}'"
        is SdlToken.FloatValue -> "'${token.value}'"
        is SdlToken.Punct -> "'${token.value}'"
        is SdlToken.End -> "end of input"
    }

    /** Optional description string before a definition/field/value. */
    private fun skipDescription() {
        if (peek() is SdlToken.StringValue) next()
    }

    fun parseSchema(): GraphQLSchema {
        while (peek() !is SdlToken.End) {
            skipDescription()
            if (peek() is SdlToken.End) break
            val keyword = expectName("a definition keyword")
            when (keyword) {
                "scalar" -> parseScalar()
                "type" -> parseObjectLike(isInterface = false)
                "interface" -> parseObjectLike(isInterface = true)
                "enum" -> parseEnum()
                "input" -> parseInput()
                "union" -> parseUnion()
                "directive" -> parseDirectiveDefinition()
                "schema" -> parseSchemaDefinition()
                "extend" -> parseExtension()
                else -> fail("Unsupported SDL definition '$keyword'")
            }
        }
        return buildSchema()
    }

    private fun parseExtension() {
        val keyword = expectName("an extension keyword after 'extend'")
        when (keyword) {
            "scalar" -> parseScalar()
            "type" -> parseObjectLike(isInterface = false)
            "interface" -> parseObjectLike(isInterface = true)
            "enum" -> parseEnum()
            "input" -> parseInput()
            "union" -> parseUnion()
            "schema" -> parseSchemaDefinition()
            else -> fail("Unsupported SDL extension 'extend $keyword'")
        }
    }

    private fun parseScalar() {
        scalars.add(expectName("a scalar name"))
        skipDirectives()
    }

    private fun parseObjectLike(isInterface: Boolean) {
        val name = expectName(if (isInterface) "an interface name" else "a type name")
        if (isInterface) interfaceNames.add(name)
        if (peekName("implements")) {
            next()
            if (peekPunct('&')) next() // leading & is allowed
            val implemented = interfaces.getOrPut(name) { mutableListOf() }
            implemented.add(expectName("an interface name after 'implements'"))
            while (peekPunct('&')) {
                next()
                implemented.add(expectName("an interface name after '&'"))
            }
        }
        skipDirectives()
        val fields = types.getOrPut(name) { mutableMapOf() }
        if (!peekPunct('{')) return // extension with directives only
        next()
        while (!peekPunct('}')) {
            if (peek() is SdlToken.End) fail("Unterminated field block for '$name'")
            skipDescription()
            if (peekPunct('}')) break
            val fieldName = expectName("a field name in '$name'")
            if (peekPunct('(')) {
                val args = parseArgumentDefinitions()
                if (args.any { it.second }) {
                    fieldsWithRequiredArguments.getOrPut(name) { mutableSetOf() }.add(fieldName)
                } else {
                    fieldsWithRequiredArguments[name]?.remove(fieldName)
                }
            } else {
                // Redeclared (extend) without arguments: a previous
                // declaration's required-argument mark must not linger.
                fieldsWithRequiredArguments[name]?.remove(fieldName)
            }
            expectPunct(':')
            fields[fieldName] = parseTypeRef()
            // Preserve the directives codegen acts on (loop6 L6-4);
            // everything else is parsed and skipped as before. A later
            // `extend type` redeclaring the field without the directive
            // clears the annotation, matching field-type replacement.
            val directives = parseDirectives()
            val semantic = directives.firstOrNull { it.first == "semanticNonNull" }
            if (semantic != null) {
                val levels = (semantic.second["levels"] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() }
                    ?.toSet()
                    ?: setOf(0)
                semanticNonNullLevels.getOrPut(name) { mutableMapOf() }[fieldName] =
                    levels.ifEmpty { setOf(0) }
            } else {
                semanticNonNullLevels[name]?.remove(fieldName)
            }
            if (directives.any { it.first == "throwOnFieldError" }) {
                throwOnFieldErrorFields.getOrPut(name) { mutableSetOf() }.add(fieldName)
            } else {
                throwOnFieldErrorFields[name]?.remove(fieldName)
            }
        }
        next() // }
    }

    private fun parseEnum() {
        val name = expectName("an enum name")
        skipDirectives()
        val values = enums.getOrPut(name) { mutableListOf() }
        if (!peekPunct('{')) return
        next()
        while (!peekPunct('}')) {
            if (peek() is SdlToken.End) fail("Unterminated enum block for '$name'")
            skipDescription()
            if (peekPunct('}')) break
            val value = expectName("an enum value in '$name'")
            if (value !in values) values.add(value)
            skipDirectives()
        }
        next() // }
    }

    private fun parseInput() {
        val name = expectName("an input name")
        skipDirectives()
        val fields = inputs.getOrPut(name) { mutableMapOf() }
        if (!peekPunct('{')) return
        next()
        while (!peekPunct('}')) {
            if (peek() is SdlToken.End) fail("Unterminated input block for '$name'")
            skipDescription()
            if (peekPunct('}')) break
            val fieldName = expectName("an input field name in '$name'")
            expectPunct(':')
            fields[fieldName] = parseTypeRef()
            if (peekPunct('=')) {
                next()
                inputDefaults.getOrPut(name) { mutableMapOf() }[fieldName] = parseValue()
            } else {
                // Redeclared (extend input) without a default: the
                // previous declaration's default must not linger and
                // be sent over the server's (loop8).
                inputDefaults[name]?.remove(fieldName)
            }
            skipDirectives()
        }
        next() // }
    }

    private fun parseUnion() {
        val name = expectName("a union name")
        skipDirectives()
        val members = unionMembers.getOrPut(name) { mutableSetOf() }
        types.getOrPut(name) { mutableMapOf() }
        if (!peekPunct('=')) return // extension with directives only
        next()
        if (peekPunct('|')) next() // leading | is allowed
        members.add(expectName("a union member type"))
        while (peekPunct('|')) {
            next()
            members.add(expectName("a union member type after '|'"))
        }
    }

    private fun parseDirectiveDefinition() {
        expectPunct('@')
        val name = expectName("a directive name")
        if (peekPunct('(')) parseArgumentDefinitions()
        if (peekName("repeatable")) next()
        if (!peekName("on")) fail("Expected 'on' in directive definition '@$name'")
        next()
        if (peekPunct('|')) next()
        val locations = mutableListOf(expectName("a directive location"))
        while (peekPunct('|')) {
            next()
            locations.add(expectName("a directive location after '|'"))
        }
        directiveDefinitions[name] = locations
    }

    private fun parseSchemaDefinition() {
        skipDirectives()
        if (!peekPunct('{')) return // extend schema with directives only
        next()
        while (!peekPunct('}')) {
            if (peek() is SdlToken.End) fail("Unterminated schema block")
            val operation = expectName("a root operation kind in schema block")
            expectPunct(':')
            rootTypes[operation] = expectName("a root type name")
        }
        next() // }
    }

    /**
     * `(name: Type = default @directive, ...)` — argument types/defaults
     * are not retained beyond whether each argument is required
     * (non-null without a default), which ResolverData codegen needs.
     * Returns argument name -> required.
     */
    private fun parseArgumentDefinitions(): List<Pair<String, Boolean>> {
        val args = mutableListOf<Pair<String, Boolean>>()
        expectPunct('(')
        while (!peekPunct(')')) {
            if (peek() is SdlToken.End) fail("Unterminated argument definitions")
            skipDescription()
            if (peekPunct(')')) break
            val argName = expectName("an argument name")
            expectPunct(':')
            val argType = parseTypeRef()
            var hasDefault = false
            if (peekPunct('=')) {
                next()
                parseValue()
                hasDefault = true
            }
            skipDirectives()
            args.add(argName to (argType.nonNull && !hasDefault))
        }
        next() // )
        return args
    }

    private fun skipDirectives() {
        parseDirectives()
    }

    /** `@name(arg: value, ...) @other` — directive name -> argument values. */
    private fun parseDirectives(): List<Pair<String, Map<String, Any?>>> {
        val directives = mutableListOf<Pair<String, Map<String, Any?>>>()
        while (peekPunct('@')) {
            next()
            val directiveName = expectName("a directive name after '@'")
            val args = mutableMapOf<String, Any?>()
            if (peekPunct('(')) {
                next()
                while (!peekPunct(')')) {
                    if (peek() is SdlToken.End) fail("Unterminated directive arguments")
                    val argName = expectName("a directive argument name")
                    expectPunct(':')
                    args[argName] = parseValue()
                }
                next() // )
            }
            directives.add(directiveName to args)
        }
        return directives
    }

    private fun parseTypeRef(): GraphQLTypeRef {
        val base: GraphQLTypeRef = if (peekPunct('[')) {
            next()
            val element = parseTypeRef()
            expectPunct(']')
            GraphQLTypeRef.ListType(element, nonNull = false)
        } else {
            GraphQLTypeRef.Named(expectName("a type name"), nonNull = false)
        }
        return if (peekPunct('!')) {
            next()
            when (base) {
                is GraphQLTypeRef.Named -> base.copy(nonNull = true)
                is GraphQLTypeRef.ListType -> base.copy(nonNull = true)
            }
        } else {
            base
        }
    }

    /**
     * Constant value: string/block-string, number, boolean, null, enum name
     * (returned as its name string; the declared type disambiguates it from
     * a string default at codegen time), list, or input object — arbitrarily
     * nested, which is where the old regex parser broke on braces.
     */
    private fun parseValue(): Any? = when (val token = next()) {
        is SdlToken.StringValue -> token.value
        is SdlToken.IntValue -> token.value
        is SdlToken.FloatValue -> token.value
        is SdlToken.Name -> when (token.value) {
            "true" -> true
            "false" -> false
            "null" -> null
            else -> token.value // enum value
        }
        is SdlToken.Punct -> when (token.value) {
            '[' -> {
                val items = mutableListOf<Any?>()
                while (!peekPunct(']')) {
                    if (peek() is SdlToken.End) fail("Unterminated list value")
                    items.add(parseValue())
                }
                next() // ]
                items
            }
            '{' -> {
                val fields = linkedMapOf<String, Any?>()
                while (!peekPunct('}')) {
                    if (peek() is SdlToken.End) fail("Unterminated object value")
                    val fieldName = expectName("an object field name")
                    expectPunct(':')
                    fields[fieldName] = parseValue()
                }
                next() // }
                fields
            }
            '$' -> "$" + expectName("a variable name") // not valid SDL; tolerated
            else -> fail("Unexpected '${token.value}' where a value was expected", token)
        }
        is SdlToken.End -> fail("Unexpected end of input where a value was expected", token)
    }

    private fun buildSchema(): GraphQLSchema {
        val possibleTypes = mutableMapOf<String, MutableSet<String>>()
        for ((unionName, members) in unionMembers) {
            possibleTypes.getOrPut(unionName) { mutableSetOf() }.addAll(members)
        }
        // Concrete types implementing each interface, transitively through
        // interface-implements-interface chains.
        fun interfacesOf(typeName: String, seen: MutableSet<String> = mutableSetOf()): Set<String> {
            val result = mutableSetOf<String>()
            for (iface in interfaces[typeName].orEmpty()) {
                if (seen.add(iface)) {
                    result.add(iface)
                    result.addAll(interfacesOf(iface, seen))
                }
            }
            return result
        }
        for (typeName in types.keys) {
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
            types = types.mapValues { it.value.toMap() },
            enums = enums.mapValues { it.value.toList() },
            inputs = inputs.mapValues { it.value.toMap() },
            inputDefaults = inputDefaults.mapValues { it.value.toMap() },
            scalars = scalars.toSet(),
            interfaces = interfaces.mapValues { it.value.distinct() },
            possibleTypes = possibleTypes.mapValues { it.value.toSet() },
            directiveDefinitions = directiveDefinitions.toMap(),
            rootTypes = rootTypes.toMap(),
            fieldsWithRequiredArguments = fieldsWithRequiredArguments
                .filterValues { it.isNotEmpty() }
                .mapValues { it.value.toSet() },
            semanticNonNullLevels = semanticNonNullLevels
                .filterValues { it.isNotEmpty() }
                .mapValues { it.value.toMap() },
            throwOnFieldErrorFields = throwOnFieldErrorFields
                .filterValues { it.isNotEmpty() }
                .mapValues { it.value.toSet() },
        )
    }
}

/** Kotlin hard keywords; a GraphQL name colliding with one must be backticked in generated code. */
private val KOTLIN_HARD_KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in",
    "interface", "is", "null", "object", "package", "return", "super", "this", "throw",
    "true", "try", "typealias", "typeof", "val", "var", "when", "while",
)

/**
 * Renders a GraphQL name as a Kotlin identifier, backticking hard keywords
 * (GraphQL happily allows fields/enum values/variables named `object`, `when`,
 * `val`, ...). GraphQL names are always `[_A-Za-z][_0-9A-Za-z]*`, so keywords
 * are the only collision possible.
 */
internal fun kotlinIdentifier(name: String): String =
    if (name in KOTLIN_HARD_KEYWORDS) "`$name`" else name
