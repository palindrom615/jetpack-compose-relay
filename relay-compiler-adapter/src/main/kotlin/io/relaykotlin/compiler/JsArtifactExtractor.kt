package io.relaykotlin.compiler

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Extracts the artifact object from a relay-compiler JS or TS artifact file.
 *
 * Real relay-compiler output is not JSON: it is a JS module that factors
 * shared subtrees into `v0`, `v1`, ... variables inside an IIFE, assigns the
 * result to `node`, stamps `(node).hash = "..."` (TS: `(node as any).hash`),
 * and exports it. TS artifacts additionally carry imports, `export type`
 * declarations, and a type annotation on `node`; Flow artifacts carry
 * Flow type comments.
 *
 * This is a deliberately small evaluator for exactly that shape: object /
 * array / string / number / boolean / null literals, references to previously
 * declared variables, spread of literal objects/arrays, and an immediately
 * invoked `function` (or arrow) whose body declares shared variables and
 * returns the artifact. Anything outside that shape fails with a clear
 * message instead of being silently mis-parsed.
 */
internal object JsArtifactExtractor {

    fun extract(content: String): JsonObject {
        val tokens = tokenize(content)
        val parser = Parser(tokens)
        val value = parser.parseModule()
        return value.toJsonElement() as? JsonObject
            ?: error("Relay artifact 'node' did not evaluate to an object")
    }

    private fun Any?.toJsonElement(): JsonElement = when (this) {
        null -> JsonNull
        is String -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        is Long -> JsonPrimitive(this)
        is Int -> JsonPrimitive(this)
        is Double -> JsonPrimitive(this)
        is List<*> -> JsonArray(map { it.toJsonElement() })
        is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJsonElement() })
        else -> error("Unsupported value in Relay artifact: $this")
    }

    // --- Tokenizer ---

    private sealed interface Token {
        data class Ident(val name: String) : Token
        data class Str(val value: String) : Token
        data class Num(val raw: String) : Token
        data class Punct(val symbol: String) : Token
    }

    private fun tokenize(content: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        val n = content.length
        while (i < n) {
            val c = content[i]
            when {
                c.isWhitespace() -> i++
                c == '/' && i + 1 < n && content[i + 1] == '/' -> {
                    while (i < n && content[i] != '\n') i++
                }
                c == '/' && i + 1 < n && content[i + 1] == '*' -> {
                    val end = content.indexOf("*/", i + 2)
                    require(end >= 0) { "Unterminated block comment in Relay artifact" }
                    i = end + 2
                }
                c == '"' || c == '\'' || c == '`' -> {
                    val (value, next) = readString(content, i)
                    tokens.add(Token.Str(value))
                    i = next
                }
                c.isDigit() || (c == '.' && i + 1 < n && content[i + 1].isDigit()) -> {
                    var j = i
                    if (c == '0' && i + 1 < n && (content[i + 1] == 'x' || content[i + 1] == 'X')) {
                        j = i + 2
                        while (j < n && (content[j].isDigit() || content[j] in 'a'..'f' || content[j] in 'A'..'F')) j++
                    } else {
                        while (j < n && (content[j].isDigit() || content[j] == '.' ||
                                content[j] == 'e' || content[j] == 'E' ||
                                ((content[j] == '+' || content[j] == '-') && j > i &&
                                    (content[j - 1] == 'e' || content[j - 1] == 'E')))
                        ) j++
                    }
                    tokens.add(Token.Num(content.substring(i, j)))
                    i = j
                }
                c.isLetter() || c == '_' || c == '$' -> {
                    var j = i
                    while (j < n && (content[j].isLetterOrDigit() || content[j] == '_' || content[j] == '$')) j++
                    tokens.add(Token.Ident(content.substring(i, j)))
                    i = j
                }
                content.startsWith("...", i) -> {
                    tokens.add(Token.Punct("..."))
                    i += 3
                }
                content.startsWith("=>", i) -> {
                    tokens.add(Token.Punct("=>"))
                    i += 2
                }
                else -> {
                    tokens.add(Token.Punct(c.toString()))
                    i++
                }
            }
        }
        return tokens
    }

    private fun readString(content: String, start: Int): Pair<String, Int> {
        val quote = content[start]
        val sb = StringBuilder()
        var i = start + 1
        while (i < content.length) {
            val c = content[i]
            when {
                c == quote -> return sb.toString() to i + 1
                quote == '`' && c == '$' && i + 1 < content.length && content[i + 1] == '{' ->
                    error("Template literal interpolation is not supported in Relay artifacts")
                c == '\\' && i + 1 < content.length -> {
                    val e = content[i + 1]
                    when (e) {
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'b' -> { sb.append('\b'); i += 2 }
                        'f' -> { sb.append('\u000C'); i += 2 }
                        'v' -> { sb.append('\u000B'); i += 2 }
                        '0' -> { sb.append('\u0000'); i += 2 }
                        '\n' -> i += 2 // line continuation
                        'x' -> {
                            sb.append(content.substring(i + 2, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        'u' -> {
                            if (i + 2 < content.length && content[i + 2] == '{') {
                                val close = content.indexOf('}', i + 3)
                                require(close > 0) { "Bad unicode escape in Relay artifact string" }
                                sb.appendCodePoint(content.substring(i + 3, close).toInt(16))
                                i = close + 1
                            } else {
                                sb.append(content.substring(i + 2, i + 6).toInt(16).toChar())
                                i += 6
                            }
                        }
                        else -> { sb.append(e); i += 2 }
                    }
                }
                else -> { sb.append(c); i++ }
            }
        }
        error("Unterminated string in Relay artifact")
    }

    // --- Parser / evaluator ---

    private class Parser(private val tokens: List<Token>) {
        private var pos = 0
        private val env = mutableMapOf<String, Any?>()

        private fun peek(): Token? = tokens.getOrNull(pos)
        private fun next(): Token = tokens.getOrNull(pos++)
            ?: error("Unexpected end of Relay artifact")
        private fun peekIdent(name: String): Boolean =
            (peek() as? Token.Ident)?.name == name
        private fun peekPunct(symbol: String): Boolean =
            (peek() as? Token.Punct)?.symbol == symbol
        private fun expectPunct(symbol: String) {
            val t = next()
            require(t is Token.Punct && t.symbol == symbol) {
                "Expected '$symbol' in Relay artifact but found $t"
            }
        }

        /**
         * Scans top-level statements for variable declarations, evaluating
         * shared `vN` variables and returning the value assigned to `node`.
         * Imports, type declarations, the `.hash` stamp, and the export
         * statement are skipped token by token (strings are single tokens,
         * so their contents can never look like declarations).
         */
        fun parseModule(): Any? {
            while (pos < tokens.size) {
                val t = peek()
                if (t is Token.Ident && t.name in setOf("var", "let", "const")) {
                    next()
                    parseDeclarations(env)?.let { return it }
                } else {
                    pos++
                }
            }
            // Fallback: `module.exports = <expr>` / `export default <expr>`
            pos = 0
            while (pos < tokens.size) {
                when {
                    peekIdent("module") -> {
                        val save = pos
                        pos++
                        if (peekPunct(".")) {
                            pos++
                            if (peekIdent("exports")) {
                                pos++
                                if (peekPunct("=")) {
                                    pos++
                                    return parseExpression(env)
                                }
                            }
                        }
                        pos = save + 1
                    }
                    peekIdent("export") -> {
                        val save = pos
                        pos++
                        if (peekIdent("default")) {
                            pos++
                            return parseExpression(env)
                        }
                        pos = save + 1
                    }
                    else -> pos++
                }
            }
            error(
                "Could not find 'node' assignment, 'module.exports', or 'export default' " +
                    "in Relay artifact; is this a relay-compiler JS/TS artifact?",
            )
        }

        /**
         * Parses a comma-separated declarator list after var/let/const.
         * Returns the value if `node` was declared, else null.
         */
        private fun parseDeclarations(scope: MutableMap<String, Any?>): Any? {
            while (true) {
                val nameToken = next()
                require(nameToken is Token.Ident) {
                    "Expected variable name in Relay artifact declaration but found $nameToken"
                }
                if (peekPunct(":")) {
                    // TS type annotation: skip to '=' / ',' / ';' at depth 0.
                    pos++
                    skipTypeAnnotation()
                }
                var value: Any? = null
                if (peekPunct("=")) {
                    pos++
                    value = parseExpression(scope)
                }
                if (nameToken.name == "node") return value
                scope[nameToken.name] = value
                when {
                    peekPunct(",") -> pos++
                    peekPunct(";") -> { pos++; return null }
                    else -> return null
                }
            }
        }

        private fun skipTypeAnnotation() {
            var depth = 0
            while (pos < tokens.size) {
                val t = peek()
                if (t is Token.Punct) {
                    when (t.symbol) {
                        "<", "(", "[", "{" -> depth++
                        ">", ")", "]", "}" -> if (depth > 0) depth-- else return
                        "=", ",", ";" -> if (depth == 0) return
                    }
                }
                pos++
            }
        }

        private fun parseExpression(scope: Map<String, Any?>): Any? {
            var value = parsePrimary(scope)
            // Member access on a require(): `require('../src/Client').greeting`
            // (Relay Resolver resolverModule) reduces to "Client.greeting".
            while (peekPunct(".")) {
                pos++
                val member = next()
                require(member is Token.Ident) {
                    "Expected member name after '.' in Relay artifact but found $member"
                }
                value = "$value.${member.name}"
            }
            // Client-edge resolverModule (loop6 L6-1):
            // `require('relay-runtime/experimental').resolverDataInjector(
            //   require('./LocalProfile____relay_model_instance.graphql'),
            //   require('../src/Edges').displayName,
            //   '__relay_model_instance', true)`
            // The injector wraps a field/model resolver on a client type;
            // Kotlin registers the implementation directly, so reduce to
            // the wrapped resolver module ("Edges.displayName").
            if (peekPunct("(")) {
                val callee = value as? String
                require(callee != null && callee.endsWith(".resolverDataInjector")) {
                    "Unsupported function call '$callee' in Relay artifact; only " +
                        "relay-runtime/experimental resolverDataInjector(...) is modeled"
                }
                pos++
                val args = mutableListOf<Any?>()
                if (!peekPunct(")")) {
                    while (true) {
                        args.add(parseExpression(scope))
                        if (peekPunct(",")) pos++ else break
                    }
                }
                expectPunct(")")
                require(args.size >= 2 && args[1] is String) {
                    "resolverDataInjector in Relay artifact must wrap a resolver " +
                        "module require, was: $args"
                }
                value = args[1]
            }
            // TS `expr as Type` cast.
            if (peekIdent("as")) {
                pos++
                skipTypeAnnotation()
            }
            return value
        }

        private fun parsePrimary(scope: Map<String, Any?>): Any? {
            return when (val t = next()) {
                is Token.Str -> t.value
                is Token.Num -> parseNumber(t.raw)
                is Token.Ident -> when (t.name) {
                    "true" -> true
                    "false" -> false
                    "null", "undefined" -> null
                    "function" -> error(
                        "Bare function expression in Relay artifact; only an immediately " +
                            "invoked function returning the artifact is supported",
                    )
                    "require" -> {
                        // Real relay-compiler emits
                        // `metadata.refetch.operation = require('./FooPaginationQuery.graphql')`.
                        // The Kotlin adapter references the generated refetch
                        // query object by name, so reduce the require to the
                        // artifact file name ('FooPaginationQuery.graphql').
                        expectPunct("(")
                        val arg = next()
                        require(arg is Token.Str) {
                            "Expected string argument to require() in Relay artifact but found $arg"
                        }
                        expectPunct(")")
                        arg.value.substringAfterLast('/')
                    }
                    else -> {
                        if (peekPunct("=>")) error("Arrow function in Relay artifact must be parenthesized and invoked")
                        if (!scope.containsKey(t.name)) {
                            error("Unknown variable '${t.name}' referenced in Relay artifact")
                        }
                        scope[t.name]
                    }
                }
                is Token.Punct -> when (t.symbol) {
                    "{" -> parseObject(scope)
                    "[" -> parseArray(scope)
                    "-" -> when (val v = parsePrimary(scope)) {
                        is Long -> -v
                        is Double -> -v
                        else -> error("Unary '-' on non-number in Relay artifact")
                    }
                    "+" -> parsePrimary(scope)
                    "(" -> parseParenthesized(scope)
                    else -> error("Unexpected '${t.symbol}' in Relay artifact expression")
                }
            }
        }

        /**
         * `(function () { var v0 = ...; return {...}; })()`, arrow-IIFE, or a
         * plain parenthesized expression.
         */
        private fun parseParenthesized(scope: Map<String, Any?>): Any? {
            if (peekIdent("function")) {
                pos++ // function
                if (peek() is Token.Ident) pos++ // optional name
                expectPunct("(")
                skipUntilCloseParen() // parameters (relay-compiler emits none)
                expectPunct("{")
                val result = parseFunctionBody(scope)
                expectPunct(")")
                expectInvocation()
                return result
            }
            // Arrow IIFE: `(() => { ... })()` / `(() => expr)()`
            val save = pos
            if (peekPunct("(")) {
                pos++
                skipUntilCloseParen()
                if (peekPunct("=>")) {
                    pos++
                    val result = if (peekPunct("{")) {
                        pos++
                        parseFunctionBody(scope)
                    } else {
                        parseExpression(scope)
                    }
                    expectPunct(")")
                    expectInvocation()
                    return result
                }
                pos = save
            }
            val value = parseExpression(scope)
            expectPunct(")")
            return value
        }

        private fun expectInvocation() {
            expectPunct("(")
            skipUntilCloseParen()
        }

        private fun skipUntilCloseParen() {
            var depth = 1
            while (pos < tokens.size) {
                val t = next()
                if (t is Token.Punct) {
                    if (t.symbol == "(") depth++
                    if (t.symbol == ")") {
                        depth--
                        if (depth == 0) return
                    }
                }
            }
            error("Unbalanced parentheses in Relay artifact")
        }

        /** Body after the opening `{`; consumes through the matching `}`. */
        private fun parseFunctionBody(scope: Map<String, Any?>): Any? {
            val local = scope.toMutableMap()
            var result: Any? = null
            var returned = false
            while (true) {
                val t = peek() ?: error("Unterminated function body in Relay artifact")
                when {
                    t is Token.Punct && t.symbol == "}" -> {
                        pos++
                        if (!returned) error("Artifact IIFE did not return a value")
                        return result
                    }
                    t is Token.Ident && t.name in setOf("var", "let", "const") -> {
                        pos++
                        parseDeclarations(local)
                    }
                    t is Token.Ident && t.name == "return" -> {
                        pos++
                        result = parseExpression(local)
                        returned = true
                        if (peekPunct(";")) pos++
                    }
                    t is Token.Str -> { // e.g. "use strict";
                        pos++
                        if (peekPunct(";")) pos++
                    }
                    t is Token.Punct && t.symbol == ";" -> pos++
                    else -> error("Unsupported statement in Relay artifact IIFE: $t")
                }
            }
        }

        private fun parseObject(scope: Map<String, Any?>): Map<String, Any?> {
            val map = linkedMapOf<String, Any?>()
            while (true) {
                when {
                    peekPunct("}") -> { pos++; return map }
                    peekPunct("...") -> {
                        pos++
                        val spread = parseExpression(scope) as? Map<*, *>
                            ?: error("Spread of non-object in Relay artifact")
                        for ((k, v) in spread) map[k.toString()] = v
                    }
                    else -> {
                        val key = when (val kt = next()) {
                            is Token.Str -> kt.value
                            is Token.Ident -> kt.name
                            is Token.Num -> kt.raw
                            else -> error("Expected object key in Relay artifact but found $kt")
                        }
                        if (peekPunct(":")) {
                            pos++
                            map[key] = parseExpression(scope)
                        } else {
                            // Shorthand {v0}
                            if (!scope.containsKey(key)) {
                                error("Unknown variable '$key' referenced in Relay artifact")
                            }
                            map[key] = scope[key]
                        }
                    }
                }
                when {
                    peekPunct(",") -> pos++
                    peekPunct("}") -> { pos++; return map }
                    else -> error("Expected ',' or '}' in Relay artifact object but found ${peek()}")
                }
            }
        }

        private fun parseArray(scope: Map<String, Any?>): List<Any?> {
            val list = mutableListOf<Any?>()
            while (true) {
                when {
                    peekPunct("]") -> { pos++; return list }
                    peekPunct(",") -> { list.add(null); pos++ } // hole
                    peekPunct("...") -> {
                        pos++
                        val spread = parseExpression(scope) as? List<*>
                            ?: error("Spread of non-array in Relay artifact")
                        list.addAll(spread)
                        if (peekPunct(",")) pos++
                    }
                    else -> {
                        list.add(parseExpression(scope))
                        when {
                            peekPunct(",") -> pos++
                            peekPunct("]") -> { pos++; return list }
                            else -> error("Expected ',' or ']' in Relay artifact array but found ${peek()}")
                        }
                    }
                }
            }
        }

        private fun parseNumber(raw: String): Any {
            if (raw.startsWith("0x") || raw.startsWith("0X")) {
                return raw.substring(2).toLong(16)
            }
            return raw.toLongOrNull() ?: raw.toDoubleOrNull()
                ?: error("Bad number '$raw' in Relay artifact")
        }
    }
}
