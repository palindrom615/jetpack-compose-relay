package io.github.palindrom615.relay.runtime.query

import io.github.palindrom615.relay.runtime.RelayInternalApi

/**
 * Live/polling metadata for a query operation, mirroring the
 * relay-compiler artifact shape `params.metadata.live` (loop5 L5-3).
 *
 * Verified against the pinned official relay-compiler 21.0.1:
 * - `@client_polling(interval: 5000)` (directive declared in the schema or
 *   in a client schema extension) lowers to
 *   `params.metadata = {live: {polling_interval: 5000}}`.
 * - `@live` alone lowers to **no** metadata (`params.metadata` stays the
 *   default `{}`); the compiler-adapter recovers it from the operation
 *   text, which retains `@live` only when the directive is declared in
 *   the main schema (declared via `schemaExtensions` it is stripped from
 *   the text and the artifact is indistinguishable from a plain query).
 *   Such a query gets `LiveQueryMetadata(pollingIntervalMs = null)`.
 * - `@live @client_polling(interval: N)` lowers to the same
 *   `polling_interval` metadata as `@client_polling` alone; polling wins
 *   at runtime (it needs no live-query server support).
 *
 * Presence of this metadata makes `useLazyLoadQuery` and `loadQuery`
 * auto-start polling (when [pollingIntervalMs] is set) or a live
 * subscription stream (otherwise) for the lifetime of the composition /
 * preloaded handle. See `docs/live-polling-and-entrypoints.md`.
 */
public data class LiveQueryMetadata(
    /** `@client_polling(interval:)` in milliseconds; null for plain `@live`. */
    val pollingIntervalMs: Long? = null,
) {
    init {
        require(pollingIntervalMs == null || pollingIntervalMs > 0) {
            "Polling interval must be positive, was $pollingIntervalMs " +
                "(@client_polling(interval:) must be a positive literal number of milliseconds)"
        }
    }
}

/**
 * Operation metadata from relay-compiler `params.metadata`. Only the
 * `live` entry is modeled; unknown metadata keys emitted by other
 * compiler versions are ignored by the adapter rather than failing.
 */
public data class RequestMetadata(
    val live: LiveQueryMetadata? = null,
)

/** One directive on an operation definition header, with its source span. */
@RelayInternalApi
public data class OperationHeaderDirective(
    val name: String,
    /** Raw text between the argument parentheses, or null when absent. */
    val argumentsText: String?,
    /** Inclusive start offset of `@` in the operation text. */
    val start: Int,
    /** Exclusive end offset (after the name / closing parenthesis). */
    val end: Int,
)

/**
 * Scans the header of the first operation definition in [operationText]
 * (`query Foo($id: ID!) @live @client_polling(interval: 5000) { ... }`)
 * and returns its directives in order.
 *
 * Only the header is scanned: scanning stops at the selection-set `{`
 * at parenthesis depth 0, so directives on fields/fragment spreads
 * inside the selection set, variable directives inside the variable
 * definitions, and `@live`-looking text inside string/block-string
 * defaults or comments are never reported. This is not a GraphQL
 * parser — the text is the compiler's own validated printing (or a
 * hand-built equivalent); malformed text simply yields fewer/no
 * directives instead of throwing.
 */
@RelayInternalApi
public fun parseOperationHeaderDirectives(
    operationText: String,
): List<OperationHeaderDirective> {
    val text = operationText
    val result = mutableListOf<OperationHeaderDirective>()
    var i = 0
    var parenDepth = 0

    fun skipString() {
        if (text.startsWith("\"\"\"", i)) {
            val end = text.indexOf("\"\"\"", i + 3)
            i = if (end < 0) text.length else end + 3
        } else {
            i++ // opening quote
            while (i < text.length) {
                when (text[i]) {
                    '\\' -> i += 2
                    '"' -> {
                        i++
                        return
                    }
                    else -> i++
                }
            }
        }
    }

    fun skipComment() {
        while (i < text.length && text[i] != '\n') i++
    }

    // Skips a balanced (...) group starting at text[i] == '('; returns the
    // inner text, or null when unbalanced (i ends at text.length).
    fun skipParenthesized(): String? {
        val innerStart = i + 1
        var depth = 0
        while (i < text.length) {
            when (text[i]) {
                '"' -> skipString()
                '#' -> skipComment()
                '(' -> {
                    depth++
                    i++
                }
                ')' -> {
                    depth--
                    if (depth == 0) {
                        val inner = text.substring(innerStart, i)
                        i++
                        return inner
                    }
                    i++
                }
                else -> i++
            }
        }
        return null
    }

    while (i < text.length) {
        when (text[i]) {
            '"' -> skipString()
            '#' -> skipComment()
            '(' -> {
                parenDepth++
                i++
            }
            ')' -> {
                if (parenDepth > 0) parenDepth--
                i++
            }
            '{' -> {
                // Selection set of the operation (object defaults live
                // inside the variable-definition parentheses).
                if (parenDepth == 0) return result
                i++
            }
            '@' -> {
                if (parenDepth > 0) {
                    // Variable directive, e.g. query Q($x: Int @foo) — not
                    // an operation directive.
                    i++
                    continue
                }
                val start = i
                i++
                val nameStart = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                if (nameStart == i) continue
                val name = text.substring(nameStart, i)
                // Optional arguments, allowing whitespace/comments between
                // the name and '(' as GraphQL permits.
                var j = i
                while (j < text.length && (text[j].isWhitespace() || text[j] == ',')) j++
                var argumentsText: String? = null
                if (j < text.length && text[j] == '(') {
                    i = j
                    argumentsText = skipParenthesized()
                }
                result.add(OperationHeaderDirective(name, argumentsText, start, i))
            }
            else -> i++
        }
    }
    return result
}

/**
 * Removes operation-level `@live` / `@client_polling(...)` directives
 * from [operationText], leaving everything else (including same-named
 * directives inside the selection set and string literals) untouched.
 * One space following a removed directive is consumed with it, so
 * compiler-printed `query Foo @live {` becomes `query Foo {` (string
 * defaults in the header are never rewritten).
 *
 * The directives are client-side instructions: when they are declared
 * in the schema fed to relay-compiler, the printed operation text
 * retains them, but the actual GraphQL server usually does not declare
 * them and would reject the document as an unknown directive. The
 * built-in HTTP/graphql-ws transports therefore send the stripped text
 * (see [textForNetwork]); custom fetch/subscribe functions that build
 * their own payloads should do the same.
 */
@OptIn(RelayInternalApi::class)
public fun stripLivePollingDirectives(operationText: String): String {
    val directives = parseOperationHeaderDirectives(operationText)
        .filter { it.name == "live" || it.name == "client_polling" }
    if (directives.isEmpty()) return operationText
    val builder = StringBuilder(operationText.length)
    var cursor = 0
    for (directive in directives) {
        builder.append(operationText, cursor, directive.start)
        cursor = directive.end
        // Consume one following space: "query Foo @live {" would
        // otherwise become "query Foo  {".
        if (cursor < operationText.length && operationText[cursor] == ' ') cursor++
    }
    builder.append(operationText, cursor, operationText.length)
    return builder.toString()
}

/**
 * The operation text to send to the server: [RequestParameters.text]
 * with operation-level `@live`/`@client_polling` directives stripped
 * when this request carries live/polling [RequestParameters.metadata]
 * (they are client-side instructions; see [stripLivePollingDirectives]).
 * Requests without live metadata are returned unchanged, so a
 * hand-built request that deliberately sends `@live` to a
 * live-query-capable server keeps doing so.
 */
public fun RequestParameters.textForNetwork(): String? =
    text?.let { if (metadata?.live != null) stripLivePollingDirectives(it) else it }
