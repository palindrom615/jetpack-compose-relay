package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.network.HttpGraphQLNetwork
import io.relaykotlin.runtime.network.HttpTransport
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.network.PersistedQueryMode
import io.relaykotlin.runtime.network.QueryResponseCache
import io.relaykotlin.runtime.network.SubscribeFunction
import io.relaykotlin.runtime.store.HandlerProvider
import io.relaykotlin.runtime.store.MissingFieldHandler
import io.relaykotlin.runtime.store.NodeMissingFieldHandler
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RelayStore

/**
 * Logger events (parity item 21: all five kinds are actually emitted).
 *
 * - [QueryFetch]: a query network fetch starts (once per deduplicated
 *   fetch; cache hits and store-only reads do not log, mutations and
 *   subscriptions do not log this event).
 * - [StorePublish]: a publish/commit batch changed [StorePublish.recordCount]
 *   records (including mutation server payloads replacing optimistic layers;
 *   no event for a no-change batch).
 * - [OptimisticApply]: a mutation's optimistic layer was applied.
 * - [OptimisticRevert]: that layer was rolled back (network failure,
 *   GraphQL errors without data, cancellation, or a data-less completion
 *   with no updater). Successful replacement by the server payload is not
 *   a revert.
 * - [GcCompleted]: a GC mark-and-sweep actually ran (not when deferred by
 *   optimistic updates/holds), with the remaining record count.
 *
 * A throwing logger never breaks execution: log calls are guarded.
 */
public sealed interface RelayLogEvent {
    public data class QueryFetch(val operationName: String, val variables: Map<String, Any?>) : RelayLogEvent
    public data class StorePublish(val recordCount: Int) : RelayLogEvent
    public data class OptimisticApply(val operationName: String) : RelayLogEvent
    public data class OptimisticRevert(val operationName: String) : RelayLogEvent
    public data class GcCompleted(val remainingRecords: Int) : RelayLogEvent
}

public fun interface RelayLogger {
    public fun log(event: RelayLogEvent)
}

public class RelayEnvironmentBuilder {
    private var network: Network? = null
    private var subscribeFn: SubscribeFunction? = null
    public var initialSource: RecordSource = RecordSource()
    public var gcReleaseBufferSize: Int = 10
    public var missingFieldHandlers: List<MissingFieldHandler> = listOf(NodeMissingFieldHandler)
    public var handlerProvider: HandlerProvider = RelayEnvironment.defaultHandlerProvider()
    public var logger: RelayLogger? = null
    /** Opt-in query response cache; see [RelayEnvironment.queryResponseCache]. */
    public var queryResponseCache: QueryResponseCache? = null
    /**
     * Streaming JSON normalization for raw-text responses (default true);
     * see [RelayEnvironment.useStreamingJsonNormalization].
     */
    public var useStreamingJsonNormalization: Boolean = true

    /** Enables the query response cache with the given LRU [size] and [ttlMs]. */
    public fun queryResponseCache(size: Int = 100, ttlMs: Long = 60_000L) {
        queryResponseCache = QueryResponseCache(size = size, ttlMs = ttlMs)
    }

    public fun network(network: Network) {
        this.network = network
    }

    /**
     * HTTP network with the full [HttpGraphQLNetwork.create] option set
     * (loop5 L5-4): per-request [headerProvider] (dynamic auth, one 401
     * retry), [persistedQueryMode] (incl. APQ), [getForQueries],
     * opt-in batching ([batchWindowMs]/[maxBatchSize]), and
     * [incrementalMultipart] for `@defer`/`@stream` delivery.
     *
     * Unlike [HttpGraphQLNetwork.create] (where it is opt-in),
     * [incrementalMultipart] defaults to true here — the builder is the
     * convenience path, and the previous wiring silently dropped the
     * stream function, so `executeIncremental` degraded to a single
     * fetch. The stream request still accepts plain JSON, so servers
     * without multipart support answer normally; pass false to opt out.
     * A [subscriptions] function configured before or after this call
     * is preserved either way.
     */
    public fun http(
        url: String,
        headers: Map<String, String> = emptyMap(),
        transport: HttpTransport,
        headerProvider: (suspend () -> Map<String, String>)? = null,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        getForQueries: Boolean = false,
        batchWindowMs: Long = 0,
        maxBatchSize: Int = 10,
        incrementalMultipart: Boolean = true,
    ) {
        val httpNet = HttpGraphQLNetwork.create(
            url = url,
            headers = headers,
            transport = transport,
            headerProvider = headerProvider,
            persistedQueryMode = persistedQueryMode,
            getForQueries = getForQueries,
            batchWindowMs = batchWindowMs,
            maxBatchSize = maxBatchSize,
            incrementalMultipart = incrementalMultipart,
        )
        this.network = httpNet.withSubscribeFunction(subscribeFn)
    }

    public fun subscriptions(subscribeFn: SubscribeFunction) {
        this.subscribeFn = subscribeFn
        val existing = this.network
        if (existing != null) {
            // Preserve fetch + stream functions (loop5 L5-4): rebuilding
            // from existing::execute dropped streamFetchFn.
            this.network = existing.withSubscribeFunction(subscribeFn)
        }
    }

    public fun build(): RelayEnvironment {
        val net = network ?: error("RelayEnvironment requires a network(...) or http(...) configuration.")
        val store = RelayStore(
            initialSource = initialSource,
            missingFieldHandlers = missingFieldHandlers,
            gcReleaseBufferSize = gcReleaseBufferSize,
        )
        return RelayEnvironment(
            network = net,
            store = store,
            handlerProvider = handlerProvider,
            logger = logger,
            queryResponseCache = queryResponseCache,
            useStreamingJsonNormalization = useStreamingJsonNormalization,
        )
    }
}

/**
 * Idiomatic Kotlin DSL builder for constructing a [RelayEnvironment].
 */
public fun relayEnvironment(block: RelayEnvironmentBuilder.() -> Unit): RelayEnvironment =
    RelayEnvironmentBuilder().apply(block).build()
