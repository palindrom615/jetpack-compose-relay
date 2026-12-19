package io.relaykotlin.runtime.network

/**
 * Parses standard GraphQL over HTTP `multipart/mixed` incremental delivery streams
 * (`@defer` / `@stream`) into [GraphQLResponse] chunks.
 *
 * [parse] is the whole-body convenience form. For true streaming (parity
 * item 23) use [MultipartIncrementalStreamParser], which emits each part
 * as soon as the following boundary delimiter has arrived and buffers only
 * the current (incomplete) part, never the whole body.
 */
public object MultipartIncrementalParser {

    public fun parse(body: String, boundary: String = "-"): List<GraphQLResponse> {
        val parser = MultipartIncrementalStreamParser(boundary)
        return parser.feed(body.encodeToByteArray()) + parser.finish()
    }

    /** Parses one complete part (headers + JSON body); null for preamble/epilogue. */
    internal fun parsePart(rawPart: String): GraphQLResponse? {
        val trimmed = rawPart.trim()
        if (trimmed.isEmpty() || trimmed == "--" || trimmed.startsWith("--")) return null
        // Split HTTP part headers from JSON body (CRLF CRLF or LF LF)
        val separatorIdx = trimmed.indexOf("\r\n\r\n").takeIf { it >= 0 }
            ?: trimmed.indexOf("\n\n").takeIf { it >= 0 }
            ?: return null
        val sepLen = if (trimmed.startsWith("\r\n\r\n", separatorIdx)) 4 else 2
        val jsonBody = trimmed.substring(separatorIdx + sepLen).trim()
        return if (jsonBody.startsWith("{")) {
            GraphQLJsonCodec.decodeResponse(jsonBody)
        } else {
            null
        }
    }

    /**
     * Extracts the `boundary` parameter from a `Content-Type` header value
     * (e.g. `multipart/mixed; boundary="graphql"`), or null when absent.
     */
    public fun boundaryFromContentType(contentType: String?): String? {
        if (contentType == null) return null
        for (part in contentType.split(';')) {
            val trimmed = part.trim()
            if (trimmed.startsWith("boundary=", ignoreCase = true)) {
                return trimmed.substringAfter('=').trim().trim('"').ifEmpty { null }
            }
        }
        return null
    }
}

/**
 * Incremental `multipart/mixed` parser (parity item 23): feed raw byte
 * chunks as they arrive from the transport; each [feed] returns the parts
 * completed by that chunk (a part is complete once the next
 * `--<boundary>` delimiter has been seen). [finish] flushes a trailing
 * part that had no following delimiter. Buffering is O(current part +
 * chunk), and a delimiter split across chunk boundaries is handled.
 * Byte-level buffering also means multi-byte UTF-8 sequences split across
 * chunks decode correctly, since parts are decoded only once complete.
 */
public class MultipartIncrementalStreamParser(boundary: String = "-") {
    private val delimiter: ByteArray = "--$boundary".encodeToByteArray()
    private var buffer: ByteArray = ByteArray(0)
    private var finished = false

    /** Bytes currently buffered (the incomplete current part). */
    public val bufferedBytes: Int get() = buffer.size

    public fun feed(chunk: ByteArray): List<GraphQLResponse> {
        check(!finished) { "MultipartIncrementalStreamParser.feed after finish()" }
        if (chunk.isEmpty()) return emptyList()
        buffer = buffer + chunk
        val responses = mutableListOf<GraphQLResponse>()
        while (true) {
            val first = indexOfDelimiter(buffer, 0)
            if (first < 0) {
                // No delimiter yet: everything is preamble except a possible
                // partial delimiter at the tail, which must be retained.
                val keep = partialDelimiterSuffixLength(buffer)
                if (keep < buffer.size) {
                    buffer = buffer.copyOfRange(buffer.size - keep, buffer.size)
                }
                break
            }
            val partStart = first + delimiter.size
            val next = indexOfDelimiter(buffer, partStart)
            if (next < 0) {
                // Wait for the delimiter that terminates this part. Any
                // preamble before the first delimiter is discarded (RFC
                // 2046), unless it is itself a complete part, which the
                // whole-body parser historically accepted.
                if (first > 0) {
                    MultipartIncrementalParser.parsePart(
                        buffer.copyOfRange(0, first).decodeToString(),
                    )?.let { responses.add(it) }
                    buffer = buffer.copyOfRange(first, buffer.size)
                }
                break
            }
            val part = buffer.copyOfRange(partStart, next).decodeToString()
            MultipartIncrementalParser.parsePart(part)?.let { responses.add(it) }
            buffer = buffer.copyOfRange(next, buffer.size)
        }
        return responses
    }

    public fun finish(): List<GraphQLResponse> {
        if (finished) return emptyList()
        finished = true
        val rest = buffer
        buffer = ByteArray(0)
        val first = indexOfDelimiter(rest, 0)
        if (first < 0) {
            return listOfNotNull(
                MultipartIncrementalParser.parsePart(rest.decodeToString()),
            )
        }
        val part = rest.copyOfRange(first + delimiter.size, rest.size).decodeToString()
        return listOfNotNull(MultipartIncrementalParser.parsePart(part))
    }

    private fun indexOfDelimiter(bytes: ByteArray, fromIndex: Int): Int {
        if (delimiter.isEmpty() || bytes.size - fromIndex < delimiter.size) return -1
        outer@ for (i in fromIndex..bytes.size - delimiter.size) {
            for (j in delimiter.indices) {
                if (bytes[i + j] != delimiter[j]) continue@outer
            }
            return i
        }
        return -1
    }

    /** Length of the longest buffer suffix that is a proper prefix of the delimiter. */
    private fun partialDelimiterSuffixLength(bytes: ByteArray): Int {
        val max = minOf(bytes.size, delimiter.size - 1)
        for (len in max downTo 1) {
            var matches = true
            for (j in 0 until len) {
                if (bytes[bytes.size - len + j] != delimiter[j]) {
                    matches = false
                    break
                }
            }
            if (matches) return len
        }
        return 0
    }
}
