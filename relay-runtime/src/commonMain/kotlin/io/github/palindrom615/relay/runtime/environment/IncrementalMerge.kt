package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.matchesInlineFragmentType
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.PayloadNode
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.ScalarCodecRegistry
import io.github.palindrom615.relay.runtime.store.StorageKey
import io.github.palindrom615.relay.runtime.store.generateClientID

/**
 * AST-based `@defer`/`@stream` merge (loop5 L5-6), replacing the old
 * shallow overlay merge that wrote response keys verbatim as storage
 * keys, copied only scalar children of linked objects, and resolved
 * list indices to the parent record.
 *
 * The payload `path` (response keys + list indices, per the
 * incremental-delivery spec) is walked against the operation's
 * normalization selections and the store together, so:
 *
 * - aliased fields resolve through their selection's storage key
 *   (field name + resolved arguments, or the compiler-precomputed
 *   `storageKey`), not the alias;
 * - argument-carrying fields (`user(id: "1")`) resolve to
 *   `user(id:"1")` records;
 * - list indices select the actual item record;
 * - deferred `data` merges recursively with the selections at the
 *   target (scalar codecs, nested linked/plural fields, inline
 *   fragments, conditions, handles, type discriminators), writing
 *   only fields present in the payload — absent fields keep their
 *   previously published values instead of being nulled;
 * - streamed `items` append to the linked-record list or scalar list
 *   the AST declares at the path, normalizing each item with the
 *   field's selections and client-ID generation matching
 *   [io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer].
 *
 * Payload fields with no matching selection (split-operation deferred
 * fragments whose selections are not in this operation's AST, or
 * hand-built operations) merge generically and recursively under
 * their response key, so nothing the server delivered is dropped.
 * A path that cannot be resolved (explicitly null parent/item, index
 * out of range) drops the payload instead of merging it into the
 * root record; a merely absent linked field is created and linked.
 */
internal class IncrementalMerger(
    private val source: RecordSource,
    private val scalarCodecs: ScalarCodecRegistry?,
    operation: NormalizationOperation,
    variables: Map<String, Any?>,
) {
    private val operationSelections: List<NormalizationSelection> = operation.selections
    private val variables: Map<String, Any?> = resolveVariables(operation, variables)

    /** Handle payloads collected while merging; caller applies handlers. */
    val handlePayloads: MutableList<HandleFieldPayload> = mutableListOf()

    /**
     * Undo stack for path resolution (loop8): resolving a path may
     * create/link records for absent fields, but if a later segment
     * fails (index out of range, null parent) those creations are
     * phantom records that must not stay in the store. Each
     * transaction records inverse actions; committing a nested
     * transaction merges its undo actions into the parent.
     */
    private val undoStack = mutableListOf<MutableList<() -> Unit>>()

    private fun beginTransaction() {
        undoStack.add(mutableListOf())
    }

    private fun commitTransaction() {
        val actions = undoStack.removeAt(undoStack.lastIndex)
        undoStack.lastOrNull()?.addAll(actions)
    }

    private fun rollbackTransaction() {
        val actions = undoStack.removeAt(undoStack.lastIndex)
        for (action in actions.asReversed()) action()
    }

    private fun recordUndo(action: () -> Unit) {
        undoStack.lastOrNull()?.add(action)
    }

    /** Captures [record]'s current [key] value for transaction rollback. */
    private fun captureFieldUndo(record: Record, key: String) {
        if (undoStack.isEmpty()) return
        val hadField = record.fields.containsKey(key)
        val previous = record.fields[key]
        recordUndo {
            if (hadField) {
                record.fields[key] = previous!!
            } else {
                record.fields.remove(key)
            }
        }
    }

    /** One streamed item: an object node, or a scalar/null value. */
    class Item(val node: PayloadNode?, val value: Any?)

    private class Target(val recordID: DataID, val selections: List<NormalizationSelection>)

    /** Merges deferred [data] into the record at [path] under [rootID]. */
    fun applyData(rootID: DataID, path: List<Any>, data: PayloadNode) {
        val target = resolvePath(rootID, path, finalData = data) ?: return
        mergeObject(target.recordID, target.selections, data)
    }

    /** Appends streamed [items] to the list field at [path] under [rootID]. */
    fun applyItems(rootID: DataID, path: List<Any>, items: List<Item>) {
        // Roll back path-resolution creations when the target turns out
        // not to be an appendable list field (phantom records, loop8).
        beginTransaction()
        val applied = try {
            applyItemsInternal(rootID, path, items)
        } catch (t: Throwable) {
            rollbackTransaction()
            throw t
        }
        if (applied) commitTransaction() else rollbackTransaction()
    }

    private fun applyItemsInternal(rootID: DataID, path: List<Any>, items: List<Item>): Boolean {
        val fieldKey = path.lastOrNull() as? String ?: return false
        val parent = resolvePath(rootID, path.dropLast(1), finalData = null) ?: return false
        val parentRecord = ensureRecord(parent.recordID, rootTypeFor(parent.recordID))
        val flat = flatten(parent.selections, parentRecord, payload = null)
        when (val field = findField(flat, fieldKey)) {
            is NormalizationSelection.LinkedField -> {
                if (!field.plural) return false
                val storageKey = storageKey(field.name, field.storageKey, field.args)
                val ids = parentRecord.getLinkedRecordIds(storageKey).orEmpty().toMutableList()
                for (item in items) {
                    val node = item.node
                    if (node == null) {
                        ids.add(null)
                    } else {
                        val index = ids.size
                        val childID = resolveDataID(node, parent.recordID, storageKey, index)
                        ensureRecord(
                            childID,
                            (node.scalar("__typename") as? String)
                                ?: field.concreteType ?: "Unknown",
                        )
                        mergeObject(childID, field.selections, node)
                        ids.add(childID)
                    }
                }
                parentRecord.setLinkedRecordIds(storageKey, ids)
            }
            is NormalizationSelection.ScalarField -> {
                val storageKey = storageKey(field.name, field.storageKey, field.args)
                val existing = (parentRecord.getScalar(storageKey) as? List<*>).orEmpty()
                val codec = scalarCodecs?.codecFor(field.concreteType)
                val appended = items.map { item ->
                    val value = item.node?.let { genericValue(it) } ?: item.value
                    if (codec != null && value !is Map<*, *> && value !is List<*>) {
                        codec.decode(value)
                    } else {
                        value
                    }
                }
                parentRecord.setScalar(storageKey, existing + appended)
            }
            else -> applyItemsGeneric(parentRecord, fieldKey, items)
        }
        return true
    }

    /** Stream target not declared in the AST: infer from the stored value / item shape. */
    private fun applyItemsGeneric(parentRecord: Record, fieldKey: String, items: List<Item>) {
        val existingKey = parentRecord.fields.keys.firstOrNull {
            it == fieldKey || it.startsWith("$fieldKey(")
        }
        val storageKey = existingKey ?: fieldKey
        val existing = parentRecord.fields[storageKey]
        val linked = existing is RecordValue.LinkedRecordListRef ||
            (existing == null && items.any { it.node != null })
        if (linked) {
            val ids = parentRecord.getLinkedRecordIds(storageKey).orEmpty().toMutableList()
            for (item in items) {
                val node = item.node
                if (node == null) {
                    ids.add(null)
                } else {
                    val childID = resolveDataID(node, parentRecord.id, storageKey, ids.size)
                    ensureRecord(
                        childID,
                        (node.scalar("__typename") as? String) ?: "Unknown",
                    )
                    mergeObject(childID, emptyList(), node)
                    ids.add(childID)
                }
            }
            parentRecord.setLinkedRecordIds(storageKey, ids)
        } else {
            val existingValues = (parentRecord.getScalar(storageKey) as? List<*>).orEmpty()
            parentRecord.setScalar(
                storageKey,
                existingValues + items.map { it.node?.let { node -> genericValue(node) } ?: it.value },
            )
        }
    }

    /**
     * Walks [path] from [rootID] through AST selections + records.
     * [finalData] is the deferred payload when resolving a data target
     * (its `id` seeds a created target record); null for item parents.
     */
    /**
     * Record + storage key owning the field at an error [path]
     * (alias/argument aware), or null when unresolvable. Read-only:
     * never creates records.
     */
    fun fieldErrorTarget(rootID: DataID, path: List<Any>): Pair<DataID, String>? {
        val field = path.lastOrNull() as? String ?: return null
        val owner = resolvePath(rootID, path.dropLast(1), finalData = null, createMissing = false)
            ?: return null
        val record = source.get(owner.recordID) ?: return null
        val selection = findField(flatten(owner.selections, record, payload = null), field)
        val storageKey = when (selection) {
            is NormalizationSelection.ScalarField ->
                storageKey(selection.name, selection.storageKey, selection.args)
            is NormalizationSelection.LinkedField ->
                storageKey(selection.name, selection.storageKey, selection.args)
            is NormalizationSelection.ScalarHandle -> StorageKey.format(
                selection.name, resolveArgs(selection.args),
            )
            is NormalizationSelection.LinkedHandle -> StorageKey.format(
                selection.name, resolveArgs(selection.args),
            )
            else -> record.fields.keys.firstOrNull {
                it == field || it.startsWith("$field(")
            } ?: field
        }
        return owner.recordID to storageKey
    }

    private fun resolvePath(
        rootID: DataID,
        path: List<Any>,
        finalData: PayloadNode?,
        createMissing: Boolean = true,
    ): Target? {
        if (!createMissing) return resolvePathInternal(rootID, path, finalData, createMissing)
        beginTransaction()
        val target = try {
            resolvePathInternal(rootID, path, finalData, createMissing)
        } catch (t: Throwable) {
            rollbackTransaction()
            throw t
        }
        if (target != null) commitTransaction() else rollbackTransaction()
        return target
    }

    private fun resolvePathInternal(
        rootID: DataID,
        path: List<Any>,
        finalData: PayloadNode?,
        createMissing: Boolean = true,
    ): Target? {
        var currentID = rootID
        var selections = operationSelections
        // Pending plural field awaiting its list index segment.
        var pendingList: PendingList? = null
        if (createMissing) {
            ensureRecord(rootID, rootTypeFor(rootID))
        } else if (source.get(rootID) == null) {
            return null
        }
        for ((index, segment) in path.withIndex()) {
            val isFinal = index == path.lastIndex
            when (segment) {
                is Number -> {
                    val pending = pendingList ?: return null
                    val itemIndex = segment.toInt()
                    val ids = pending.ids
                    currentID = when {
                        itemIndex in ids.indices -> ids[itemIndex] ?: return null
                        // Deferred data for the next not-yet-delivered item:
                        // create and append it rather than dropping the chunk.
                        itemIndex == ids.size && isFinal && finalData != null && createMissing -> {
                            val parentRecord = ensureRecord(pending.parentID, "Unknown")
                            val childID = resolveDataID(
                                finalData, pending.parentID, pending.storageKey, itemIndex,
                            )
                            ensureRecord(
                                childID,
                                (finalData.scalar("__typename") as? String)
                                    ?: pending.concreteType ?: "Unknown",
                            )
                            captureFieldUndo(parentRecord, pending.storageKey)
                            parentRecord.setLinkedRecordIds(
                                pending.storageKey, ids + childID,
                            )
                            childID
                        }
                        else -> return null
                    }
                    selections = pending.selections
                    pendingList = null
                }
                is String -> {
                    if (pendingList != null) return null
                    val record = source.get(currentID) ?: return null
                    val flat = flatten(selections, record, payload = null)
                    when (val field = findField(flat, segment)) {
                        is NormalizationSelection.LinkedField -> {
                            val storageKey = storageKey(field.name, field.storageKey, field.args)
                            if (field.plural) {
                                pendingList = PendingList(
                                    parentID = currentID,
                                    storageKey = storageKey,
                                    ids = record.getLinkedRecordIds(storageKey).orEmpty(),
                                    selections = field.selections,
                                    concreteType = field.concreteType,
                                )
                            } else {
                                val linkedID = record.getLinkedRecordId(storageKey)
                                currentID = when {
                                    linkedID != null -> linkedID
                                    // Absent (never written) vs explicitly null:
                                    // only the former is created and linked.
                                    createMissing && !record.fields.containsKey(storageKey) -> {
                                        val childID = if (isFinal && finalData != null) {
                                            resolveDataID(finalData, currentID, storageKey)
                                        } else {
                                            generateClientID(currentID, storageKey)
                                        }
                                        ensureRecord(
                                            childID,
                                            (finalData?.scalar("__typename") as? String)
                                                ?: field.concreteType ?: "Unknown",
                                        )
                                        val parentRecord = ensureRecord(currentID, record.typename)
                                        captureFieldUndo(parentRecord, storageKey)
                                        parentRecord.setLinkedRecordId(storageKey, childID)
                                        childID
                                    }
                                    else -> return null
                                }
                                selections = field.selections
                            }
                        }
                        is NormalizationSelection.ScalarField -> return null
                        else -> {
                            // Not in the AST: follow the stored link/list
                            // under the response key (or its argument form).
                            val key = record.fields.keys.firstOrNull {
                                it == segment || it.startsWith("$segment(")
                            } ?: return null
                            when (val value = record.fields[key]) {
                                is RecordValue.LinkedRecordRef,
                                is RecordValue.WeakLinkedRecordRef,
                                -> {
                                    currentID = record.getLinkedRecordId(key) ?: return null
                                    selections = emptyList()
                                }
                                is RecordValue.LinkedRecordListRef,
                                is RecordValue.WeakLinkedRecordListRef,
                                -> {
                                    pendingList = PendingList(
                                        parentID = currentID,
                                        storageKey = key,
                                        ids = record.getLinkedRecordIds(key).orEmpty(),
                                        selections = emptyList(),
                                        concreteType = null,
                                    )
                                }
                                else -> return null
                            }
                        }
                    }
                }
                else -> return null
            }
        }
        // A data target must be an object record, not a pending list.
        if (pendingList != null) return null
        return Target(currentID, selections)
    }

    private class PendingList(
        val parentID: DataID,
        val storageKey: String,
        val ids: List<DataID?>,
        val selections: List<NormalizationSelection>,
        val concreteType: String?,
    )

    /**
     * Recursively merges [data] into the record [recordID] using
     * [selections]; only payload-present fields are written.
     */
    private fun mergeObject(
        recordID: DataID,
        selections: List<NormalizationSelection>,
        data: PayloadNode,
    ) {
        var record = ensureRecord(
            recordID,
            (data.scalar("__typename") as? String) ?: "Unknown",
        )
        val payloadTypename = data.scalar("__typename") as? String
        if (payloadTypename != null && payloadTypename.isNotEmpty() &&
            payloadTypename != "Unknown" && payloadTypename != record.typename &&
            recordID != ROOT_ID
        ) {
            // Record.typename is immutable: replace, keeping merged
            // fields. Covers both an "Unknown" placeholder learning its
            // type and a concrete type change (loop8); the query root
            // keeps its intrinsic type.
            record = Record(recordID, payloadTypename, record.fields)
            source.set(recordID, record)
        }
        if (record.typename.isNotEmpty() && record.typename != "Unknown") {
            record.setScalar("__typename", record.typename)
        }

        val matchedKeys = mutableSetOf<String>()
        for (selection in flatten(selections, record, payload = data)) {
            when (selection) {
                is NormalizationSelection.ScalarField -> {
                    if (!data.has(selection.responseKey)) continue
                    matchedKeys.add(selection.responseKey)
                    val storageKey = storageKey(selection.name, selection.storageKey, selection.args)
                    val value = data.scalar(selection.responseKey)
                    if (selection.name == "__typename" && value == null) {
                        record.setScalar(storageKey, record.typename)
                    } else {
                        val codec = scalarCodecs?.codecFor(selection.concreteType)
                        record.setScalar(storageKey, codec?.decode(value) ?: value)
                    }
                }
                is NormalizationSelection.LinkedField -> {
                    if (!data.has(selection.responseKey)) continue
                    matchedKeys.add(selection.responseKey)
                    val storageKey = storageKey(selection.name, selection.storageKey, selection.args)
                    if (selection.plural) {
                        val list = data.childList(selection.responseKey)
                        if (list == null) {
                            if (data.scalar(selection.responseKey) == null) {
                                // Explicit null plural reads as null,
                                // matching full-payload normalization.
                                record.setScalar(storageKey, null)
                            } else {
                                record.setLinkedRecordIds(storageKey, emptyList())
                            }
                        } else {
                            val ids = list.mapIndexed { index, item ->
                                if (item == null) {
                                    null
                                } else {
                                    val childID = resolveDataID(item, recordID, storageKey, index)
                                    ensureRecord(
                                        childID,
                                        (item.scalar("__typename") as? String)
                                            ?: selection.concreteType ?: "Unknown",
                                    )
                                    mergeObject(childID, selection.selections, item)
                                    childID
                                }
                            }
                            record.setLinkedRecordIds(storageKey, ids)
                        }
                    } else {
                        val item = data.child(selection.responseKey)
                        if (item == null) {
                            record.setLinkedRecordId(storageKey, null)
                        } else {
                            val childID = resolveDataID(item, recordID, storageKey)
                            ensureRecord(
                                childID,
                                (item.scalar("__typename") as? String)
                                    ?: selection.concreteType ?: "Unknown",
                            )
                            mergeObject(childID, selection.selections, item)
                            record.setLinkedRecordId(storageKey, childID)
                        }
                    }
                }
                is NormalizationSelection.LinkedHandle -> {
                    if (!data.has(selection.responseKey)) continue
                    matchedKeys.add(selection.responseKey)
                    val args = resolveArgs(selection.args)
                    val fieldKey = StorageKey.format(selection.name, args)
                    val fieldValue: Any? = if (data.childList(selection.responseKey) != null) {
                        record.getLinkedRecordIds(fieldKey)
                    } else {
                        val item = data.child(selection.responseKey)
                        val linkedID = item?.let { resolveDataID(it, recordID, fieldKey) }
                        record.setLinkedRecordId(fieldKey, linkedID)
                        linkedID
                    }
                    val filterArgs = selection.filters?.associateWith { args[it] }
                    handlePayloads.add(
                        HandleFieldPayload(
                            dataID = recordID,
                            fieldKey = fieldKey,
                            handleKey = StorageKey.formatHandle(
                                selection.key, selection.handle, filterArgs,
                            ),
                            handle = selection.handle,
                            args = args + resolveArgs(selection.handleArgs),
                            filters = selection.filters,
                            fieldValue = fieldValue,
                        ),
                    )
                }
                is NormalizationSelection.ScalarHandle -> {
                    if (!data.has(selection.responseKey)) continue
                    matchedKeys.add(selection.responseKey)
                    val args = resolveArgs(selection.args)
                    val fieldKey = StorageKey.format(selection.name, args)
                    val value = data.scalar(selection.responseKey)
                    record.setScalar(fieldKey, value)
                    val filterArgs = selection.filters?.associateWith { args[it] }
                    handlePayloads.add(
                        HandleFieldPayload(
                            dataID = recordID,
                            fieldKey = fieldKey,
                            handleKey = StorageKey.formatHandle(
                                selection.key.ifEmpty { selection.name },
                                selection.handle,
                                filterArgs,
                            ),
                            handle = selection.handle,
                            args = args + resolveArgs(selection.handleArgs),
                            filters = selection.filters,
                            fieldValue = value,
                        ),
                    )
                }
                is NormalizationSelection.TypeDiscriminator -> {
                    // Only write when the chunk actually carries the
                    // discriminator; absence must not clobber a known true.
                    if (data.has(selection.abstractKey)) {
                        writeTypeRecord(record.typename, selection.abstractKey, true)
                    }
                }
                else -> Unit // Inline/Condition/Defer/Stream/Resolver: flattened away.
            }
        }

        // Fields the AST does not declare (split-operation deferred
        // fragments, hand-built operations): merge generically, deeply.
        for (key in data.keys) {
            if (key in matchedKeys || key == "__typename") continue
            mergeGenericField(record, key, data)
        }
    }

    private fun mergeGenericField(record: Record, key: String, data: PayloadNode) {
        val child = data.child(key)
        val raw = data.scalar(key)
        val list = data.childList(key)
        when {
            child != null -> {
                val childID = resolveDataID(child, record.id, key)
                ensureRecord(
                    childID,
                    (child.scalar("__typename") as? String) ?: "Unknown",
                )
                mergeObject(childID, emptyList(), child)
                record.setLinkedRecordId(key, childID)
            }
            list != null && list.any { it != null } &&
                (raw !is List<*> || raw.all { it == null || it is Map<*, *> }) -> {
                val ids = list.mapIndexed { index, item ->
                    if (item == null) {
                        null
                    } else {
                        val childID = resolveDataID(item, record.id, key, index)
                        ensureRecord(
                            childID,
                            (item.scalar("__typename") as? String) ?: "Unknown",
                        )
                        mergeObject(childID, emptyList(), item)
                        childID
                    }
                }
                record.setLinkedRecordIds(key, ids)
            }
            else -> record.setScalar(key, raw)
        }
    }

    /**
     * Flattens wrapper selections (inline fragments matching the
     * record/payload type, passing conditions, defer/stream, resolver
     * root fragments) into field selections. Client-extension
     * selections never merge from server payloads.
     */
    private fun flatten(
        selections: List<NormalizationSelection>,
        record: Record,
        payload: PayloadNode?,
    ): List<NormalizationSelection> {
        val out = mutableListOf<NormalizationSelection>()
        fun visit(list: List<NormalizationSelection>) {
            for (selection in list) {
                when (selection) {
                    is NormalizationSelection.InlineFragment -> {
                        val typename = (payload?.scalar("__typename") as? String)
                            ?: record.typename
                        if (selection.abstractKey != null &&
                            payload?.has(selection.abstractKey) == true
                        ) {
                            writeTypeRecord(typename, selection.abstractKey, true)
                        }
                        if (matchesInlineFragmentType(
                                type = selection.type,
                                typename = typename,
                                abstractKey = selection.abstractKey,
                                abstractKeyValue = selection.abstractKey?.let {
                                    payload?.scalar(it) ?: record.getScalar(it)
                                },
                                possibleTypes = selection.possibleTypes,
                            )
                        ) {
                            visit(selection.selections)
                        }
                    }
                    is NormalizationSelection.Condition -> {
                        val conditionValue = variables[selection.condition] as? Boolean ?: false
                        if (conditionValue == selection.passingValue) {
                            visit(selection.selections)
                        }
                    }
                    is NormalizationSelection.Defer -> visit(selection.selections)
                    is NormalizationSelection.Stream -> visit(selection.selections)
                    is NormalizationSelection.RelayResolver ->
                        selection.fragment?.let { visit(it.selections) }
                    is NormalizationSelection.ClientEdgeToClientObject ->
                        selection.backingField.fragment?.let { visit(it.selections) }
                    is NormalizationSelection.ClientExtension -> Unit
                    else -> out.add(selection)
                }
            }
        }
        visit(selections)
        return out
    }

    /** Field selection for [responseKey], preferring the linked/scalar field over handles. */
    private fun findField(
        flat: List<NormalizationSelection>,
        responseKey: String,
    ): NormalizationSelection? {
        var handle: NormalizationSelection? = null
        for (selection in flat) {
            when (selection) {
                is NormalizationSelection.ScalarField ->
                    if (selection.responseKey == responseKey) return selection
                is NormalizationSelection.LinkedField ->
                    if (selection.responseKey == responseKey) return selection
                is NormalizationSelection.ScalarHandle ->
                    if (selection.responseKey == responseKey) handle = selection
                is NormalizationSelection.LinkedHandle ->
                    if (selection.responseKey == responseKey) handle = selection
                else -> Unit
            }
        }
        return handle
    }

    private fun ensureRecord(recordID: DataID, typename: String): Record {
        source.getForWrite(recordID)?.let { return it }
        val hadEntry = source.has(recordID)
        val created = Record(
            recordID,
            typename,
            if (typename.isNotEmpty() && typename != "Unknown") {
                mutableMapOf("__typename" to RecordValue.ScalarValue(typename))
            } else {
                mutableMapOf()
            },
        )
        source.set(recordID, created)
        recordUndo {
            // Restore the prior state: absent, or an explicit deletion.
            if (hadEntry) source.delete(recordID) else source.remove(recordID)
        }
        return created
    }

    private fun rootTypeFor(rootID: DataID): String =
        if (rootID == ROOT_ID) ROOT_TYPE else "Unknown"

    private fun writeTypeRecord(typename: String, abstractKey: String, implements: Boolean) {
        if (typename.isEmpty() || typename == "Unknown") return
        val typeID = "client:__type:$typename"
        val typeRecord = source.getForWrite(typeID) ?: Record(
            typeID,
            "__TypeSchema",
            mutableMapOf("__typename" to RecordValue.ScalarValue("__TypeSchema")),
        ).also { source.set(typeID, it) }
        typeRecord.setScalar(abstractKey, implements)
    }

    private fun resolveDataID(
        item: PayloadNode,
        parentID: DataID,
        storageKey: String,
        index: Int? = null,
    ): DataID {
        val rawID = item.scalar("id")
        return if (rawID is String && rawID.isNotEmpty()) {
            rawID
        } else {
            generateClientID(parentID, storageKey, index)
        }
    }

    private fun storageKey(
        name: String,
        precomputed: String?,
        args: List<NormalizationArgument>,
    ): String = precomputed ?: StorageKey.format(name, resolveArgs(args))

    private fun resolveArgs(args: List<NormalizationArgument>): Map<String, Any?> {
        if (args.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, Any?>()
        for (arg in args) {
            result[arg.name] = when (arg) {
                is NormalizationArgument.Literal -> arg.value
                is NormalizationArgument.Variable -> variables[arg.variableName]
            }
        }
        return result
    }

    /** Plain value form of an object node (scalar-list items delivered as objects). */
    private fun genericValue(node: PayloadNode): Map<String, Any?> =
        node.keys.associateWith { key ->
            node.child(key)?.let { genericValue(it) } ?: node.scalar(key)
        }

    private fun resolveVariables(
        operation: NormalizationOperation,
        provided: Map<String, Any?>,
    ): Map<String, Any?> {
        val missingDefaults = operation.argumentDefinitions.filter {
            it.defaultValue != null && !provided.containsKey(it.name)
        }
        if (missingDefaults.isEmpty()) return provided
        val resolved = provided.toMutableMap()
        for (def in missingDefaults) {
            resolved[def.name] = def.defaultValue
        }
        return resolved
    }
}

/**
 * True when the operation can produce incremental chunks: a
 * `Defer`/`Stream` normalization selection anywhere in the AST, or
 * `@defer`/`@stream` in the operation text (split/hand-built
 * operations whose AST omits the wrapper). Drives whether
 * `RelayEnvironment.execute` uses the network stream function
 * (loop5 L5-6); ordinary queries keep the single-fetch path
 * (batching, GET, APQ) untouched.
 */
internal fun operationHasIncremental(request: ConcreteRequest): Boolean {
    fun visit(selections: List<NormalizationSelection>): Boolean =
        selections.any { selection ->
            when (selection) {
                is NormalizationSelection.Defer, is NormalizationSelection.Stream -> true
                is NormalizationSelection.LinkedField -> visit(selection.selections)
                is NormalizationSelection.InlineFragment -> visit(selection.selections)
                is NormalizationSelection.Condition -> visit(selection.selections)
                is NormalizationSelection.ClientExtension -> visit(selection.selections)
                is NormalizationSelection.RelayResolver ->
                    selection.fragment?.let { visit(it.selections) } ?: false
                is NormalizationSelection.ClientEdgeToClientObject ->
                    selection.backingField.fragment?.let { visit(it.selections) } ?: false
                else -> false
            }
        }
    if (visit(request.operation.selections)) return true
    val text = request.params.text ?: return false
    return INCREMENTAL_DIRECTIVE.containsMatchIn(text)
}

private val INCREMENTAL_DIRECTIVE: Regex = Regex("@(defer|stream)\\b")
