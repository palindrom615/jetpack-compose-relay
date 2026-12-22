package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRetryPolicy
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.PersistedQueryManifest
import io.github.palindrom615.relay.runtime.network.PersistedQueryMode
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.network.SubscribeFunction
import io.github.palindrom615.relay.runtime.store.HandlerProvider
import io.github.palindrom615.relay.runtime.store.MissingFieldHandler
import io.github.palindrom615.relay.runtime.store.NodeMissingFieldHandler
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RelayStore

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
 * - [MissingRequiredField]: an `@required(action: LOG)` field was null
 *   at read time (loop6 L6-5); the parent object read as null. This is
 *   the equivalent of relay-runtime's `relayFieldLogger` event
 *   `{kind: "missing_required_field.log", fieldPath, owner}` — wire it
 *   through the same [RelayLogger] as every other event. Unlike
 *   relay-runtime's dev build, a missing logger does not throw a
 *   configuration error; the parent still reads as null, silently.
 *
 * A throwing logger never breaks execution: log calls are guarded.
 */
public sealed interface RelayLogEvent {
    public data class QueryFetch(val operationName: String, val variables: Map<String, Any?>) : RelayLogEvent
    public data class StorePublish(val recordCount: Int) : RelayLogEvent
    public data class OptimisticApply(val operationName: String) : RelayLogEvent
    public data class OptimisticRevert(val operationName: String) : RelayLogEvent
    public data class GcCompleted(val remainingRecords: Int) : RelayLogEvent

    /** `@required(action: LOG)` null field; [fieldPath] is response-key path from the fragment root. */
    public data class MissingRequiredField(val fieldPath: String, val owner: String) : RelayLogEvent

    /**
     * A store-internal callback failed and was isolated so it could not
     * break publishing or other subscribers (loop8): a subscriber
     * re-read/callback throwing during notification, or a GC scheduler
     * throwing when handed a task. [context] names the failing stage
     * (`"subscriber-read"`, `"subscriber-callback"`, `"gc-schedule"`).
     * The store state change itself was still applied; without a logger
     * these failures are swallowed after isolation.
     */
    public data class StoreError(val error: Throwable, val context: String) : RelayLogEvent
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
    /**
     * GraphQL `errors` delivery policy (default
     * [GraphQLErrorPolicy.DELIVER] since loop6 L6-10, matching
     * relay-runtime JS; set [GraphQLErrorPolicy.THROW] for the
     * pre-0.2.0 throw-on-partial-errors behavior); see
     * [RelayEnvironment.graphQLErrorPolicy].
     */
    public var graphQLErrorPolicy: GraphQLErrorPolicy = GraphQLErrorPolicy.DELIVER

    /** Enables the query response cache with the given LRU [size] and [ttlMs]. */
    public fun queryResponseCache(size: Int = 100, ttlMs: Long = 60_000L) {
        queryResponseCache = QueryResponseCache(size = size, ttlMs = ttlMs)
    }

    public fun network(network: Network) {
        this.network = network
    }

    /**
     * HTTP network with the full [HttpGraphQLNetwork.create] option set
     * (loop5 L5-4): per-request [headerProvider] (dynamic auth, one
     * single-flight 401 refresh retry via [authRefresh]),
     * [persistedQueryMode] (incl. APQ), [getForQueries],
     * opt-in batching ([batchWindowMs]/[maxBatchSize]), opt-in 429/5xx
     * [retryPolicy], and [incrementalMultipart] for `@defer`/`@stream`
     * delivery.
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
        authRefresh: (suspend () -> Unit)? = null,
        retryPolicy: HttpRetryPolicy? = null,
        persistedQueryManifest: PersistedQueryManifest? = null,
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
            authRefresh = authRefresh,
            retryPolicy = retryPolicy,
            persistedQueryManifest = persistedQueryManifest,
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
            graphQLErrorPolicy = graphQLErrorPolicy,
            useStreamingJsonNormalization = useStreamingJsonNormalization,
        )
    }
}

/**
 * Idiomatic Kotlin DSL builder for constructing a [RelayEnvironment].
 */
public fun relayEnvironment(block: RelayEnvironmentBuilder.() -> Unit): RelayEnvironment =
    RelayEnvironmentBuilder().apply(block).build()
