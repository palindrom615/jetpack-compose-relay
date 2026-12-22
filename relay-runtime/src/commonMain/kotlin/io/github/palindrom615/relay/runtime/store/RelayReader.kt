package io.github.palindrom615.relay.runtime.store

import io.github.palindrom615.relay.runtime.environment.RelayLogEvent
import io.github.palindrom615.relay.runtime.environment.RelayLogger
import io.github.palindrom615.relay.runtime.query.CatchTo
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.FieldErrorException
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderArgumentDefinition
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayResult
import io.github.palindrom615.relay.runtime.query.matchesInlineFragmentType
import io.github.palindrom615.relay.runtime.query.RequiredAction
import io.github.palindrom615.relay.runtime.query.RequiredFieldMissingException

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

/**
 * A client edge to a server object whose target record (or its
 * selected fields) is not in the store yet (loop6 L6-1), mirroring
 * relay-runtime's `snapshot.missingClientEdges`. Fetch [operation]
 * with [variables] (`{id: targetID}` for compiler-generated
 * `ClientEdgeQuery_*` operations) to satisfy it;
 * `RelayEnvironment.fetchMissingClientEdges` does exactly that.
 * [operation] is null when the artifact referenced it by name only
 * ([operationName] set) and generated code did not resolve it.
 */
public data class MissingClientEdge(
    val operation: ConcreteRequest?,
    val operationName: String?,
    val variables: Map<String, Any?>,
    val targetID: DataID,
    val fieldName: String,
)

public data class Snapshot(
    val data: Map<String, Any?>?,
    val isMissingData: Boolean,
    val seenRecords: Set<DataID>,
    val selector: SingularReaderSelector,
    /** Client edges to server objects not yet fetched (loop6 L6-1). */
    val missingClientEdges: List<MissingClientEdge> = emptyList(),
    /**
     * True when [isMissingData] is caused solely by [missingClientEdges]
     * (no other selected field/record is missing), so fetching those
     * edges can complete the snapshot. Compose fragment hooks render
     * partial data and fetch instead of throwing in this case.
     */
    val isMissingOnlyClientEdges: Boolean = false,
)

/**
 * One client-edge record materialization produced by a read (loop6
 * L6-1): the client record(s) to persist plus the weak parent ref
 * (`$r:<storageKey>`, mirroring relay-runtime's resolver-record link)
 * pointing at them. [RelayStore] installs a sink that writes these
 * into the store; a bare [RelayReader] traverses them ephemerally.
 */
internal class ClientEdgeMaterialization(
    val parentID: DataID,
    val parentStorageKey: String,
    val parentRef: RecordValue,
    val records: List<Record>,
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
    /**
     * Logger for `@required(action: LOG)` (loop6 L6-5), wired from
     * `RelayEnvironment.logger` through the store. Null means LOG reads
     * silently null the parent (no dev-mode configuration error, unlike
     * relay-runtime). A throwing logger never breaks a read.
     */
    private val logger: RelayLogger? = null,
) {
    /** Store-installed sink for client-edge materializations; see [ClientEdgeMaterialization]. */
    internal var materializationSink: ((List<ClientEdgeMaterialization>) -> Unit)? = null

    /** Ephemeral client records shared with a parent read (resolver dep fragments). */
    internal var inheritedClientRecords: MutableMap<DataID, Record>? = null

    public fun read(selector: SingularReaderSelector): Snapshot {
        val state = ReadState(
            resolvedVariables = resolveFragmentVariables(selector.node, selector.variables),
            owner = selector.node.name,
            throwOnFieldError = selector.node.throwOnFieldError,
            clientRecords = inheritedClientRecords ?: mutableMapOf(),
        )
        val data = readLinkedRecord(selector.dataID, selector.node.selections, state)
        if (state.materializations.isNotEmpty()) {
            materializationSink?.invoke(state.materializations)
        }
        return Snapshot(
            data = data,
            isMissingData = state.isMissingData,
            seenRecords = state.seenRecords,
            selector = selector,
            // The same edge can be read more than once in one snapshot
            // (repeated spreads / resolver deps); report it once so
            // fetchMissingClientEdges does not fetch duplicates.
            missingClientEdges = state.missingClientEdges.distinctBy {
                Triple(it.targetID, it.fieldName, it.operationName)
            },
            isMissingOnlyClientEdges = state.isMissingData &&
                state.missingClientEdges.isNotEmpty() &&
                !state.hasNonClientEdgeMissingData,
        )
    }

    private class ReadState(
        val resolvedVariables: Map<String, Any?>,
        val owner: String,
        val throwOnFieldError: Boolean,
        val seenRecords: MutableSet<DataID> = mutableSetOf(),
        var isMissingData: Boolean = false,
        var hasNonClientEdgeMissingData: Boolean = false,
        val missingClientEdges: MutableList<MissingClientEdge> = mutableListOf(),
        /** Client records materialized during this read, by ID. */
        val clientRecords: MutableMap<DataID, Record> = mutableMapOf(),
        val materializations: MutableList<ClientEdgeMaterialization> = mutableListOf(),
        /** Response-key path from the fragment root, for @required/@throwOnFieldError reporting. */
        val path: MutableList<String> = mutableListOf(),
        /**
         * Stored field errors encountered during this read (loop6 L6-4).
         * `@catch` consumes the entries added while reading its field;
         * entries nobody consumes are ignored unless
         * [throwOnFieldError] (or a field-level flag) throws first.
         */
        val seenFieldErrors: MutableList<FieldErrorException> = mutableListOf(),
        /** >0 while reading inside @catch, the only consumer of [seenFieldErrors]. */
        var catchDepth: Int = 0,
    ) {
        fun markMissing() {
            isMissingData = true
            hasNonClientEdgeMissingData = true
        }

        fun fieldPath(responseKey: String): String =
            (path + responseKey).joinToString(".")
    }

    /**
     * Records a stored GraphQL field error for [storageKey] on [record]
     * (the `__errors` map written at publish time), if any, and throws
     * [FieldErrorException] when [throwOnError] is set. Errors stored
     * only exist for null field values (publish-time rule, matching
     * relay-runtime), so an error accompanying non-null partial data
     * never throws here — also matching relay-runtime 21.0.1, verified
     * against the JS runtime.
     */
    private fun checkFieldErrors(
        record: Record,
        storageKey: String,
        responseKey: String,
        throwOnError: Boolean,
        state: ReadState,
    ) {
        // Plain reads pay no __errors lookup: only @throwOnFieldError
        // and @catch observe stored field errors.
        if (!throwOnError && state.catchDepth == 0) return
        val errors = (record.getScalar("__errors") as? Map<*, *>)
            ?.get(storageKey) as? List<*> ?: return
        if (errors.isEmpty()) return
        val messages = errors.mapNotNull { entry ->
            (entry as? Map<*, *>)?.get("message")?.toString()
        }.ifEmpty { listOf("Unknown field error") }
        val exception = FieldErrorException(state.fieldPath(responseKey), messages)
        state.seenFieldErrors.add(exception)
        if (throwOnError) throw exception
    }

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
                    checkFieldErrors(
                        record, key, selection.responseKey,
                        throwOnError = state.throwOnFieldError || selection.throwOnFieldError,
                        state = state,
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
                            state.markMissing()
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
                    checkFieldErrors(
                        record, key, selection.responseKey,
                        throwOnError = state.throwOnFieldError || selection.throwOnFieldError,
                        state = state,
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
                            target[selection.responseKey] = readChildRecord(
                                handledId, selection.selections, state, selection.responseKey,
                            )
                        } else {
                            state.markMissing()
                        }
                    } else if (selection.plural) {
                        val ids = record.getLinkedRecordIds(key)
                        if (ids == null) {
                            target[selection.responseKey] = null
                        } else {
                            val isWeakList =
                                record.fields[key] is RecordValue.WeakLinkedRecordListRef
                            target[selection.responseKey] = ids.mapIndexed { index, childId ->
                                when {
                                    childId == null -> null
                                    // Weak target collected by GC reads as
                                    // null, not missing (loop6 L6-1).
                                    isWeakList && state.clientRecords[childId] == null &&
                                        recordSource.get(childId) == null -> null
                                    else -> readChildRecord(
                                        childId, selection.selections, state,
                                        selection.responseKey, index.toString(),
                                    )
                                }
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
                            target[selection.responseKey] = readChildRecord(
                                childId, selection.selections, state, selection.responseKey,
                            )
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
                    val responseKey = extractResponseKey(selection.field)
                    val value = responseKey?.let { target[it] }
                    if (!ok || value == null) {
                        // Computed response-key path wins over the
                        // artifact path (relay-compiler 21.0.1 emits no
                        // path on RequiredField at all).
                        val fieldPath = responseKey?.let { state.fieldPath(it) }
                            ?: selection.path
                        when (selection.action) {
                            RequiredAction.THROW,
                            RequiredAction.DANGEROUSLY_THROW_ON_SEMANTICALLY_NULLABLE_FIELD,
                            -> throw RequiredFieldMissingException(fieldPath, state.owner)
                            RequiredAction.LOG -> {
                                // relayFieldLogger equivalent (loop6
                                // L6-5): log, then bubble null to the
                                // parent like NONE.
                                runCatching {
                                    logger?.log(
                                        RelayLogEvent.MissingRequiredField(
                                            fieldPath = fieldPath,
                                            owner = state.owner,
                                        ),
                                    )
                                }
                                return false
                            }
                            RequiredAction.NONE -> return false
                        }
                    }
                }

                is ReaderSelection.CatchField -> {
                    val responseKey = extractResponseKey(selection.field)
                    val errorMark = state.seenFieldErrors.size
                    state.catchDepth++
                    try {
                        val ok = readSelections(record, listOf(selection.field), target, state)
                        // Stored field errors under @catch convert to
                        // Err/null even without @throwOnFieldError
                        // (loop6 L6-4, matching relay-runtime); with it,
                        // the FieldErrorException throw below is caught
                        // the same way.
                        val fieldErrors = state.seenFieldErrors
                            .subList(errorMark, state.seenFieldErrors.size).toList()
                        while (state.seenFieldErrors.size > errorMark) {
                            state.seenFieldErrors.removeAt(state.seenFieldErrors.lastIndex)
                        }
                        if (responseKey != null) {
                            target[responseKey] = when {
                                fieldErrors.isNotEmpty() -> when (selection.to) {
                                    CatchTo.RESULT -> RelayResult.Err(fieldErrors)
                                    CatchTo.NULL -> null
                                }
                                !ok -> when (selection.to) {
                                    CatchTo.RESULT -> RelayResult.Err(
                                        listOf(
                                            RequiredFieldMissingException(
                                                state.fieldPath(responseKey), state.owner,
                                            ),
                                        ),
                                    )
                                    CatchTo.NULL -> null
                                }
                                selection.to == CatchTo.RESULT ->
                                    RelayResult.Ok(target[responseKey])
                                else -> target[responseKey]
                            }
                        }
                    } catch (t: Throwable) {
                        // @catch converts field errors, never coroutine
                        // cancellation (loop8): swallowing it would
                        // break structured concurrency for resolvers /
                        // handlers that suspend-check.
                        if (t is kotlin.coroutines.cancellation.CancellationException) throw t
                        while (state.seenFieldErrors.size > errorMark) {
                            state.seenFieldErrors.removeAt(state.seenFieldErrors.lastIndex)
                        }
                        if (responseKey != null) {
                            target[responseKey] = when (selection.to) {
                                CatchTo.RESULT -> RelayResult.Err(listOf(t))
                                CatchTo.NULL -> null
                            }
                        }
                    } finally {
                        state.catchDepth--
                    }
                }

                is ReaderSelection.ClientExtension -> {
                    // Client-only fields must NOT mark the snapshot as missing data
                    val prevMissing = state.isMissingData
                    val prevNonClientEdgeMissing = state.hasNonClientEdgeMissingData
                    val ok = readSelections(record, selection.selections, target, state)
                    state.isMissingData = prevMissing
                    state.hasNonClientEdgeMissingData = prevNonClientEdgeMissing
                    if (!ok) return false
                }

                is ReaderSelection.RelayResolver -> {
                    target[selection.responseKey] =
                        evaluateResolver(record, selection, state)
                }

                is ReaderSelection.ClientEdgeToClientObject -> {
                    if (!readClientEdgeToClientObject(record, selection, target, state)) {
                        return false
                    }
                }

                is ReaderSelection.ClientEdgeToServerObject -> {
                    if (!readClientEdgeToServerObject(record, selection, target, state)) {
                        return false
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
        is ReaderSelection.ClientEdgeToClientObject -> sel.responseKey
        is ReaderSelection.ClientEdgeToServerObject -> sel.responseKey
        else -> null
    }

    /**
     * Evaluates one Relay Resolver field on [record]: reads its root
     * fragment (merging seen records, missing client edges, and
     * materializations into [state]) and invokes the registered
     * implementation. For fields on a client type the root fragment is
     * the compiler's `<Type>____relay_model_instance` fragment, so
     * depData is `{__relay_model_instance: <model>}`; generated
     * register helpers unwrap it to the typed model.
     */
    private fun evaluateResolver(
        record: Record,
        selection: ReaderSelection.RelayResolver,
        state: ReadState,
    ): Any? {
        val depData = selection.fragment?.let { depFrag ->
            val depReader = RelayReader(recordSource, missingFieldHandlers, relayResolvers, logger)
            depReader.inheritedClientRecords = state.clientRecords
            depReader.materializationSink = { state.materializations.addAll(it) }
            val depSnap = depReader.read(
                SingularReaderSelector(record.id, depFrag, state.resolvedVariables),
            )
            state.seenRecords.addAll(depSnap.seenRecords)
            state.missingClientEdges.addAll(depSnap.missingClientEdges)
            // Propagate root-fragment missingness (loop8): a resolver
            // whose dependency field is absent must mark the snapshot
            // missing, or fetch policies skip the network and render
            // the resolver's partial-input result as complete.
            if (depSnap.isMissingData) {
                state.isMissingData = true
                if (!depSnap.isMissingOnlyClientEdges) {
                    state.hasNonClientEdgeMissingData = true
                }
            }
            depSnap.data
        } ?: record.fields.mapValues { (_, v) ->
            (v as? RecordValue.ScalarValue)?.value
        }
        val explicit = selection.resolverFunction
        if (explicit != null) return explicit(depData)
        // Root record typename is __Root; resolver docblocks/generated
        // helpers register Query-root fields under "Query" (loop6 L6-1).
        val parentType = if (record.typename == ROOT_TYPE) "Query" else record.typename
        val fn = relayResolvers?.resolve(
            parentType, selection.name, selection.resolverModule,
        ) ?: throw MissingRelayResolverException(
            parentType, selection.name, selection.resolverModule,
        )
        return fn(depData, resolveArgs(selection.args, state.resolvedVariables))
    }

    /** Storage key of a client-edge backing/linked field on its parent record. */
    private fun clientEdgeStorageKey(
        backing: ReaderSelection.RelayResolver,
        linked: ReaderSelection.LinkedField,
        state: ReadState,
    ): String = linked.storageKey ?: StorageKey.format(
        linked.name,
        resolveArgs(linked.args.ifEmpty { backing.args }, state.resolvedVariables),
    )

    /**
     * Client edge to a client type (loop6 L6-1). The backing resolver
     * returns the model (weak type: full model object; strong type:
     * `{id}`/id, model produced by the type's model resolver), or a
     * list of them for a plural edge. Each model materializes as a
     * client record carrying `__relay_model_instance`, and the linked
     * field's sub-selections are read against it — so fragment spreads
     * on the returned type emit a fragment ref to that record, and
     * nested resolver fields receive the model via their
     * `__relay_model_instance` root fragment. A null return reads as
     * null (not missing data), matching relay-runtime.
     */
    private fun readClientEdgeToClientObject(
        record: Record,
        selection: ReaderSelection.ClientEdgeToClientObject,
        target: MutableMap<String, Any?>,
        state: ReadState,
    ): Boolean {
        val backing = selection.backingField
        val linked = selection.linkedField
        val concreteType = selection.concreteType ?: linked.concreteType
            ?: backing.normalizationInfo?.concreteType
            ?: error(
                "ClientEdgeToClientObject for field '${backing.name}' on '${record.typename}' " +
                    "has no concreteType; the artifact is malformed or hand-built without one",
            )
        val normalizationInfo = backing.normalizationInfo
        if (normalizationInfo != null && normalizationInfo.kind != "WeakModel") {
            error(
                "Unsupported Relay Resolver normalizationInfo kind '${normalizationInfo.kind}' " +
                    "for client edge '${record.typename}.${backing.name}' (supported: WeakModel)",
            )
        }
        val weak = normalizationInfo != null
        val storageKey = clientEdgeStorageKey(backing, linked, state)
        val value = evaluateResolver(record, backing, state)
        val records = mutableListOf<Record>()
        fun materialize(model: Any?, index: Int?): Record? {
            if (model == null) return null
            val clientRecord = if (weak) {
                // relay-runtime: client:<Type>:<generateClientID(parent,
                // $r:<field>)> — server parent u1 gives
                // client:LocalProfile:client:u1:$r:profile; client
                // parent client:root gives
                // client:LocalProfile:client:root:$r:profiles:0
                // (golden-trace verified).
                val parentClientID = if (record.id.startsWith("client:")) {
                    "${record.id}:\$r:$storageKey"
                } else {
                    "client:${record.id}:\$r:$storageKey"
                }
                val id = "client:$concreteType:$parentClientID" +
                    (index?.let { ":$it" } ?: "")
                Record(
                    id,
                    concreteType,
                    mutableMapOf(
                        "__typename" to RecordValue.ScalarValue(concreteType),
                        "__relay_model_instance" to RecordValue.ScalarValue(model),
                    ),
                )
            } else {
                val modelId = extractClientEdgeId(model)
                    ?: error(
                        "Relay Resolver '${record.typename}.${backing.name}' returned a value " +
                            "without an id for strong client type '$concreteType': $model. " +
                            "Return {id: ...} (or the id string) and register the " +
                            "'$concreteType' model resolver, or return the full model map.",
                    )
                val resolvedModel = resolveStrongModel(selection, concreteType, model, modelId, state)
                Record(
                    "client:$concreteType:$modelId",
                    concreteType,
                    mutableMapOf(
                        "__typename" to RecordValue.ScalarValue(concreteType),
                        "id" to RecordValue.ScalarValue(modelId),
                        "__relay_model_instance" to RecordValue.ScalarValue(resolvedModel),
                    ),
                )
            }
            records.add(clientRecord)
            state.clientRecords[clientRecord.id] = clientRecord
            return clientRecord
        }
        if (linked.plural) {
            if (value == null) {
                target[selection.responseKey] = null
                state.materializations.add(
                    ClientEdgeMaterialization(
                        record.id, "\$r:$storageKey",
                        RecordValue.WeakLinkedRecordListRef(emptyList()), records,
                    ),
                )
                return true
            }
            val list = value as? List<*> ?: error(
                "Relay Resolver '${record.typename}.${backing.name}' must return a list " +
                    "for plural client edge to '$concreteType', was: $value",
            )
            val ids = mutableListOf<DataID?>()
            val items = mutableListOf<Map<String, Any?>?>()
            for ((index, element) in list.withIndex()) {
                if (element == null && !weak) {
                    // relay-runtime invariant: plural strong edges may
                    // not contain nulls (weak plural edges may).
                    error(
                        "Relay Resolver '${record.typename}.${backing.name}' returned a null " +
                            "element at index $index for plural client edge to strong type " +
                            "'$concreteType'; plural edges to strong types cannot contain nulls",
                    )
                }
                val clientRecord = materialize(element, index)
                ids.add(clientRecord?.id)
                if (clientRecord == null) {
                    // relay-runtime drops null elements from plural
                    // weak edges in the snapshot (the materialized ID
                    // list keeps the null so record indexes stay
                    // stable); verified against relay-runtime 21.0.1
                    // golden traces.
                    if (!weak) items.add(null)
                } else {
                    val item = readChildRecord(
                        clientRecord.id, linked.selections, state,
                        selection.responseKey, index.toString(),
                    )
                    items.add(item)
                }
            }
            target[selection.responseKey] = items
            state.materializations.add(
                ClientEdgeMaterialization(
                    record.id, "\$r:$storageKey",
                    RecordValue.WeakLinkedRecordListRef(ids), records,
                ),
            )
        } else {
            val clientRecord = materialize(value, null)
            if (clientRecord == null) {
                target[selection.responseKey] = null
            } else {
                val item = readChildRecord(
                    clientRecord.id, linked.selections, state, selection.responseKey,
                ) ?: return false
                target[selection.responseKey] = item
            }
            state.materializations.add(
                ClientEdgeMaterialization(
                    record.id, "\$r:$storageKey",
                    RecordValue.WeakLinkedRecordRef(clientRecord?.id), records,
                ),
            )
        }
        return true
    }

    /**
     * Strong client type model: when a model resolver is registered
     * (artifact `modelResolvers`, or the registry under
     * `(concreteType, "__relay_model_instance")`) it is invoked with
     * depData `{id: modelId}` — the Kotlin form of JS
     * `resolverDataInjector(<Type>__id, ModelFn, 'id')`. Without one, a
     * backing return carrying more than the id is used as the model
     * directly; an id-only return fails fast with guidance.
     */
    private fun resolveStrongModel(
        selection: ReaderSelection.ClientEdgeToClientObject,
        concreteType: String,
        returned: Any,
        modelId: DataID,
        state: ReadState,
    ): Any {
        val modelResolver = selection.modelResolvers[concreteType]
            ?: selection.modelResolvers.values.firstOrNull()
        val explicit = modelResolver?.resolverFunction
        if (explicit != null) {
            return explicit(mapOf("id" to modelId))
                ?: error("Model resolver for '$concreteType' returned null for id '$modelId'")
        }
        val fn = relayResolvers?.resolve(
            concreteType, "__relay_model_instance", modelResolver?.resolverModule,
        )
        if (fn != null) {
            return fn(mapOf("id" to modelId), emptyMap())
                ?: error("Model resolver for '$concreteType' returned null for id '$modelId'")
        }
        if (returned is Map<*, *> && returned.keys.any { it != "id" }) return returned
        if (returned !is Map<*, *> && returned !is String && returned !is FragmentRef<*>) {
            return returned
        }
        throw MissingRelayResolverException(
            concreteType, "__relay_model_instance", modelResolver?.resolverModule,
        )
    }

    /**
     * Client edge to a server `Node` type (loop6 L6-1). The backing
     * resolver returns `{id}` (or the id string / a fragment ref); the
     * linked sub-selections read from that server record. A target
     * that is absent (or whose selected fields are missing) omits the
     * field, marks the snapshot missing, and records a
     * [MissingClientEdge] — relay-runtime's `missingClientEdges`
     * shape — instead of reading as null. A null return reads as
     * null. Plural server edges are rejected by relay-compiler; a
     * hand-built plural edge reads a list of ids the same way.
     */
    private fun readClientEdgeToServerObject(
        record: Record,
        selection: ReaderSelection.ClientEdgeToServerObject,
        target: MutableMap<String, Any?>,
        state: ReadState,
    ): Boolean {
        val backing = selection.backingField
        val linked = selection.linkedField
        val storageKey = clientEdgeStorageKey(backing, linked, state)
        val value = evaluateResolver(record, backing, state)
        fun readTarget(returned: Any?, index: Int? = null): Map<String, Any?>? {
            if (returned == null) return null
            val targetID = extractClientEdgeId(returned)
                ?: error(
                    "Relay Resolver '${record.typename}.${backing.name}' must return " +
                        "{id: ...} (or the id string) for a client edge to a server type, " +
                        "was: $returned",
                )
            state.seenRecords.add(targetID)
            val targetRecord = state.clientRecords[targetID] ?: recordSource.get(targetID)
            if (targetRecord == null) {
                if (!recordSource.isDeleted(targetID)) {
                    state.isMissingData = true
                    state.missingClientEdges.add(
                        MissingClientEdge(
                            operation = selection.operation,
                            operationName = selection.operationName
                                ?: selection.operation?.params?.name,
                            variables = mapOf("id" to targetID),
                            targetID = targetID,
                            fieldName = backing.name,
                        ),
                    )
                }
                return null
            }
            val missingBefore = state.isMissingData
            val nonClientEdgeMissingBefore = state.hasNonClientEdgeMissingData
            val item = if (index == null) {
                readChildRecord(targetID, linked.selections, state, selection.responseKey)
            } else {
                readChildRecord(
                    targetID, linked.selections, state,
                    selection.responseKey, index.toString(),
                )
            }
            if (state.isMissingData && !missingBefore) {
                // Selected fields of the target are not fetched yet:
                // the client-edge query fetches exactly those.
                state.missingClientEdges.add(
                    MissingClientEdge(
                        operation = selection.operation,
                        operationName = selection.operationName
                            ?: selection.operation?.params?.name,
                        variables = mapOf("id" to targetID),
                        targetID = targetID,
                        fieldName = backing.name,
                    ),
                )
                if (!nonClientEdgeMissingBefore) {
                    // Missingness is attributable to this edge alone
                    // unless a nested non-edge field also missed; the
                    // nested read cannot distinguish, so keep the flag
                    // only when nothing else was missing before.
                    state.hasNonClientEdgeMissingData = false
                }
            }
            return item
        }
        if (linked.plural) {
            if (value == null) {
                target[selection.responseKey] = null
                return true
            }
            val list = value as? List<*> ?: error(
                "Relay Resolver '${record.typename}.${backing.name}' must return a list " +
                    "for a plural client edge, was: $value",
            )
            target[selection.responseKey] = list.mapIndexed { index, it -> readTarget(it, index) }
            state.materializations.add(
                ClientEdgeMaterialization(
                    record.id, "\$r:$storageKey",
                    RecordValue.WeakLinkedRecordListRef(
                        list.map { it?.let { extractClientEdgeId(it) } },
                    ),
                    emptyList(),
                ),
            )
        } else {
            val item = readTarget(value)
            // Absent target omits the key (relay-runtime shape); an
            // explicit null return reads as null.
            if (value == null || item != null) {
                target[selection.responseKey] = item
            }
            state.materializations.add(
                ClientEdgeMaterialization(
                    record.id, "\$r:$storageKey",
                    RecordValue.WeakLinkedRecordRef(value?.let { extractClientEdgeId(it) }),
                    emptyList(),
                ),
            )
        }
        return true
    }

    /** `{id}` map / id string / fragment ref -> target ID; null when unextractable. */
    private fun extractClientEdgeId(value: Any?): DataID? = when (value) {
        is String -> value.takeIf { it.isNotEmpty() }
        is Map<*, *> -> (value["id"] as? String)?.takeIf { it.isNotEmpty() }
            ?: (value["__id"] as? String)?.takeIf { it.isNotEmpty() }
        is FragmentRef<*> -> value.__id
        else -> null
    }

    /** [readLinkedRecord] with [segments] pushed onto the reporting path. */
    private fun readChildRecord(
        dataID: DataID,
        selections: List<ReaderSelection>,
        state: ReadState,
        vararg segments: String,
    ): Map<String, Any?>? {
        state.path.addAll(segments)
        try {
            return readLinkedRecord(dataID, selections, state)
        } finally {
            repeat(segments.size) { state.path.removeAt(state.path.lastIndex) }
        }
    }

    private fun readLinkedRecord(
        dataID: DataID,
        selections: List<ReaderSelection>,
        state: ReadState,
    ): Map<String, Any?>? {
        state.seenRecords.add(dataID)
        val record = state.clientRecords[dataID] ?: recordSource.get(dataID)
        if (record == null) {
            if (!recordSource.isDeleted(dataID)) {
                state.markMissing()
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
