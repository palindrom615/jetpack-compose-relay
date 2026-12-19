package io.relaykotlin.runtime.store

import io.relaykotlin.runtime.query.CatchTo
import io.relaykotlin.runtime.query.ReaderArgument
import io.relaykotlin.runtime.query.ReaderArgumentDefinition
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RelayResult
import io.relaykotlin.runtime.query.matchesInlineFragmentType
import io.relaykotlin.runtime.query.RequiredAction
import io.relaykotlin.runtime.query.RequiredFieldMissingException

public data class SingularReaderSelector(
    val dataID: DataID,
    val node: ReaderFragment,
    val variables: Map<String, Any?> = emptyMap(),
)

/**
 * Thrown by fragment hooks when the fragment's data is missing from the
 * store (or its record was deleted) instead of silently parsing an empty
 * map into default values. React Relay suspends in this situation; this
 * library's non-null fragment hooks throw, and the `*OrNull` variants
 * return `null` only for a null fragment ref or a deleted record.
 */
public class MissingFragmentDataException(
    public val fragmentName: String,
    public val dataID: DataID,
) : RuntimeException(
    "Missing data for fragment '$fragmentName' on record '$dataID': " +
        "the fragment was not fetched, or its record was deleted.",
)

public data class Snapshot(
    val data: Map<String, Any?>?,
    val isMissingData: Boolean,
    val seenRecords: Set<DataID>,
    val selector: SingularReaderSelector,
)

/**
 * Reads a [ReaderFragment] from a [RecordSource], enforcing Relay Data Masking:
 * only fields explicitly selected in the fragment are returned, and child fragment
 * spreads emit opaque `__id` / `__fragments` pointers instead of leaking child fields.
 */
public class RelayReader(
    private val recordSource: RecordSource,
    private val missingFieldHandlers: List<MissingFieldHandler> = emptyList(),
    private val relayResolvers: RelayResolverRegistry? = null,
) {
    public fun read(selector: SingularReaderSelector): Snapshot {
        val state = ReadState(
            resolvedVariables = resolveFragmentVariables(selector.node, selector.variables),
        )
        val data = readLinkedRecord(selector.dataID, selector.node.selections, state)
        return Snapshot(
            data = data,
            isMissingData = state.isMissingData,
            seenRecords = state.seenRecords,
            selector = selector,
        )
    }

    private class ReadState(
        val resolvedVariables: Map<String, Any?>,
        val seenRecords: MutableSet<DataID> = mutableSetOf(),
        var isMissingData: Boolean = false,
    )

    private fun readSelections(
        record: Record,
        selections: List<ReaderSelection>,
        target: MutableMap<String, Any?>,
        state: ReadState,
    ): Boolean {
        for (selection in selections) {
            when (selection) {
                is ReaderSelection.ScalarField -> {
                    // Storage-key shortcut (parity item 25): with a
                    // precomputed key, argument resolution is skipped
                    // unless a missing-field handler actually needs args.
                    val key = selection.storageKey ?: StorageKey.format(
                        selection.name,
                        resolveArgs(selection.args, state.resolvedVariables),
                    )
                    if (selection.name == "__typename") {
                        // relay-runtime derives __typename from the record type.
                        target[selection.responseKey] = record.typename
                    } else if (!record.fields.containsKey(key)) {
                        val handled = if (missingFieldHandlers.isEmpty()) {
                            null
                        } else {
                            val resolvedArgs = resolveArgs(selection.args, state.resolvedVariables)
                            missingFieldHandlers.firstNotNullOfOrNull {
                                it.handleScalar(selection.name, resolvedArgs, record, recordSource)
                            }
                        }
                        if (handled != null) {
                            target[selection.responseKey] = handled
                        } else {
                            // JS reader leaves missing fields undefined; the
                            // key is omitted rather than set to null.
                            state.isMissingData = true
                        }
                    } else {
                        target[selection.responseKey] = record.getScalar(key)
                    }
                }

                is ReaderSelection.LinkedField -> {
                    val key = selection.storageKey ?: StorageKey.format(
                        selection.name,
                        resolveArgs(selection.args, state.resolvedVariables),
                    )
                    if (!record.fields.containsKey(key)) {
                        val handledId = if (!selection.plural && missingFieldHandlers.isNotEmpty()) {
                            val resolvedArgs = resolveArgs(selection.args, state.resolvedVariables)
                            missingFieldHandlers.firstNotNullOfOrNull {
                                it.handleLinked(selection.name, resolvedArgs, record, recordSource)
                            }
                        } else {
                            null
                        }
                        if (handledId != null) {
                            target[selection.responseKey] = readLinkedRecord(handledId, selection.selections, state)
                        } else {
                            state.isMissingData = true
                        }
                    } else if (selection.plural) {
                        val ids = record.getLinkedRecordIds(key)
                        if (ids == null) {
                            target[selection.responseKey] = null
                        } else {
                            target[selection.responseKey] = ids.map { childId ->
                                if (childId == null) null else readLinkedRecord(childId, selection.selections, state)
                            }
                        }
                    } else {
                        val childId = record.getLinkedRecordId(key)
                        val isWeak = record.fields[key] is RecordValue.WeakLinkedRecordRef
                        if (childId == null || (isWeak && recordSource.get(childId) == null)) {
                            // Weak target collected by GC reads as null,
                            // not missing data (loop2 L2-5).
                            target[selection.responseKey] = null
                        } else {
                            target[selection.responseKey] = readLinkedRecord(childId, selection.selections, state)
                        }
                    }
                }

                is ReaderSelection.FragmentSpread -> {
                    // Data Masking: attach opaque __id and __fragments pointer, never child fields.
                    target["__id"] = record.id
                    @Suppress("UNCHECKED_CAST")
                    val fragments = (target["__fragments"] as? MutableMap<String, Map<String, Any?>>)
                        ?: mutableMapOf<String, Map<String, Any?>>().also { target["__fragments"] = it }
                    fragments[selection.name] = resolveArgs(selection.args, state.resolvedVariables)
                }

                is ReaderSelection.InlineFragment -> {
                    if (matchesInlineFragmentType(
                            type = selection.type,
                            typename = record.typename,
                            abstractKey = selection.abstractKey,
                            abstractKeyValue = selection.abstractKey?.let {
                                recordSource.get("client:__type:${record.typename}")?.getScalar(it)
                                    ?: record.getScalar(it)
                            },
                            possibleTypes = selection.possibleTypes,
                        )
                    ) {
                        if (!readSelections(record, selection.selections, target, state)) {
                            return false
                        }
                    }
                }

                is ReaderSelection.Condition -> {
                    val conditionValue = state.resolvedVariables[selection.condition] as? Boolean ?: false
                    if (conditionValue == selection.passingValue) {
                        if (!readSelections(record, selection.selections, target, state)) {
                            return false
                        }
                    }
                }

                is ReaderSelection.RequiredField -> {
                    val ok = readSelections(record, listOf(selection.field), target, state)
                    val responseKey = when (val inner = selection.field) {
                        is ReaderSelection.ScalarField -> inner.responseKey
                        is ReaderSelection.LinkedField -> inner.responseKey
                        else -> null
                    }
                    val value = responseKey?.let { target[it] }
                    if (!ok || value == null) {
                        when (selection.action) {
                            RequiredAction.THROW -> throw RequiredFieldMissingException(selection.path)
                            RequiredAction.LOG, RequiredAction.NONE -> return false
                        }
                    }
                }

                is ReaderSelection.CatchField -> {
                    val responseKey = extractResponseKey(selection.field)
                    try {
                        val ok = readSelections(record, listOf(selection.field), target, state)
                        if (selection.to == CatchTo.RESULT && responseKey != null) {
                            target[responseKey] = if (ok) {
                                RelayResult.Ok(target[responseKey])
                            } else {
                                RelayResult.Err(listOf(RequiredFieldMissingException(responseKey)))
                            }
                        } else if (!ok && responseKey != null) {
                            target[responseKey] = null
                        }
                    } catch (t: Throwable) {
                        if (responseKey != null) {
                            target[responseKey] = when (selection.to) {
                                CatchTo.RESULT -> RelayResult.Err(listOf(t))
                                CatchTo.NULL -> null
                            }
                        }
                    }
                }

                is ReaderSelection.ClientExtension -> {
                    // Client-only fields must NOT mark the snapshot as missing data
                    val prevMissing = state.isMissingData
                    val ok = readSelections(record, selection.selections, target, state)
                    state.isMissingData = prevMissing
                    if (!ok) return false
                }

                is ReaderSelection.RelayResolver -> {
                    val depData = selection.fragment?.let { depFrag ->
                        val depSnap = RelayReader(recordSource, missingFieldHandlers, relayResolvers).read(
                            SingularReaderSelector(record.id, depFrag, state.resolvedVariables),
                        )
                        state.seenRecords.addAll(depSnap.seenRecords)
                        depSnap.data
                    } ?: record.fields.mapValues { (_, v) ->
                        (v as? RecordValue.ScalarValue)?.value
                    }
                    val explicit = selection.resolverFunction
                    target[selection.responseKey] = if (explicit != null) {
                        explicit(depData)
                    } else {
                        val fn = relayResolvers?.resolve(
                            record.typename, selection.name, selection.resolverModule,
                        ) ?: throw MissingRelayResolverException(
                            record.typename, selection.name, selection.resolverModule,
                        )
                        fn(depData, resolveArgs(selection.args, state.resolvedVariables))
                    }
                }

                is ReaderSelection.InlineDataFragmentSpread -> {
                    // @inline: like a fragment spread, fields are NOT merged
                    // into the parent snapshot (matching relay-runtime);
                    // they are read synchronously via readInlineData. The
                    // selections are still walked into a throwaway map so
                    // seenRecords/missing-data tracking covers them.
                    target["__id"] = record.id
                    @Suppress("UNCHECKED_CAST")
                    val fragments = (target["__fragments"] as? MutableMap<String, Map<String, Any?>>)
                        ?: mutableMapOf<String, Map<String, Any?>>().also { target["__fragments"] = it }
                    fragments[selection.name] = resolveArgs(selection.args, state.resolvedVariables)
                    val inlineData = mutableMapOf<String, Any?>()
                    if (!readSelections(record, selection.selections, inlineData, state)) {
                        return false
                    }
                }
            }
        }
        return true
    }

    private fun extractResponseKey(sel: ReaderSelection): String? = when (sel) {
        is ReaderSelection.ScalarField -> sel.responseKey
        is ReaderSelection.LinkedField -> sel.responseKey
        is ReaderSelection.RequiredField -> extractResponseKey(sel.field)
        is ReaderSelection.CatchField -> extractResponseKey(sel.field)
        is ReaderSelection.Condition -> sel.selections.firstNotNullOfOrNull { extractResponseKey(it) }
        is ReaderSelection.RelayResolver -> sel.responseKey
        else -> null
    }

    private fun readLinkedRecord(
        dataID: DataID,
        selections: List<ReaderSelection>,
        state: ReadState,
    ): Map<String, Any?>? {
        state.seenRecords.add(dataID)
        val record = recordSource.get(dataID)
        if (record == null) {
            if (!recordSource.isDeleted(dataID)) {
                state.isMissingData = true
            }
            return null
        }
        val result = mutableMapOf<String, Any?>()
        val ok = readSelections(record, selections, result, state)
        return if (ok) result else null
    }

    private fun resolveFragmentVariables(
        fragment: ReaderFragment,
        providedVariables: Map<String, Any?>,
    ): Map<String, Any?> {
        // No copy when no local-argument default needs filling (item 25).
        val missingDefaults = fragment.argumentDefinitions.filter {
            it is ReaderArgumentDefinition.LocalArgument &&
                !providedVariables.containsKey(it.name)
        }
        if (missingDefaults.isEmpty()) return providedVariables
        val resolved = providedVariables.toMutableMap()
        for (def in missingDefaults) {
            resolved[def.name] =
                (def as ReaderArgumentDefinition.LocalArgument).defaultValue
        }
        return resolved
    }

    private fun resolveArgs(
        args: List<ReaderArgument>,
        variables: Map<String, Any?>,
    ): Map<String, Any?> {
        if (args.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, Any?>()
        for (arg in args) {
            result[arg.name] = when (arg) {
                is ReaderArgument.Literal -> arg.value
                is ReaderArgument.Variable -> variables[arg.variableName]
            }
        }
        return result
    }
}
