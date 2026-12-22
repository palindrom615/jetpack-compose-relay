package io.github.palindrom615.relay.runtime.network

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
 * `--<boundary>` delimiter line has been seen). [finish] flushes a trailing
 * part that had no following delimiter. Byte-level buffering also means
 * multi-byte UTF-8 sequences split across chunks decode correctly, since
 * parts are decoded only once complete.
 *
 * Delimiters are line-anchored (loop8, RFC 2046): `--<boundary>` counts
 * only at the start of the stream or right after a LF, and only when
 * followed by `--` (closing), transport padding, CR/LF, or the end of
 * the buffered data. The previous anywhere-match cut a part in the
 * middle of a JSON string that merely contained the delimiter text
 * (e.g. `"foo --- bar"` with boundary `-`).
 *
 * Buffering is linear and bounded (loop8): appends are amortized
 * (capacity-doubling buffer with a start offset, no per-feed copy of
 * the retained part) and delimiter scanning resumes where the previous
 * feed stopped instead of rescanning the part from zero, so feeding a
 * large part in small chunks is O(part), not O(part²). A single part
 * (plus preamble) larger than [maxBufferedBytes] fails with
 * [IllegalStateException] instead of buffering without bound.
 */
public class MultipartIncrementalStreamParser(
    boundary: String = "-",
    maxBufferedBytes: Int = DEFAULT_MAX_BUFFERED_BYTES,
) {
    init {
        require(maxBufferedBytes > 0) {
            "maxBufferedBytes must be > 0, was $maxBufferedBytes"
        }
    }

    private val delimiter: ByteArray = "--$boundary".encodeToByteArray()

    // Growable buffer; live bytes are buffer[start until size].
    private var buffer: ByteArray = ByteArray(8192)
    private var start: Int = 0
    private var size: Int = 0

    // Absolute index into buffer from which the next delimiter scan
    // resumes; everything before it is known to contain no delimiter
    // line start (except the retained first delimiter itself).
    private var scanFrom: Int = 0
    private var scanPinned: Boolean = false

    // Index of the first (opening) delimiter of the current part, or
    // -1 while still in the preamble. partContentStart is where the
    // part's own bytes begin (just past the delimiter line).
    private var firstDelimiter: Int = -1
    private var partContentStart: Int = -1
    private var atStreamStart: Boolean = true
    private var finished = false

    /** Upper bound on buffered bytes for one incomplete part (loop8). */
    private val maxBufferedBytes: Int = maxBufferedBytes

    /** Bytes currently buffered (the incomplete current part). */
    public val bufferedBytes: Int get() = size - start

    public fun feed(chunk: ByteArray): List<GraphQLResponse> {
        check(!finished) { "MultipartIncrementalStreamParser.feed after finish()" }
        if (chunk.isEmpty()) return emptyList()
        append(chunk)
        val responses = mutableListOf<GraphQLResponse>()
        while (true) {
            if (firstDelimiter < 0) {
                val first = indexOfDelimiterLine(maxOf(start, scanFrom))
                if (first < 0) {
                    // No delimiter yet: everything is preamble except a
                    // possible partial delimiter line at the tail.
                    discardPreambleTail()
                    break
                }
                if (first > start) {
                    // Historical whole-body behavior: a preamble that
                    // is itself a complete part is still delivered.
                    MultipartIncrementalParser.parsePart(
                        buffer.decodeToString(start, first),
                    )?.let { responses.add(it) }
                }
                firstDelimiter = first
                partContentStart = first + delimiter.size
                scanFrom = partContentStart
                continue
            }
            val next = indexOfDelimiterLine(maxOf(partContentStart, scanFrom))
            if (next < 0) {
                // Resume the next scan near the tail: a delimiter line
                // starting earlier would already be fully buffered and
                // have been accepted or rejected, except one whose
                // trailing padding runs to the end of the buffer
                // (indexOfDelimiterLine records that in scanFrom).
                if (!scanPinned) {
                    scanFrom = maxOf(scanFrom, size - delimiter.size - 2)
                }
                scanPinned = false
                break
            }
            val part = buffer.decodeToString(partContentStart, next)
            MultipartIncrementalParser.parsePart(part)?.let { responses.add(it) }
            // The delimiter that ended this part opens the next one.
            firstDelimiter = next
            partContentStart = next + delimiter.size
            scanFrom = partContentStart
            compactIfNeeded()
        }
        // Bound checked on what remains buffered (one incomplete
        // part), not on the chunk: a large chunk of many complete
        // parts is fine, a single part growing without a delimiter
        // is not.
        if (bufferedBytes > maxBufferedBytes) {
            throw IllegalStateException(
                "Multipart part exceeds $maxBufferedBytes buffered bytes; " +
                    "refusing to buffer without bound",
            )
        }
        return responses
    }

    public fun finish(): List<GraphQLResponse> {
        if (finished) return emptyList()
        finished = true
        val responses = if (firstDelimiter < 0) {
            listOfNotNull(
                MultipartIncrementalParser.parsePart(buffer.decodeToString(start, size)),
            )
        } else {
            listOfNotNull(
                MultipartIncrementalParser.parsePart(
                    buffer.decodeToString(partContentStart, size),
                ),
            )
        }
        start = 0
        size = 0
        firstDelimiter = -1
        partContentStart = -1
        scanFrom = 0
        return responses
    }

    private fun append(chunk: ByteArray) {
        if (size + chunk.size > buffer.size) {
            compact()
            if (size + chunk.size > buffer.size) {
                var capacity = buffer.size
                while (capacity < size + chunk.size) capacity *= 2
                buffer = buffer.copyOf(capacity)
            }
        }
        chunk.copyInto(buffer, size)
        size += chunk.size
    }

    /** Drops consumed bytes before [start], shifting the live range to 0. */
    private fun compact() {
        if (start == 0) return
        buffer.copyInto(buffer, 0, start, size)
        size -= start
        if (firstDelimiter >= 0) firstDelimiter -= start
        if (partContentStart >= 0) partContentStart -= start
        scanFrom = maxOf(0, scanFrom - start)
        start = 0
    }

    /**
     * After emitting a part, everything before its closing delimiter is
     * dead. Advance [start] to it and compact once the dead prefix is
     * large, keeping total copying linear.
     */
    private fun compactIfNeeded() {
        if (firstDelimiter > start) {
            start = firstDelimiter
            atStreamStart = false
            if (start >= COMPACT_THRESHOLD) compact()
        }
    }

    /**
     * Preamble with no delimiter line yet: retain only a tail that
     * could still become one — a suffix that is a proper prefix of
     * `\n--<boundary>` (or of `--<boundary>` at the stream start) —
     * and discard the rest. Keeps preamble buffering O(delimiter).
     */
    private fun discardPreambleTail() {
        val keep = partialDelimiterSuffixLength()
        val newStart = size - keep
        if (newStart > start) {
            start = newStart
            atStreamStart = false
            if (start >= COMPACT_THRESHOLD) compact()
        }
        scanFrom = start
    }

    /** Length of the longest live suffix that is a proper prefix of a delimiter line. */
    private fun partialDelimiterSuffixLength(): Int {
        // Candidate line prefixes: "\n" + delimiter, "\r\n" + delimiter,
        // and (stream start only) the delimiter itself.
        var best = 0
        for (prefix in linePrefixes()) {
            val max = minOf(size - start, prefix.size - 1)
            for (len in max downTo 1) {
                var matches = true
                for (j in 0 until len) {
                    if (buffer[size - len + j] != prefix[j]) {
                        matches = false
                        break
                    }
                }
                if (matches) {
                    if (len > best) best = len
                    break
                }
            }
        }
        return best
    }

    private fun linePrefixes(): List<ByteArray> {
        val lf = byteArrayOf('\n'.code.toByte()) + delimiter
        val crlf = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte()) + delimiter
        return if (atStreamStart) listOf(lf, crlf, delimiter) else listOf(lf, crlf)
    }

    /**
     * Index of the next delimiter line at or after [fromIndex], or -1.
     * A delimiter line is `--<boundary>` at the stream start or right
     * after a LF, followed by `--`, transport padding then CR/LF, a
     * CR/LF, or the end of the buffered data (provisional: the next
     * chunk could still disqualify it, but a literal LF inside a JSON
     * string is invalid JSON, so a line-anchored delimiter cannot be
     * string content; accepting it keeps part emission prompt when a
     * chunk ends exactly at the delimiter). A candidate whose
     * transport padding runs undecided to the buffer end pins
     * [scanFrom] to itself so the next feed re-examines it.
     */
    private fun indexOfDelimiterLine(fromIndex: Int): Int {
        var i = fromIndex
        while (i + delimiter.size <= size) {
            if (isDelimiterAt(i)) {
                when (delimiterLineEnd(i + delimiter.size)) {
                    LineEnd.ACCEPT -> return i
                    LineEnd.REJECT -> i++
                    LineEnd.UNDECIDED -> {
                        scanFrom = i
                        scanPinned = true
                        return -1
                    }
                }
            } else {
                i++
            }
        }
        return -1
    }

    private fun isDelimiterAt(index: Int): Boolean {
        val anchored = (index == start && atStreamStart) ||
            (index > start && buffer[index - 1] == '\n'.code.toByte())
        if (!anchored) return false
        for (j in delimiter.indices) {
            if (buffer[index + j] != delimiter[j]) return false
        }
        return true
    }

    private enum class LineEnd { ACCEPT, REJECT, UNDECIDED }

    private fun delimiterLineEnd(afterDelimiter: Int): LineEnd {
        var i = afterDelimiter
        if (i >= size) return LineEnd.ACCEPT
        when (buffer[i]) {
            '-'.code.toByte() -> {
                // Closing delimiter `--<boundary>--`; a lone trailing
                // '-' is provisional, '-x' is a different boundary.
                return if (i + 1 >= size || buffer[i + 1] == '-'.code.toByte()) {
                    LineEnd.ACCEPT
                } else {
                    LineEnd.REJECT
                }
            }
            '\r'.code.toByte(), '\n'.code.toByte() -> return LineEnd.ACCEPT
            ' '.code.toByte(), '\t'.code.toByte() -> {
                while (i < size &&
                    (buffer[i] == ' '.code.toByte() || buffer[i] == '\t'.code.toByte())
                ) {
                    i++
                }
                if (i >= size) return LineEnd.UNDECIDED
                return if (buffer[i] == '\r'.code.toByte() ||
                    buffer[i] == '\n'.code.toByte()
                ) {
                    LineEnd.ACCEPT
                } else {
                    LineEnd.REJECT
                }
            }
            else -> return LineEnd.REJECT
        }
    }

    private companion object {
        private const val COMPACT_THRESHOLD: Int = 64 * 1024
        private const val DEFAULT_MAX_BUFFERED_BYTES: Int = 64 * 1024 * 1024
    }
}
