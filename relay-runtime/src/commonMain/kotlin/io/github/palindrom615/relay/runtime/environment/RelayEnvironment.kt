@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.handlers.AppendEdgeHandler
import io.github.palindrom615.relay.runtime.handlers.AppendNodeHandler
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.handlers.DeleteEdgeHandler
import io.github.palindrom615.relay.runtime.handlers.DeleteRecordHandler
import io.github.palindrom615.relay.runtime.handlers.PrependEdgeHandler
import io.github.palindrom615.relay.runtime.handlers.PrependNodeHandler
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.IncrementalPending
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.network.RawResponseEnvelope
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.store.generateUniqueClientID
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.HandlerProvider
import io.github.palindrom615.relay.runtime.store.OperationTracker
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.StreamingJsonNormalizer
import io.github.palindrom615.relay.runtime.store.RelayResolverRegistry
import io.github.palindrom615.relay.runtime.store.JsonPayloadNode
import io.github.palindrom615.relay.runtime.store.MapPayloadNode
import io.github.palindrom615.relay.runtime.store.jsonScalarValue
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.PayloadNode
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.Snapshot
import io.github.palindrom615.relay.runtime.store.StorageKey
import io.github.palindrom615.relay.runtime.store.StoreLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * Fetch policies mirroring react-relay / relay-runtime:
 * - [STORE_OR_NETWORK] (default): use the store if [io.github.palindrom615.relay.runtime.store.Availability.AVAILABLE];
 *   fetch if data is missing or stale.
 * - [STORE_AND_NETWORK]: render/emit cached data first (even if stale), then
 *   always fetch and render/emit the network result.
 * - [NETWORK_ONLY]: always fetch; cached data is not rendered first.
 * - [STORE_ONLY]: never fetch; render cached data even if stale, fail/suspend
 *   only if data is missing.
 */
public enum class FetchPolicy {
    STORE_OR_NETWORK,
    STORE_AND_NETWORK,
    NETWORK_ONLY,
    STORE_ONLY,
}

public open class RelayEnvironment(
    public val network: Network,
    public val store: RelayStore = RelayStore(),
    public val handlerProvider: HandlerProvider = defaultHandlerProvider(),
    public val operationTracker: OperationTracker = OperationTracker(),
    public val logger: RelayLogger? = null,
    public val normalizationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Relay Resolver implementations; merged into [store]'s registry. */
    relayResolvers: RelayResolverRegistry? = null,
    /**
     * Opt-in network response cache (parity item 19), the equivalent of
     * wiring Relay's `RelayQueryResponseCache` into the network layer:
     * query execution serves a fresh cached response (publishing it to the
     * store) without a network request, and stores error-free query
     * responses. Mutations/subscriptions are never cached. Null (default)
     * disables it. Clear via `queryResponseCache?.clear()`.
     */
    public val queryResponseCache: QueryResponseCache? = null,
    /**
     * GraphQL `errors` delivery policy; see [GraphQLErrorPolicy].
     * Default [GraphQLErrorPolicy.DELIVER] (loop6 L6-10) matches
     * relay-runtime JS: errors accompanying partial data are
     * delivered, not thrown. [GraphQLErrorPolicy.THROW] is the opt-in
     * pre-0.2.0 behavior.
     */
    public val graphQLErrorPolicy: GraphQLErrorPolicy = GraphQLErrorPolicy.DELIVER,
    /**
     * Streaming JSON normalization for raw-text responses (loop4 L4-2).
     * Default true: responses carrying undecoded JSON text (built-in
     * HTTP/multipart/batch/graphql-ws paths) are normalized by
     * `StreamingJsonNormalizer` directly from the text, with no
     * intermediate JSON tree. Set false to fall back to the
     * kotlinx.serialization tree path for those responses (e.g. to
     * bisect a suspected streaming divergence, or for payloads that rely
     * on tree-decoder leniency such as duplicate top-level `"data"` keys
     * or nesting deeper than the streaming reader's limit). Responses
     * that arrive already decoded (Map or JsonElement payloads from
     * custom networks/mocks) always use the tree/Map normalizer,
     * regardless of this flag.
     */
    public val useStreamingJsonNormalization: Boolean = true,
) {
    init {
        if (relayResolvers != null) store.relayResolvers.registerAll(relayResolvers)
        if (logger != null) {
            store.onStorePublish = { count -> logSafely(RelayLogEvent.StorePublish(count)) }
            store.onGcCompleted = { remaining -> logSafely(RelayLogEvent.GcCompleted(remaining)) }
            // @required(action: LOG) events (loop6 L6-5) are emitted by
            // the reader; the reader guards the call itself.
            store.relayLogger = logger
        }
    }

    /** Logging must never break execution. */
    private fun logSafely(event: RelayLogEvent) {
        runCatching { logger?.log(event) }
    }

    /**
     * Prepares a freshly received response for envelope/data reads.
     * With [useStreamingJsonNormalization] off, a raw-text response is
     * tree-decoded and primed (envelope + `data`) BEFORE any
     * `hasData`/`errors`/`data` read, so the tree fallback is
     * consistent end to end: the streaming reader never sees payloads
     * it would reject (duplicate `"data"` keys, depth > its limit),
     * not even via the early `hasData` check or a mutation updater
     * reading `response.data`. With the flag on this is a no-op and
     * reads keep their lazy streaming behavior.
     */
    private fun prepareResponse(response: GraphQLResponse) {
        if (!useStreamingJsonNormalization) response.primeRawTreeFromText()
    }

    private val inFlightLock = StoreLock()
    private val inFlightQueries = mutableMapOf<String, CompletableDeferred<GraphQLResponse>>()

    /**
     * Registers [operation] as pending in [operationTracker] against the
     * owners it can affect (operations retained right now, plus itself);
     * returns the completion callback. See [OperationTracker].
     */
    private fun trackPending(operation: OperationDescriptor): () -> Unit {
        val affectedOwners = store.retainedOperationsSnapshot().toSet() + operation
        operationTracker.update(operation, affectedOwners)
        return { operationTracker.complete(operation) }
    }

    public suspend fun execute(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
    ): GraphQLResponse {
        // In-flight protection (parity item 18): retain the operation for
        // the duration of the fetch so GC cannot collect records this
        // operation is about to publish/read.
        val operation = OperationDescriptor(request, variables)
        val inFlightRetain = store.retain(operation)
        val completeTracking = trackPending(operation)
        try {
            return executeRetained(request, variables, operation)
        } finally {
            completeTracking()
            inFlightRetain.dispose()
            // Recently-executed queries enter the release buffer (when
            // configured), mirroring relay-runtime's temporary query roots:
            // they survive GC until pushed out of the buffer.
            if (request.params.operationKind == OperationKind.QUERY &&
                store.gcReleaseBufferSize > 0
            ) {
                store.retain(operation).dispose()
            }
        }
    }

    /**
     * Fetches client edges to server objects that [selector]'s
     * snapshot is missing (loop6 L6-1), mirroring the React layer's
     * handling of `snapshot.missingClientEdges`: each missing edge's
     * compiler-generated `ClientEdgeQuery_*` operation is executed
     * with `{id: targetID}`, then the snapshot is re-read; nested
     * edges (an edge target selecting another edge) are fetched in
     * later rounds. Already-fetched (operation, target) pairs are not
     * re-fetched within one call, so an edge whose target stays
     * missing (e.g. `node(id:)` returns null) terminates instead of
     * looping; at most [MAX_CLIENT_EDGE_FETCHES] edge fetches run per
     * call. Returns the final snapshot (which may still be missing
     * non-edge data, or edges whose operation was referenced by name
     * only — those fail fast with guidance).
     *
     * [execute] deliberately does not call this (relay-runtime's
     * `environment.execute` does not fetch client edges either);
     * `fetchQuery` and the Compose query/fragment hooks do.
     */
    public suspend fun fetchMissingClientEdges(selector: SingularReaderSelector): Snapshot {
        var snapshot = store.lookup(selector)
        val fetched = mutableSetOf<Pair<String, DataID>>()
        var fetches = 0
        while (snapshot.missingClientEdges.isNotEmpty()) {
            val pending = snapshot.missingClientEdges
                .distinctBy { edge ->
                    (edge.operation?.params?.name ?: edge.operationName ?: "") to
                        edge.targetID
                }
                .filter { edge ->
                    val key = (edge.operation?.params?.name ?: edge.operationName ?: "") to
                        edge.targetID
                    key !in fetched
                }
            if (pending.isEmpty()) break
            for (edge in pending) {
                val operation = edge.operation ?: error(
                    "Missing client edge '${edge.fieldName}' to record '${edge.targetID}' " +
                        "references operation '${edge.operationName}' by name only; generate " +
                        "the artifact set with RelayCompilerRunner so the client-edge " +
                        "operation resolves to the generated query object, or fetch it " +
                        "manually with execute()",
                )
                fetched.add(operation.params.name to edge.targetID)
                if (++fetches > MAX_CLIENT_EDGE_FETCHES) {
                    error(
                        "Client-edge waterfall for '${selector.node.name}' exceeded " +
                            "$MAX_CLIENT_EDGE_FETCHES fetches; a resolver is likely " +
                            "returning a new target id on every read",
                    )
                }
                execute(operation, edge.variables)
            }
            snapshot = store.lookup(selector)
        }
        return snapshot
    }

    /** [fetchMissingClientEdges] for an operation's root selector. */
    public suspend fun fetchMissingClientEdges(operation: OperationDescriptor): Snapshot =
        fetchMissingClientEdges(operation.root)

    private suspend fun executeRetained(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
        operation: OperationDescriptor,
    ): GraphQLResponse {
        if (request.params.operationKind != OperationKind.QUERY) {
            val response = network.executeRequest(request, variables)
            val outcome = applyChunk(
                request, variables, response,
                rootID = generateUniqueClientID(), state = IncrementalState(),
            )
            throwIfChunkErrors(outcome, response)
            checkSingleResponseComplete(request, response)
            return mergedResponse(listOf(response), listOf(outcome))
        }

        val cacheID = request.params.id ?: request.params.name
        queryResponseCache?.get(cacheID, variables)?.let { cached ->
            prepareResponse(cached)
            if (cached.hasData) {
                publishResponse(request, variables, cached)
            }
            throwIfErrors(cached)
            return cached
        }

        // In-flight dedup (parity item 20): identical concurrent queries
        // share one network fetch. The shared fetch runs in a detached
        // supervisor scope inheriting the leader's dispatcher, so cancelling
        // the leader (or any awaiter) never cancels the fetch for the other
        // awaiters; each awaiter only cancels its own await. If every
        // awaiter cancels, the fetch still completes and publishes/caches.
        val dedupKey = StorageKey.formatCacheKey(cacheID, variables)
        val (deferred, isLeader) = inFlightLock.withLock {
            val existing = inFlightQueries[dedupKey]
            if (existing != null) {
                existing to false
            } else {
                val created = CompletableDeferred<GraphQLResponse>()
                inFlightQueries[dedupKey] = created
                created to true
            }
        }
        if (isLeader) {
            val sharedScope = CoroutineScope(currentCoroutineContext() + SupervisorJob())
            val shared = sharedScope.async {
                logSafely(RelayLogEvent.QueryFetch(request.params.name, variables))
                // Loop5 L5-6: `@defer`/`@stream` queries consume the
                // network stream function so chunks publish
                // progressively to store subscribers (Compose
                // `useLazyLoadQuery` renders partial data, then the
                // completed data); the awaited result is the merged
                // final response. Ordinary queries keep the single
                // fetch (batching/GET/APQ untouched), and a single
                // response that still carries incremental entries has
                // them applied too.
                val response = if (operationHasIncremental(request) && network.hasStreamFetch) {
                    collectIncrementalQuery(request, variables)
                } else {
                    val single = network.executeRequest(request, variables)
                    val outcome = withContext(normalizationDispatcher) {
                        applyChunk(request, variables, single, ROOT_ID, IncrementalState())
                    }
                    throwIfChunkErrors(outcome, single)
                    checkSingleResponseComplete(request, single)
                    mergedResponse(listOf(single), listOf(outcome))
                }
                // Only error-free responses are cached (also under DELIVER).
                // Incremental responses are cached in merged form, so a
                // cache hit republishes complete data (stream items are
                // not appended twice).
                if (response.errors.isNullOrEmpty()) {
                    queryResponseCache?.set(cacheID, variables, response)
                }
                response
            }
            shared.invokeOnCompletion { cause ->
                if (cause == null) {
                    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                    deferred.complete(shared.getCompleted())
                } else {
                    deferred.completeExceptionally(cause)
                }
                inFlightLock.withLock {
                    if (inFlightQueries[dedupKey] === deferred) {
                        inFlightQueries.remove(dedupKey)
                    }
                }
            }
        }
        return deferred.await()
    }

    /**
     * Executes a query supporting `@defer` and `@stream` incremental
     * delivery chunks, emitting each chunk after it has been published
     * to the store. Both envelope generations are consumed
     * (`deferSpec=20220824` label/path entries and the newer
     * pending/completed id/subPath entries, loop5 L5-6). GraphQL
     * errors follow [graphQLErrorPolicy]: under THROW the chunk is
     * emitted, then the flow terminates with [GraphQLResponseException];
     * under DELIVER errors are delivered on the chunk (field errors are
     * also stored as `__errors`) and the flow continues, unless no data
     * or incremental payload has been delivered at all.
     *
     * The standard [execute] path (and therefore Compose
     * `useLazyLoadQuery`) consumes incremental delivery the same way
     * for operations containing `@defer`/`@stream`; this entry point
     * remains for callers that want the chunk stream itself.
     */
    public fun executeIncremental(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
    ): Flow<GraphQLResponse> = flow {
        val operation = OperationDescriptor(request, variables)
        val inFlightRetain = store.retain(operation)
        val completeTracking = trackPending(operation)
        try {
            val state = IncrementalState()
            var sawChunk = false
            var lastHasNext = false
            network.executeStreamRequest(request, variables).collect { chunk ->
                sawChunk = true
                val outcome = applyChunk(request, variables, chunk, ROOT_ID, state)
                // After applyChunk: with streaming normalization off it
                // primes the tree envelope, so hasNext does not rescan
                // raw text the streaming reader would reject.
                lastHasNext = chunk.hasNext
                emit(chunk)
                throwIfChunkErrors(outcome, chunk)
            }
            checkIncrementalStreamComplete(request, state, sawChunk, lastHasNext)
        } finally {
            completeTracking()
            inFlightRetain.dispose()
        }
    }

    /** Cross-chunk incremental state: pending announcements + delivery flag. */
    private class IncrementalState {
        val pendingByID: MutableMap<String, IncrementalPending> = mutableMapOf()
        var deliveredPayload: Boolean = false
    }

    private class ChunkOutcome(
        /** Top-level + incremental + completed errors of the chunk. */
        val errors: List<GraphQLError>,
        /** True when this or an earlier chunk delivered data/incremental payload. */
        val hasPayload: Boolean,
        /** Incremental entries with their effective (resolved) paths. */
        val effectiveIncremental: List<Pair<IncrementalPayload, List<Any>>>,
    )

    /**
     * Publishes one response chunk: `data` normalization, then all
     * incremental entries merged (AST-based, see [IncrementalMerger])
     * plus incremental/completed field errors as one sparse delta
     * overlay over the base source (parity item 23: O(chunk + path),
     * independent of store size), so subscribers see one publish per
     * chunk. Pending announcements are registered before entries are
     * resolved; completed ids are retired after.
     */
    private fun applyChunk(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
        chunk: GraphQLResponse,
        rootID: DataID,
        state: IncrementalState,
        publishData: Boolean = true,
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
        storeTopLevelFieldErrors: Boolean? = null,
    ): ChunkOutcome {
        prepareResponse(chunk)
        if (publishData && chunk.hasData) {
            publishResponse(request, variables, chunk, updater, rootID = rootID)
        }
        for (pending in chunk.pending.orEmpty()) {
            state.pendingByID[pending.id] = pending
        }
        val incrementalList = chunk.incremental.orEmpty()
        val effective = incrementalList.map { payload ->
            // Unknown pending id (loop8): an entry addressed only by an
            // id that was never announced (or already completed) has no
            // known merge path; merging it at subPath/root would
            // corrupt unrelated records. Fail fast instead. Entries
            // carrying their own path remain valid without pending.
            if (payload.id != null && payload.path.isEmpty() &&
                payload.id !in state.pendingByID &&
                (payload.data != null || payload.dataJson != null ||
                    payload.itemValues != null || payload.itemsJson != null)
            ) {
                throw IllegalStateException(
                    "Incremental payload references unknown pending id " +
                        "'${payload.id}': the server never announced it in " +
                        "`pending` (or it already completed), so its merge " +
                        "path is unknown",
                )
            }
            payload to effectivePath(payload, state)
        }
        val incrementalErrors = incrementalList.flatMap { it.errors.orEmpty() }
        val completedErrors = chunk.completed.orEmpty().flatMap { it.errors.orEmpty() }
        // Top-level field errors were already stored by normalization
        // when data was published; store them here only otherwise.
        val fieldErrors = incrementalErrors + completedErrors +
            if (storeTopLevelFieldErrors ?: !(publishData && chunk.hasData)) {
                chunk.errors.orEmpty()
            } else {
                emptyList()
            }
        if (effective.isNotEmpty() || fieldErrors.isNotEmpty()) {
            store.applyBaseDelta { overlay ->
                val merger = IncrementalMerger(
                    overlay, store.scalarCodecs, request.operation, variables,
                )
                for ((payload, path) in effective) {
                    val dataNode: PayloadNode? = payload.dataJson?.let { JsonPayloadNode(it) }
                        ?: payload.data?.let { MapPayloadNode(it) }
                    if (dataNode != null) {
                        merger.applyData(rootID, path, dataNode)
                    }
                    val items = incrementalItems(payload)
                    if (items != null) {
                        merger.applyItems(rootID, path, items)
                    }
                }
                applyFieldErrors(overlay, rootID, fieldErrors, request, variables)
                if (merger.handlePayloads.isNotEmpty()) {
                    val proxy = RecordSourceProxy(
                        overlay, invalidateStore = { store.invalidateStore() },
                    )
                    applyHandlers(proxy, merger.handlePayloads)
                }
                true
            }
        }
        for (completed in chunk.completed.orEmpty()) {
            state.pendingByID.remove(completed.id)
        }
        val chunkHasPayload = chunk.hasData || incrementalList.any {
            it.data != null || it.itemValues != null
        }
        val hasPayload = state.deliveredPayload || chunkHasPayload
        state.deliveredPayload = hasPayload
        return ChunkOutcome(
            errors = chunk.errors.orEmpty() + incrementalErrors + completedErrors,
            hasPayload = hasPayload,
            effectiveIncremental = effective,
        )
    }

    /**
     * Effective merge path of an incremental entry: its own `path`
     * (20220824 envelope, or servers sending path + completed), else
     * the pending announcement's path plus `subPath` (newer envelope).
     */
    private fun effectivePath(payload: IncrementalPayload, state: IncrementalState): List<Any> =
        if (payload.path.isNotEmpty()) {
            payload.path
        } else {
            val pending = payload.id?.let { state.pendingByID[it] }
            pending?.path.orEmpty() + payload.subPath.orEmpty()
        }

    /** Streamed items as merger items, preserving scalar items verbatim. */
    private fun incrementalItems(payload: IncrementalPayload): List<IncrementalMerger.Item>? {
        payload.itemsJson?.let { array ->
            return array.map { element ->
                val obj = element as? kotlinx.serialization.json.JsonObject
                if (obj != null) {
                    IncrementalMerger.Item(JsonPayloadNode(obj), null)
                } else {
                    IncrementalMerger.Item(null, jsonScalarValue(element))
                }
            }
        }
        return payload.itemValues?.map { value ->
            @Suppress("UNCHECKED_CAST")
            val map = value as? Map<String, Any?>
            if (map != null) {
                IncrementalMerger.Item(MapPayloadNode(map), null)
            } else {
                IncrementalMerger.Item(null, value)
            }
        }
    }

    /**
     * Surfaces chunk errors per [graphQLErrorPolicy] after the chunk
     * has been published (and, for flow entry points, emitted).
     */
    private fun throwIfChunkErrors(outcome: ChunkOutcome, chunk: GraphQLResponse) {
        if (outcome.errors.isNotEmpty() &&
            (graphQLErrorPolicy == GraphQLErrorPolicy.THROW || !outcome.hasPayload)
        ) {
            throw GraphQLResponseException(outcome.errors, chunk.data)
        }
    }

    /**
     * Consumes the network stream for a `@defer`/`@stream` query on
     * the standard [execute] path (loop5 L5-6): each chunk publishes
     * progressively; the result is the merged final response. Under
     * THROW the first error chunk terminates the stream after being
     * applied, exactly as [executeIncremental].
     */
    private suspend fun collectIncrementalQuery(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
    ): GraphQLResponse {
        val state = IncrementalState()
        val chunks = mutableListOf<GraphQLResponse>()
        val outcomes = mutableListOf<ChunkOutcome>()
        network.executeStreamRequest(request, variables).collect { chunk ->
            val outcome = withContext(normalizationDispatcher) {
                applyChunk(request, variables, chunk, ROOT_ID, state)
            }
            chunks.add(chunk)
            outcomes.add(outcome)
            throwIfChunkErrors(outcome, chunk)
        }
        checkIncrementalStreamComplete(
            request, state,
            sawChunk = chunks.isNotEmpty(),
            lastHasNext = chunks.lastOrNull()?.hasNext ?: false,
        )
        return mergedResponse(chunks, outcomes)
    }

    /**
     * Incremental integrity (loop8): a stream that ends while the last
     * chunk still says `hasNext`, with pending fragments never
     * completed, or with no chunks at all delivered truncated data —
     * succeeding would render partial data as complete. Chunks already
     * published stay published (subscribers saw partial data, as with
     * THROW error policy); the execution itself fails.
     */
    private fun checkIncrementalStreamComplete(
        request: ConcreteRequest,
        state: IncrementalState,
        sawChunk: Boolean,
        lastHasNext: Boolean,
    ) {
        if (!sawChunk) {
            throw IllegalStateException(
                "Incremental stream for '${request.params.name}' ended " +
                    "without delivering any chunk",
            )
        }
        if (lastHasNext) {
            throw IllegalStateException(
                "Incremental stream for '${request.params.name}' ended " +
                    "while hasNext was still true: deferred/streamed " +
                    "data is truncated",
            )
        }
        if (state.pendingByID.isNotEmpty()) {
            throw IllegalStateException(
                "Incremental stream for '${request.params.name}' ended " +
                    "with pending fragment(s) never completed: " +
                    state.pendingByID.keys.joinToString(", "),
            )
        }
    }

    /** Single (non-streamed) terminal response must not promise more chunks. */
    private fun checkSingleResponseComplete(request: ConcreteRequest, response: GraphQLResponse) {
        if (response.hasNext) {
            throw IllegalStateException(
                "Response for '${request.params.name}' has hasNext=true " +
                    "but was delivered as a single non-streamed response: " +
                    "deferred/streamed data is truncated",
            )
        }
    }

    /**
     * The response [execute] returns for incremental delivery: a
     * single plain chunk passes through untouched; otherwise `data`
     * is the deep merge of every chunk's data with incremental
     * `data` merged at its effective path and `items` appended at
     * theirs, `errors`/`incremental`/`pending`/`completed` are the
     * concatenation across chunks, and `hasNext` is false.
     */
    private fun mergedResponse(
        chunks: List<GraphQLResponse>,
        outcomes: List<ChunkOutcome>,
    ): GraphQLResponse {
        val only = chunks.singleOrNull()
        if (only != null && only.incremental.isNullOrEmpty() &&
            only.pending.isNullOrEmpty() && only.completed.isNullOrEmpty()
        ) {
            return only
        }
        var mergedData: MutableMap<String, Any?>? = null
        fun ensureData(): MutableMap<String, Any?> =
            mergedData ?: mutableMapOf<String, Any?>().also { mergedData = it }
        for ((chunk, outcome) in chunks.zip(outcomes)) {
            chunk.data?.let { deepMergeData(ensureData(), it) }
            for ((payload, path) in outcome.effectiveIncremental) {
                payload.data?.let { data ->
                    deepMergeData(navigateDataPath(ensureData(), path), data)
                }
                payload.itemValues?.let { items ->
                    appendDataItems(ensureData(), path, items)
                }
            }
        }
        val errors = outcomes.flatMap { it.errors }
        return GraphQLResponse(
            data = mergedData,
            errors = errors.ifEmpty { null },
            incremental = chunks.flatMap { it.incremental.orEmpty() }.ifEmpty { null },
            hasNext = false,
            extensions = chunks.lastOrNull { it.extensions != null }?.extensions,
            httpStatus = chunks.firstOrNull()?.httpStatus,
            httpHeaders = chunks.firstOrNull()?.httpHeaders ?: emptyMap(),
            pending = chunks.flatMap { it.pending.orEmpty() }.ifEmpty { null },
            completed = chunks.flatMap { it.completed.orEmpty() }.ifEmpty { null },
        )
    }

    private fun deepMergeData(target: MutableMap<String, Any?>, source: Map<String, Any?>) {
        for ((key, value) in source) {
            val existing = target[key]
            if (existing is MutableMap<*, *> && value is Map<*, *>) {
                @Suppress("UNCHECKED_CAST")
                deepMergeData(
                    existing as MutableMap<String, Any?>,
                    @Suppress("UNCHECKED_CAST") (value as Map<String, Any?>),
                )
            } else {
                target[key] = mutableDataCopy(value)
            }
        }
    }

    private fun mutableDataCopy(value: Any?): Any? = when (value) {
        is Map<*, *> -> value.entries.associateTo(mutableMapOf<String, Any?>()) {
            it.key.toString() to mutableDataCopy(it.value)
        }
        is List<*> -> value.mapTo(mutableListOf()) { mutableDataCopy(it) }
        else -> value
    }

    /** Map at [path] inside merged data, creating containers as needed. */
    private fun navigateDataPath(
        root: MutableMap<String, Any?>,
        path: List<Any>,
    ): MutableMap<String, Any?> {
        var current: Any = root
        for ((position, segment) in path.withIndex()) {
            current = when (segment) {
                is String -> {
                    @Suppress("UNCHECKED_CAST")
                    val map = current as? MutableMap<String, Any?> ?: return root
                    val next = map[segment]
                    when {
                        next is MutableMap<*, *> -> next
                        // Keep an existing list when the next segment
                        // indexes into it; replacing it with a map
                        // destroyed the merged list (loop8).
                        next is MutableList<*> &&
                            path.getOrNull(position + 1) is Number -> next
                        else -> mutableMapOf<String, Any?>().also { map[segment] = it }
                    }
                }
                is Number -> {
                    val list = current as? MutableList<*> ?: return root
                    @Suppress("UNCHECKED_CAST")
                    val mutable = list as MutableList<Any?>
                    // A hostile/buggy path index (e.g. 1e9) must not
                    // allocate a giant null-padded list (loop8).
                    val index = segment.toInt()
                    if (index < 0 || index > MAX_INCREMENTAL_PATH_INDEX) return root
                    while (mutable.size <= index) mutable.add(null)
                    val next = mutable[index]
                    if (next is MutableMap<*, *>) {
                        next
                    } else {
                        mutableMapOf<String, Any?>().also { mutable[index] = it }
                    }
                }
                else -> return root
            }
        }
        @Suppress("UNCHECKED_CAST")
        return current as? MutableMap<String, Any?> ?: root
    }

    private fun appendDataItems(
        root: MutableMap<String, Any?>,
        path: List<Any>,
        items: List<Any?>,
    ) {
        val field = path.lastOrNull() as? String ?: return
        val parent = navigateDataPath(root, path.dropLast(1))
        val existing = parent[field] as? MutableList<*>
        @Suppress("UNCHECKED_CAST")
        val list = (existing as? MutableList<Any?>)
            ?: mutableListOf<Any?>().also { parent[field] = it }
        for (item in items) {
            list.add(mutableDataCopy(item))
        }
    }

    /**
     * Executes a mutation. The optimistic layer (from [optimisticResponse]
     * and/or [optimisticUpdater], applied in that order) is replaced
     * atomically by the server payload: subscribers transition directly from
     * optimistic to server values with no intermediate revert. On network
     * failure, GraphQL errors without data, or cancellation, the optimistic
     * layer is rolled back. A throwing [optimisticUpdater] prevents the
     * mutation from being sent and does not poison the store; a throwing
     * server [updater] publishes nothing and rolls back the optimistic layer.
     * Concurrent mutations each own an independent optimistic layer; layers
     * apply in start order and are removed independently on completion, so
     * out-of-order completion leaves still-in-flight layers visible on top of
     * the newest base data.
     */
    public suspend fun executeMutation(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
        optimisticResponse: Map<String, Any?>? = null,
        optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
    ): GraphQLResponse {
        // Mutation payloads (optimistic and server) normalize under a fresh
        // client:local root, mirroring relay-runtime; the query root
        // (client:root) is not polluted with mutation fields.
        val mutationRootID = generateUniqueClientID()
        val optimisticUpdate = if (optimisticResponse != null || optimisticUpdater != null) {
            OptimisticUpdate { proxy ->
                if (optimisticResponse != null) {
                    val normalizer = RelayResponseNormalizer(proxy.source, store.scalarCodecs)
                    val result = normalizer.normalize(
                        request.operation, variables, optimisticResponse, rootID = mutationRootID,
                    )
                    applyHandlers(proxy, result.handlePayloads)
                }
                optimisticUpdater?.invoke(proxy)
            }
        } else {
            null
        }
        val optimisticDisposable = optimisticUpdate?.let { store.applyOptimisticUpdate(it) }
        if (optimisticDisposable != null) {
            logSafely(RelayLogEvent.OptimisticApply(request.params.name))
        }
        var optimisticSettled = false
        // In-flight protection: retain under the mutation root for the
        // duration (optimistic GC deferral also applies when present).
        val mutationOperation = OperationDescriptor(
            request, variables,
            root = io.github.palindrom615.relay.runtime.store.SingularReaderSelector(
                mutationRootID, request.fragment, variables,
            ),
        )
        val inFlightRetain = store.retain(mutationOperation)
        val completeTracking = trackPending(mutationOperation)

        return try {
            val response = network.executeRequest(request, variables)
            prepareResponse(response)
            when {
                response.hasData -> {
                    val delta = normalizeToDelta(request, variables, response, updater, rootID = mutationRootID)
                    if (optimisticUpdate != null) {
                        store.publishReplacingOptimistic(optimisticUpdate, delta)
                    } else {
                        store.publish(delta)
                    }
                }
                updater != null -> {
                    if (optimisticUpdate != null) {
                        store.commitUpdateReplacingOptimistic(optimisticUpdate) { proxy ->
                            updater(proxy, null)
                        }
                    } else {
                        store.commitUpdate { proxy -> updater(proxy, null) }
                    }
                }
                else -> {
                    optimisticDisposable?.dispose()
                    if (optimisticDisposable != null && !optimisticSettled) {
                        logSafely(RelayLogEvent.OptimisticRevert(request.params.name))
                    }
                }
            }
            // Incremental entries in the mutation response merge under
            // the mutation root (loop5 L5-6); data was published above.
            val outcome = applyChunk(
                request, variables, response, mutationRootID, IncrementalState(),
                publishData = false,
                storeTopLevelFieldErrors = !response.hasData,
            )
            optimisticSettled = true
            throwIfChunkErrors(outcome, response)
            checkSingleResponseComplete(request, response)
            mergedResponse(listOf(response), listOf(outcome))
        } catch (t: Throwable) {
            optimisticDisposable?.dispose()
            if (optimisticDisposable != null && !optimisticSettled) {
                logSafely(RelayLogEvent.OptimisticRevert(request.params.name))
            }
            throw t
        } finally {
            completeTracking()
            inFlightRetain.dispose()
        }
    }

    public fun executeSubscription(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
    ): Flow<GraphQLResponse> = flow {
        val operation = OperationDescriptor(request, variables)
        val inFlightRetain = store.retain(operation)
        val completeTracking = trackPending(operation)
        try {
        val state = IncrementalState()
        network.subscribeRequest(request, variables).collect { response ->
            // Each subscription payload gets a fresh client:local root,
            // mirroring relay-runtime's requestSubscription; incremental
            // entries in the payload merge under the same root.
            val outcome = applyChunk(
                request, variables, response,
                rootID = generateUniqueClientID(), state = state, updater = updater,
            )
            emit(response)
            throwIfChunkErrors(outcome, response)
        }
        } finally {
            completeTracking()
            inFlightRetain.dispose()
        }
    }

    /**
     * Live-query stream (`@live` equivalent, parity item 17): subscribes
     * with the query's own parameters and publishes each pushed payload
     * under the query root ([ROOT_ID]), unlike [executeSubscription] whose
     * payloads normalize under fresh `client:local:<n>` roots. GraphQL
     * `errors` follow [graphQLErrorPolicy] (DELIVER by default).
     */
    public fun executeLiveQuery(
        request: ConcreteRequest,
        variables: Map<String, Any?> = emptyMap(),
    ): Flow<GraphQLResponse> = flow {
        val operation = OperationDescriptor(request, variables)
        val inFlightRetain = store.retain(operation)
        val completeTracking = trackPending(operation)
        try {
        val state = IncrementalState()
        network.subscribeRequest(request, variables).collect { response ->
            val outcome = applyChunk(request, variables, response, ROOT_ID, state)
            emit(response)
            throwIfChunkErrors(outcome, response)
        }
        } finally {
            completeTracking()
            inFlightRetain.dispose()
        }
    }

    /**
     * Surfaces GraphQL `errors` after any partial data has been published.
     * See [GraphQLResponseException] for the full policy.
     */
    private fun throwIfErrors(response: GraphQLResponse) {
        prepareResponse(response)
        val errors = response.errors
        if (!errors.isNullOrEmpty() &&
            (graphQLErrorPolicy == GraphQLErrorPolicy.THROW || !response.hasData)
        ) {
            throw GraphQLResponseException(errors, response.data)
        }
    }

    public fun commitUpdate(updater: (RecordSourceProxy) -> Unit) {
        store.commitUpdate(updater)
    }

    /** Versioned JSON snapshot of the store for hydration; see [RelayStore.exportSnapshot]. */
    public fun exportStoreSnapshot(): String = store.exportSnapshot()

    /** Hydrates the store from a snapshot; see [RelayStore.importSnapshot]. */
    public fun importStoreSnapshot(snapshotJson: String) {
        store.importSnapshot(snapshotJson)
    }

    private fun publishResponse(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
        response: GraphQLResponse,
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
        rootID: DataID = ROOT_ID,
    ) {
        store.publish(normalizeToDelta(request, variables, response, updater, rootID = rootID))
    }

    /**
     * Normalizes a server payload against the BASE source (without the
     * optimistic layer) and returns the delta to merge. Handlers and the
     * updater run against this overlay, so they never observe optimistic
     * values as if they were server state.
     *
     * Loop4 L4-2: raw-text responses ([GraphQLResponse.rawJson] from the
     * built-in HTTP/multipart/batch/graphql-ws paths) stream through
     * [StreamingJsonNormalizer] by default ([useStreamingJsonNormalization]),
     * priming the response envelope from the normalization result so
     * error policy / incremental handling never rescans the text. With
     * the flag off they take the pre-L4-2 kotlinx tree path. Already
     * decoded payloads keep their paths: JsonElement directly (parity
     * item 25), Map as-is. The Map form of a raw/tree payload materializes
     * only when an updater actually receives it. The overlay layers over
     * the live base source under the store lock instead of a deep-copied
     * snapshot — only touched records are copied.
     */
    private fun normalizeToDelta(
        request: ConcreteRequest,
        variables: Map<String, Any?>,
        response: GraphQLResponse,
        updater: ((RecordSourceProxy, Map<String, Any?>?) -> Unit)? = null,
        rootID: DataID = ROOT_ID,
    ): RecordSource = store.withBaseOverlay { overlay ->
        val rawJson = response.rawJson
        val (handlePayloads, fieldErrors) = when {
            rawJson != null && useStreamingJsonNormalization -> {
                val result = StreamingJsonNormalizer(overlay, store.scalarCodecs)
                    .normalizeResponseJson(
                        request.operation, variables, rawJson, rootID = rootID,
                    )
                response.primeRawEnvelope(
                    RawResponseEnvelope(
                        errors = result.errors,
                        incremental = result.incremental,
                        hasNext = result.hasNext,
                        extensions = result.extensions,
                        hasData = result.hasData,
                        pending = result.pending,
                        completed = result.completed,
                    ),
                )
                result.handlePayloads to result.errors.orEmpty()
            }
            rawJson != null -> {
                // Tree fallback: identical records/handlers, pre-L4-2
                // decoder behavior (duplicate keys last-wins, etc.).
                // prepareResponse already tree-decoded + primed the
                // response (envelope and data) before any hasData /
                // errors / data read; prime again here defensively so
                // direct publish paths stay consistent, then normalize
                // from the primed tree element. The updater below reads
                // response.data from that same tree.
                response.primeRawTreeFromText()
                val normalizer = RelayResponseNormalizer(overlay, store.scalarCodecs)
                val result = response.treeDataJson?.let {
                    normalizer.normalize(request.operation, variables, it, rootID = rootID)
                } ?: normalizer.normalize(
                    request.operation, variables, response.data.orEmpty(), rootID = rootID,
                )
                result.handlePayloads to response.errors.orEmpty()
            }
            response.dataJson != null -> {
                val result = RelayResponseNormalizer(overlay, store.scalarCodecs)
                    .normalize(
                        request.operation, variables, response.dataJson!!, rootID = rootID,
                    )
                result.handlePayloads to response.errors.orEmpty()
            }
            else -> {
                val result = RelayResponseNormalizer(overlay, store.scalarCodecs)
                    .normalize(
                        request.operation, variables, response.data.orEmpty(), rootID = rootID,
                    )
                result.handlePayloads to response.errors.orEmpty()
            }
        }
        // Field errors are stored on the owning record as __errors before
        // handlers/updaters run, mirroring relay-runtime normalization.
        applyFieldErrors(overlay, rootID, fieldErrors, request, variables)
        val proxy = RecordSourceProxy(overlay, invalidateStore = { store.invalidateStore() })
        applyHandlers(proxy, handlePayloads)
        if (updater != null) {
            updater(proxy, response.data)
        }
        overlay.toDeltaRecordSource()
    }

    /**
     * Stores GraphQL field errors on their owning records as
     * `__errors: { <field>: [{message: ...}] }`, mirroring relay-runtime.
     * Errors without a path, or whose path cannot be resolved to a record
     * (e.g. the field's parent is null), are not stored; they still surface
     * through [GraphQLResponseException] per the error policy.
     */
    private fun applyFieldErrors(
        source: RecordSource,
        rootID: DataID,
        errors: List<GraphQLError>,
        request: ConcreteRequest? = null,
        variables: Map<String, Any?> = emptyMap(),
    ) {
        // AST-aware owner/storage-key resolution (loop5 L5-6): error
        // paths carry response keys, so aliased/argument fields only
        // resolve through the operation selections.
        val merger = request?.let {
            IncrementalMerger(source, store.scalarCodecs, it.operation, variables)
        }
        for (error in errors) {
            val path = error.path?.takeIf { it.isNotEmpty() } ?: continue
            val field = path.last() as? String ?: continue
            val (ownerID, storageKey) = merger?.fieldErrorTarget(rootID, path)
                ?: run {
                    val owner = resolveOwnerRecordId(source, rootID, path.dropLast(1))
                        ?: return@run null
                    val record = source.get(owner) ?: return@run null
                    val key = record.fields.keys.firstOrNull { k ->
                        k == field || k.startsWith("$field(")
                    } ?: return@run null
                    owner to key
                }
                ?: continue
            val record = source.getForWrite(ownerID) ?: continue
            // relay-runtime only stores field errors when the field value is
            // null; an error accompanying non-null partial data is surfaced
            // but not written to __errors. The __errors key is the storage key.
            val fieldEntry = record.fields.entries.firstOrNull { (key, _) ->
                key == storageKey
            } ?: continue
            val fieldIsNull = when (val value = fieldEntry.value) {
                is io.github.palindrom615.relay.runtime.store.RecordValue.ScalarValue -> value.value == null
                is io.github.palindrom615.relay.runtime.store.RecordValue.LinkedRecordRef -> value.dataId == null
                is io.github.palindrom615.relay.runtime.store.RecordValue.LinkedRecordListRef -> false
                is io.github.palindrom615.relay.runtime.store.RecordValue.WeakLinkedRecordRef -> value.dataId == null
                is io.github.palindrom615.relay.runtime.store.RecordValue.WeakLinkedRecordListRef -> false
            }
            if (!fieldIsNull) continue
            val errorsKey = fieldEntry.key
            val existing = (record.getScalar("__errors") as? Map<*, *>)
                ?.entries
                ?.associate { (k, v) ->
                    k.toString() to ((v as? List<*>)?.filterIsInstance<Map<*, *>>()
                        ?.map { it.entries.associate { (ek, ev) -> ek.toString() to ev } }
                        ?: emptyList())
                }
                ?.toMutableMap()
                ?: mutableMapOf()
            val fieldErrors = existing[errorsKey]?.toMutableList() ?: mutableListOf()
            // The same error can be applied more than once (chunk
            // re-delivery, top-level + incremental copies); storing it
            // repeatedly accumulated duplicates in __errors (loop8).
            if (fieldErrors.none { it["message"] == error.message }) {
                fieldErrors.add(mapOf("message" to error.message))
            }
            existing[errorsKey] = fieldErrors
            record.setScalar("__errors", existing)
        }
    }

    private fun resolveOwnerRecordId(source: RecordSource, rootID: DataID, path: List<Any>): DataID? {
        var currentID = rootID
        var currentList: List<DataID?>? = null
        for (segment in path) {
            when (segment) {
                is Number -> {
                    val list = currentList ?: return null
                    currentID = list.getOrNull(segment.toInt()) ?: return null
                    currentList = null
                }
                is String -> {
                    val record = source.get(currentID) ?: return null
                    val value = record.fields.entries.firstOrNull { (key, _) ->
                        key == segment || key.startsWith("$segment(")
                    }?.value ?: return null
                    when (value) {
                        is io.github.palindrom615.relay.runtime.store.RecordValue.LinkedRecordRef -> {
                            currentID = value.dataId ?: return null
                            currentList = null
                        }
                        is io.github.palindrom615.relay.runtime.store.RecordValue.LinkedRecordListRef ->
                            currentList = value.dataIds
                        is io.github.palindrom615.relay.runtime.store.RecordValue.WeakLinkedRecordRef -> {
                            currentID = value.dataId ?: return null
                            currentList = null
                        }
                        is io.github.palindrom615.relay.runtime.store.RecordValue.WeakLinkedRecordListRef ->
                            currentList = value.dataIds
                        is io.github.palindrom615.relay.runtime.store.RecordValue.ScalarValue -> return null
                    }
                }
                else -> return null
            }
        }
        return if (currentList == null) currentID else null
    }

    private fun applyHandlers(
        proxy: RecordSourceProxy,
        payloads: List<io.github.palindrom615.relay.runtime.store.HandleFieldPayload>,
    ) {
        for (payload in payloads) {
            val handler = handlerProvider.getHandler(payload.handle)
                ?: throw IllegalStateException(
                    "No handler registered for handle '${payload.handle}' " +
                        "(field '${payload.fieldKey}' on record " +
                        "'${payload.dataID}'): the declarative update " +
                        "would be silently dropped. Register it via a " +
                        "custom HandlerProvider, or use " +
                        "RelayEnvironment.defaultHandlerProvider() extended " +
                        "with your handlers.",
                )
            handler.update(proxy, payload)
        }
    }

    public companion object {
        /** Cap on client-edge waterfall fetches per [fetchMissingClientEdges] call. */
        public const val MAX_CLIENT_EDGE_FETCHES: Int = 100

        /** Largest list index accepted in an incremental merge path. */
        internal const val MAX_INCREMENTAL_PATH_INDEX: Int = 1_000_000

        public fun defaultHandlerProvider(): HandlerProvider = HandlerProvider { name ->
            when (name) {
                ConnectionHandler.HANDLE_NAME -> ConnectionHandler
                DeleteRecordHandler.HANDLE_NAME -> DeleteRecordHandler
                AppendEdgeHandler.HANDLE_NAME -> AppendEdgeHandler
                PrependEdgeHandler.HANDLE_NAME -> PrependEdgeHandler
                AppendNodeHandler.HANDLE_NAME -> AppendNodeHandler
                PrependNodeHandler.HANDLE_NAME -> PrependNodeHandler
                DeleteEdgeHandler.HANDLE_NAME -> DeleteEdgeHandler
                else -> null
            }
        }
    }
}
