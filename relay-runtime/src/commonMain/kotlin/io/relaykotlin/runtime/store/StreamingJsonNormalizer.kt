package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.network.GraphQLError
import io.relaykotlin.runtime.query.NormalizationArgument
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.matchesInlineFragmentType

/**
 * Streaming JSON normalizer (loop3 L3-3) that bypasses kotlinx.serialization's
 * intermediate `JsonObject`/`JsonArray`/`JsonPrimitive` tree and streams tokens
 * directly from a JSON string into [RecordSource] records.
 *
 * Supports:
 * - Full GraphQL response envelope (`{"data": {...}, "errors": ..., "extensions": ...}`)
 *   via [normalizeResponseJson]
 * - Raw `"data"` JSON object via [normalizeDataJson]
 * - Out-of-order `"id"` / `"__typename"` fields via zero-allocation top-level peek
 * - Scalar/linked fields, plural linked lists, inline fragments, conditions,
 *   scalar/linked handles, `ScalarCodecRegistry`, and unselected-field skipping.
 */
class StreamingJsonNormalizer(
    private val recordSource: RecordSource = RecordSource(),
    private val scalarCodecs: ScalarCodecRegistry? = null,
) {
    private val handlePayloads = mutableListOf<HandleFieldPayload>()

    fun normalizeResponseJson(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        responseJson: String,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): RelayResponseNormalizer.NormalizationResult {
        val reader = FastJsonReader(responseJson)
        reader.skipWhitespace()
        reader.expect('{')
        reader.skipWhitespace()
        if (reader.peek() != '}') {
            while (true) {
                val key = reader.readString()
                reader.skipWhitespace()
                reader.expect(':')
                reader.skipWhitespace()
                if (key == "data") {
                    if (reader.peek() == 'n') {
                        reader.readNull()
                    } else {
                        normalizeObject(
                            reader = reader,
                            selections = operation.selections,
                            variables = variables,
                            dataID = rootID,
                            typename = rootType,
                            isRoot = true,
                        )
                    }
                } else {
                    reader.skipValue()
                }
                reader.skipWhitespace()
                if (reader.peek() == ',') {
                    reader.pos++
                    reader.skipWhitespace()
                } else {
                    break
                }
            }
        }
        reader.expect('}')
        return RelayResponseNormalizer.NormalizationResult(
            recordSource = recordSource,
            handlePayloads = handlePayloads.toList(),
        )
    }

    fun normalizeDataJson(
        operation: NormalizationOperation,
        variables: Map<String, Any?>,
        dataJson: String,
        rootID: DataID = ROOT_ID,
        rootType: String = ROOT_TYPE,
    ): RelayResponseNormalizer.NormalizationResult {
        val reader = FastJsonReader(dataJson)
        reader.skipWhitespace()
        if (reader.peek() == 'n') {
            reader.readNull()
        } else {
            normalizeObject(
                reader = reader,
                selections = operation.selections,
                variables = variables,
                dataID = rootID,
                typename = rootType,
                isRoot = true,
            )
        }
        return RelayResponseNormalizer.NormalizationResult(
            recordSource = recordSource,
            handlePayloads = handlePayloads.toList(),
        )
    }

    private fun normalizeObject(
        reader: FastJsonReader,
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
        dataID: DataID,
        typename: String,
        isRoot: Boolean,
    ) {
        val record = recordSource.getForWrite(dataID) ?: Record(
            id = dataID,
            typename = typename,
            fields = if (typename.isNotEmpty() && typename != "Unknown") {
                mutableMapOf("__typename" to RecordValue.ScalarValue(typename))
            } else {
                mutableMapOf()
            },
        ).also { recordSource.set(dataID, it) }

        val activeSelections = collectActiveSelections(selections, variables, typename)
        val byResponseKey = HashMap<String, MutableList<NormalizationSelection>>(activeSelections.size * 2)
        for (sel in activeSelections) {
            val responseKey = when (sel) {
                is NormalizationSelection.ScalarField -> sel.alias ?: sel.name
                is NormalizationSelection.LinkedField -> sel.alias ?: sel.name
                is NormalizationSelection.ScalarHandle -> sel.alias ?: sel.name
                is NormalizationSelection.LinkedHandle -> sel.alias ?: sel.name
                else -> continue
            }
            byResponseKey.getOrPut(responseKey) { ArrayList(1) }.add(sel)
        }

        reader.expect('{')
        reader.skipWhitespace()
        if (reader.peek() != '}') {
            while (true) {
                val key = reader.readString()
                reader.skipWhitespace()
                reader.expect(':')
                reader.skipWhitespace()

                val matched = byResponseKey[key]
                if (matched == null) {
                    reader.skipValue()
                } else if (matched.size == 1) {
                    applySelection(reader, matched[0], record, dataID, variables)
                } else {
                    // Rare case: multiple selections share the same response key (e.g. field + handle).
                    // Capture the raw slice and replay for each selection.
                    val valueStart = reader.pos
                    reader.skipValue()
                    val valueEnd = reader.pos
                    for (sel in matched) {
                        val subReader = FastJsonReader(reader.input, valueStart, valueEnd)
                        applySelection(subReader, sel, record, dataID, variables)
                    }
                }

                reader.skipWhitespace()
                if (reader.peek() == ',') {
                    reader.pos++
                    reader.skipWhitespace()
                } else {
                    break
                }
            }
        }
        reader.expect('}')
    }

    private fun applySelection(
        reader: FastJsonReader,
        selection: NormalizationSelection,
        record: Record,
        parentID: DataID,
        variables: Map<String, Any?>,
    ) {
        when (selection) {
            is NormalizationSelection.ScalarField -> {
                val storageKey = resolveStorageKey(selection.name, selection.storageKey, selection.args, variables)
                val rawValue = reader.readAnyValue()
                val codec = scalarCodecs?.codecFor(selection.concreteType)
                val decoded = if (rawValue != null && codec != null) codec.decode(rawValue) else rawValue
                record.setScalar(storageKey, decoded)
            }
            is NormalizationSelection.LinkedField -> {
                val storageKey = resolveStorageKey(selection.name, selection.storageKey, selection.args, variables)
                if (reader.peek() == 'n') {
                    reader.readNull()
                    if (selection.plural) {
                        record.setLinkedRecordIds(storageKey, emptyList())
                    } else {
                        record.setLinkedRecordId(storageKey, null)
                    }
                } else if (selection.plural) {
                    val ids = mutableListOf<DataID?>()
                    reader.expect('[')
                    reader.skipWhitespace()
                    var index = 0
                    if (reader.peek() != ']') {
                        while (true) {
                            if (reader.peek() == 'n') {
                                reader.readNull()
                                ids.add(null)
                            } else {
                                val fallbackID = "$parentID:$storageKey:$index"
                                val (childID, childType) = peekIdentity(reader, fallbackID, selection.concreteType)
                                normalizeObject(
                                    reader = reader,
                                    selections = selection.selections,
                                    variables = variables,
                                    dataID = childID,
                                    typename = childType,
                                    isRoot = false,
                                )
                                ids.add(childID)
                            }
                            index++
                            reader.skipWhitespace()
                            if (reader.peek() == ',') {
                                reader.pos++
                                reader.skipWhitespace()
                            } else {
                                break
                            }
                        }
                    }
                    reader.expect(']')
                    record.setLinkedRecordIds(storageKey, ids)
                } else {
                    val fallbackID = "$parentID:$storageKey"
                    val (childID, childType) = peekIdentity(reader, fallbackID, selection.concreteType)
                    normalizeObject(
                        reader = reader,
                        selections = selection.selections,
                        variables = variables,
                        dataID = childID,
                        typename = childType,
                        isRoot = false,
                    )
                    record.setLinkedRecordId(storageKey, childID)
                }
            }
            is NormalizationSelection.ScalarHandle -> {
                val args = resolveArgs(selection.args, variables)
                val fieldKey = StorageKey.format(selection.name, args)
                val filterArgs = selection.filters?.associateWith { args[it] }
                val handleKey = StorageKey.formatHandle(selection.key, selection.handle, filterArgs)
                val value = reader.readAnyValue()
                record.setScalar(fieldKey, value)
                val mergedArgs = if (selection.handleArgs.isEmpty()) args else args + resolveArgs(selection.handleArgs, variables)
                handlePayloads.add(
                    HandleFieldPayload(
                        dataID = parentID,
                        fieldKey = fieldKey,
                        handleKey = handleKey,
                        handle = selection.handle,
                        args = mergedArgs,
                        filters = selection.filters,
                        fieldValue = value,
                    ),
                )
            }
            is NormalizationSelection.LinkedHandle -> {
                val args = resolveArgs(selection.args, variables)
                val fieldKey = StorageKey.format(selection.name, args)
                val filterArgs = selection.filters?.associateWith { args[it] }
                val handleKey = StorageKey.formatHandle(selection.key, selection.handle, filterArgs)
                reader.skipValue()
                val linkedId = record.getLinkedRecordId(fieldKey)
                val mergedArgs = if (selection.handleArgs.isEmpty()) args else args + resolveArgs(selection.handleArgs, variables)
                handlePayloads.add(
                    HandleFieldPayload(
                        dataID = parentID,
                        fieldKey = fieldKey,
                        handleKey = handleKey,
                        handle = selection.handle,
                        args = mergedArgs,
                        filters = selection.filters,
                        fieldValue = linkedId,
                    ),
                )
            }
            else -> reader.skipValue()
        }
    }

    private fun collectActiveSelections(
        selections: List<NormalizationSelection>,
        variables: Map<String, Any?>,
        typename: String,
    ): List<NormalizationSelection> {
        val result = ArrayList<NormalizationSelection>(selections.size)
        for (sel in selections) {
            when (sel) {
                is NormalizationSelection.Condition -> {
                    val condVal = variables[sel.condition] == true
                    if (condVal == sel.passingValue) {
                        result.addAll(collectActiveSelections(sel.selections, variables, typename))
                    }
                }
                is NormalizationSelection.InlineFragment -> {
                    if (matchesInlineFragmentType(
                            type = sel.type,
                            typename = typename,
                            abstractKey = sel.abstractKey,
                            possibleTypes = sel.possibleTypes,
                        )
                    ) {
                        result.addAll(collectActiveSelections(sel.selections, variables, typename))
                    }
                }
                is NormalizationSelection.ClientExtension -> {
                    result.addAll(collectActiveSelections(sel.selections, variables, typename))
                }
                is NormalizationSelection.Defer -> {
                    result.addAll(collectActiveSelections(sel.selections, variables, typename))
                }
                is NormalizationSelection.Stream -> {
                    result.addAll(collectActiveSelections(sel.selections, variables, typename))
                }
                else -> result.add(sel)
            }
        }
        return result
    }

    private fun peekIdentity(
        reader: FastJsonReader,
        fallbackID: DataID,
        concreteType: String?,
    ): Pair<DataID, String> {
        val savedPos = reader.pos
        var foundId: String? = null
        var foundType: String? = concreteType
        reader.expect('{')
        reader.skipWhitespace()
        if (reader.peek() != '}') {
            while (true) {
                val isId = reader.matchKey("id")
                val isType = !isId && foundType == null && reader.matchKey("__typename")
                if (isId || isType) {
                    reader.skipWhitespace()
                    reader.expect(':')
                    reader.skipWhitespace()
                    if (reader.peek() == '"') {
                        val v = reader.readString()
                        if (isId) foundId = v else foundType = v
                    } else {
                        reader.skipValue()
                    }
                    if (foundId != null && foundType != null) break
                } else {
                    reader.skipString()
                    reader.skipWhitespace()
                    reader.expect(':')
                    reader.skipWhitespace()
                    reader.skipValue()
                }
                reader.skipWhitespace()
                if (reader.peek() == ',') {
                    reader.pos++
                    reader.skipWhitespace()
                } else {
                    break
                }
            }
        }
        reader.pos = savedPos
        return (foundId ?: fallbackID) to (foundType ?: "Unknown")
    }

    private fun resolveStorageKey(
        name: String,
        precomputed: String?,
        args: List<NormalizationArgument>,
        variables: Map<String, Any?>,
    ): String {
        if (precomputed != null) return precomputed
        if (args.isEmpty()) return name
        return StorageKey.format(name, resolveArgs(args, variables))
    }

    private fun resolveArgs(
        args: List<NormalizationArgument>,
        variables: Map<String, Any?>,
    ): Map<String, Any?> {
        if (args.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, Any?>(args.size)
        for (arg in args) {
            when (arg) {
                is NormalizationArgument.Literal -> map[arg.name] = arg.value
                is NormalizationArgument.Variable -> map[arg.name] = variables[arg.variableName]
            }
        }
        return map
    }
}

/**
 * Minimal, zero-tree-allocation pull-style JSON reader over a [String].
 */
internal class FastJsonReader(
    val input: String,
    var pos: Int = 0,
    private val end: Int = input.length,
) {
    fun skipWhitespace() {
        while (pos < end) {
            when (input[pos]) {
                ' ', '\t', '\r', '\n' -> pos++
                else -> return
            }
        }
    }

    fun peek(): Char {
        if (pos >= end) throw IllegalArgumentException("Unexpected end of JSON at $pos")
        return input[pos]
    }

    fun expect(expected: Char) {
        if (pos >= end || input[pos] != expected) {
            throw IllegalArgumentException(
                "Expected '$expected' at $pos, got '${if (pos < end) input[pos] else "EOF"}'",
            )
        }
        pos++
    }

    fun matchKey(target: String): Boolean {
        if (pos >= end || input[pos] != '"') return false
        val len = target.length
        val start = pos + 1
        if (start + len >= end || input[start + len] != '"') return false
        for (i in 0 until len) {
            if (input[start + i] != target[i]) return false
        }
        pos = start + len + 1
        return true
    }

    fun readString(): String {
        expect('"')
        val start = pos
        while (pos < end) {
            val c = input[pos]
            if (c == '"') {
                val s = input.substring(start, pos)
                pos++
                return s
            }
            if (c == '\\') {
                return readEscapedString(start)
            }
            pos++
        }
        throw IllegalArgumentException("Unterminated string starting at $start")
    }

    private fun readEscapedString(start: Int): String {
        val sb = StringBuilder(pos - start + 16)
        sb.append(input, start, pos)
        while (pos < end) {
            val c = input[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= end) throw IllegalArgumentException("Unterminated escape at $pos")
                    when (val esc = input[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val code = input.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc' at ${pos - 1}")
                    }
                }
                else -> sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated escaped string")
    }

    fun skipString() {
        expect('"')
        while (pos < end) {
            val c = input[pos++]
            if (c == '"') return
            if (c == '\\') pos++
        }
        throw IllegalArgumentException("Unterminated string")
    }

    fun readNull(): Any? {
        if (pos + 4 <= end && input.startsWith("null", pos)) {
            pos += 4
            return null
        }
        throw IllegalArgumentException("Expected null at $pos")
    }

    fun readAnyValue(): Any? {
        skipWhitespace()
        return when (peek()) {
            '"' -> readString()
            '{' -> readMap()
            '[' -> readList()
            't' -> {
                pos += 4
                true
            }
            'f' -> {
                pos += 5
                false
            }
            'n' -> readNull()
            else -> readNumber()
        }
    }

    private fun readMap(): Map<String, Any?> {
        expect('{')
        skipWhitespace()
        val map = LinkedHashMap<String, Any?>()
        if (peek() != '}') {
            while (true) {
                val k = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                map[k] = readAnyValue()
                skipWhitespace()
                if (peek() == ',') {
                    pos++
                    skipWhitespace()
                } else {
                    break
                }
            }
        }
        expect('}')
        return map
    }

    private fun readList(): List<Any?> {
        expect('[')
        skipWhitespace()
        val list = ArrayList<Any?>()
        if (peek() != ']') {
            while (true) {
                list.add(readAnyValue())
                skipWhitespace()
                if (peek() == ',') {
                    pos++
                    skipWhitespace()
                } else {
                    break
                }
            }
        }
        expect(']')
        return list
    }

    private fun readNumber(): Number {
        val start = pos
        var isFloat = false
        if (pos < end && input[pos] == '-') pos++
        while (pos < end) {
            val c = input[pos]
            if (c in '0'..'9') {
                pos++
            } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                isFloat = true
                pos++
            } else {
                break
            }
        }
        val numStr = input.substring(start, pos)
        if (isFloat) {
            return numStr.toDouble()
        }
        val longVal = numStr.toLong()
        return if (longVal in Int.MIN_VALUE..Int.MAX_VALUE) longVal.toInt() else longVal
    }

    fun skipValue() {
        skipWhitespace()
        when (peek()) {
            '"' -> skipString()
            '{' -> {
                pos++
                skipWhitespace()
                if (peek() != '}') {
                    while (true) {
                        skipString()
                        skipWhitespace()
                        expect(':')
                        skipValue()
                        skipWhitespace()
                        if (peek() == ',') {
                            pos++
                            skipWhitespace()
                        } else {
                            break
                        }
                    }
                }
                expect('}')
            }
            '[' -> {
                pos++
                skipWhitespace()
                if (peek() != ']') {
                    while (true) {
                        skipValue()
                        skipWhitespace()
                        if (peek() == ',') {
                            pos++
                            skipWhitespace()
                        } else {
                            break
                        }
                    }
                }
                expect(']')
            }
            't' -> pos += 4
            'f' -> pos += 5
            'n' -> pos += 4
            else -> {
                while (pos < end) {
                    val c = input[pos]
                    if (c in '0'..'9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                        pos++
                    } else {
                        break
                    }
                }
            }
        }
    }
}
