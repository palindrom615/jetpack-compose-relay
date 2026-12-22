package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * `@live` / `@client_polling` support and entrypoint preloading
 * (parity item 17, loop5 L5-3).
 *
 * Document directives work when declared in the schema fed to the
 * official relay-compiler 21.0.1 (see
 * `docs/live-polling-and-entrypoints.md` for the exact lowering:
 * `@client_polling(interval:)` becomes `params.metadata.live.
 * polling_interval`; `@live` alone emits no metadata and is recovered
 * from the operation text by the compiler-adapter). The resulting
 * [io.github.palindrom615.relay.runtime.query.RequestMetadata.live] auto-starts via
 * [startMetadataDirectedQuery] from `useLazyLoadQuery` and [loadQuery].
 * Without the directives in the schema the compiler rejects them as
 * "Unknown directive" (`@live_query` was removed in v21), so the
 * runtime APIs below remain available with the same semantics:
 *
 * - [startPollingQuery]: `@client_polling(interval)` — initial fetch
 *   honoring the fetch policy, then refetch on an interval while active.
 * - [startLiveQuery]: `@live` — initial fetch, then server-pushed updates
 *   over the subscription transport, published under the query root.
 * - [RelayEntryPoint] / [preloadEntryPoint]: JS entrypoints bundle a root
 *   component module with `getPreloadProps` returning preloaded queries;
 *   here the bundle is the entrypoint object (query + props factory) and
 *   the preloaded handle owns the retain/dispose lifecycle. There is no
 *   code-split module loading on JVM/Android — lazy module loading stays
 *   with the app's DI/navigation layer.
 */

/** Whether an initial fetch should hit the network under [fetchPolicy]. */
private fun shouldFetchInitially(
    environment: RelayEnvironment,
    operation: OperationDescriptor,
    fetchPolicy: FetchPolicy,
): Boolean = when (fetchPolicy) {
    FetchPolicy.STORE_OR_NETWORK ->
        environment.store.check(operation) !=
            io.github.palindrom615.relay.runtime.store.Availability.AVAILABLE
    FetchPolicy.STORE_AND_NETWORK, FetchPolicy.NETWORK_ONLY -> true
    FetchPolicy.STORE_ONLY -> false
}

/**
 * Polls [query] every [intervalMs]: an initial fetch honoring
 * [fetchPolicy] (same semantics as [startLiveQuery] — e.g.
 * [FetchPolicy.STORE_ONLY] skips it when the caller owns the initial load,
 * as `usePollingQuery` does via `useLazyLoadQuery`), then a network
 * refetch one interval after the previous fetch completes, publishing
 * into the store so subscribers update reactively. A failed fetch
 * (initial or poll) reports to [onError] and polling continues.
 * Disposing stops polling; a fetch already in flight is cancelled and
 * its result is not published by this handle (the shared in-flight dedup
 * in [RelayEnvironment.execute] may still complete it for other awaiters).
 */
public fun <TData> startPollingQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    intervalMs: Long,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable {
    require(intervalMs > 0) { "Polling interval must be positive, was $intervalMs" }
    val operation = OperationDescriptor(query.request, variables)
    val retain = environment.store.retain(operation)
    val job = scope.launch {
        suspend fun fetch() {
            try {
                environment.execute(query.request, variables)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                onError?.invoke(t)
            }
        }
        if (shouldFetchInitially(environment, operation, fetchPolicy)) fetch()
        while (true) {
            delay(intervalMs)
            fetch()
        }
    }
    return Disposable {
        job.cancel()
        retain.dispose()
    }
}

/**
 * Live query: fetches [query] once, then subscribes over the network's
 * subscription transport with the query's own parameters and publishes
 * each pushed payload under the query root (see
 * [RelayEnvironment.executeLiveQuery]). The server must support live
 * queries on its subscription endpoint; payloads are full query results,
 * not subscription fields. Errors (initial fetch or stream) report to
 * [onError] and terminate the live query. Disposing cancels the stream
 * and releases the retain.
 */
public fun <TData> startLiveQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable {
    val operation = OperationDescriptor(query.request, variables)
    val retain = environment.store.retain(operation)
    val job = scope.launch {
        try {
            if (shouldFetchInitially(environment, operation, fetchPolicy)) {
                environment.execute(query.request, variables)
            }
            environment.executeLiveQuery(query.request, variables).collect { }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            onError?.invoke(t)
        }
    }
    return Disposable {
        job.cancel()
        retain.dispose()
    }
}

/** Props returned by [RelayEntryPoint.getPreloadProps]: preloaded queries + extra props. */
public class EntryPointPreloadProps(
    public val queries: Map<String, PreloadedQuery<*>>,
    public val props: Map<String, Any?> = emptyMap(),
)

/**
 * Entrypoint bundle: [getPreloadProps] starts the entrypoint's queries
 * (via [loadQuery]) for the given entrypoint [TProps] (e.g. route params).
 * This is the module-ish bundle equivalent of a JS entrypoint's
 * `{root, getPreloadProps}`; the root composable itself is supplied by the
 * app at the call site (`EntryPointContainer` in relay-compose).
 *
 * [rootResource] is the `JSResource` counterpart for the root: when set,
 * [preloadEntryPoint] starts loading it in parallel with the queries, and
 * the caller awaits the same coalesced load via
 * `PreloadedEntryPoint.rootResource?.load()` (or renders from
 * [LazyEntryPointResource.getIfLoaded]). It is declared before
 * [getPreloadProps] so the trailing-lambda form
 * `RelayEntryPoint<Props> { env, scope, props -> ... }` keeps working.
 */
public class RelayEntryPoint<TProps>(
    public val rootResource: LazyEntryPointResource<*>? = null,
    public val getPreloadProps: (
        environment: RelayEnvironment,
        scope: CoroutineScope,
        props: TProps,
    ) -> EntryPointPreloadProps,
)

/**
 * A preloaded entrypoint: owns every query started by
 * [RelayEntryPoint.getPreloadProps]. Each query retains its operation;
 * [dispose] disposes all of them (cancelling in-flight fetches, releasing
 * retains) and is idempotent. [dispose] does not cancel [rootResource]'s
 * load: it is a shared, coalesced load whose cached result stays valid
 * for the next preload of the same entrypoint.
 */
public class PreloadedEntryPoint<TProps>(
    public val props: TProps,
    public val queries: Map<String, PreloadedQuery<*>>,
    public val extraProps: Map<String, Any?> = emptyMap(),
    public val rootResource: LazyEntryPointResource<*>? = null,
) : Disposable {
    public var isDisposed: Boolean = false
        private set

    @Suppress("UNCHECKED_CAST")
    public fun <TData> query(name: String): PreloadedQuery<TData> =
        queries[name] as? PreloadedQuery<TData>
            ?: error("Entrypoint has no preloaded query named '$name' (have: ${queries.keys})")

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        queries.values.forEach { it.dispose() }
    }
}

/**
 * Starts preloading [entryPoint] for [props]; see [RelayEntryPoint]. If
 * the entrypoint has a [RelayEntryPoint.rootResource], its load starts
 * first, in parallel with the queries. A root-load failure during this
 * kickoff is not thrown here: the resource stays retryable and the error
 * surfaces to whoever next awaits `rootResource.load()`.
 */
public fun <TProps> preloadEntryPoint(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    entryPoint: RelayEntryPoint<TProps>,
    props: TProps,
): PreloadedEntryPoint<TProps> {
    entryPoint.rootResource?.let { resource ->
        scope.launch {
            try {
                resource.load()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                // Surfaced (and retryable) via the next load() await.
            }
        }
    }
    val preloadProps = entryPoint.getPreloadProps(environment, scope, props)
    return PreloadedEntryPoint(
        props, preloadProps.queries, preloadProps.props, entryPoint.rootResource,
    )
}

/**
 * Directive-style query execution modifiers (loop3 L3-5).
 *
 * These Kotlin-side directive descriptors attach `@live` /
 * `@client_polling` semantics directly to a [RelayQuery] and execute it
 * uniformly via [startDirectedQuery] — for queries whose documents do
 * not carry the directives (document directives declared in the schema
 * are supported directly since loop5 L5-3 and auto-start from
 * `useLazyLoadQuery`/`loadQuery`; an explicit [startDirectedQuery] on
 * such a query replaces, not stacks with, that auto-start only when the
 * caller opts out there).
 */
public sealed interface QueryDirective {
    /** Equivalent of `@live`: initial fetch followed by subscription-transport pushes. */
    public data object Live : QueryDirective

    /** Equivalent of `@client_polling(interval)`: periodic refetch every [intervalMs] ms. */
    public data class ClientPolling(val intervalMs: Long) : QueryDirective {
        init {
            require(intervalMs > 0) { "Polling interval must be positive, was $intervalMs" }
        }
    }
}

/**
 * A [RelayQuery] paired with a client-side [QueryDirective]. Equality is
 * by [query] identity (generated queries are objects) plus [directive]
 * value, so equal directed queries can key caches/`remember` calls.
 * Re-directing with [withLive]/[withClientPolling] replaces the directive
 * (only one applies; the last one wins) rather than stacking them.
 */
public data class DirectedRelayQuery<TData>(
    val query: RelayQuery<TData>,
    val directive: QueryDirective,
) {
    /** Copy with `@live` semantics, replacing any current directive. */
    public fun withLive(): DirectedRelayQuery<TData> = copy(directive = QueryDirective.Live)

    /** Copy with `@client_polling(intervalMs)` semantics, replacing any current directive. */
    public fun withClientPolling(intervalMs: Long): DirectedRelayQuery<TData> =
        copy(directive = QueryDirective.ClientPolling(intervalMs))
}

/** Attaches `@live` semantics to this query. */
public fun <TData> RelayQuery<TData>.withLive(): DirectedRelayQuery<TData> =
    DirectedRelayQuery(this, QueryDirective.Live)

/** Attaches `@client_polling(interval)` semantics to this query. */
public fun <TData> RelayQuery<TData>.withClientPolling(intervalMs: Long): DirectedRelayQuery<TData> =
    DirectedRelayQuery(this, QueryDirective.ClientPolling(intervalMs))

/**
 * Executes a [DirectedRelayQuery] according to its [QueryDirective].
 * Both branches perform an initial fetch honoring [fetchPolicy]
 * ([startLiveQuery] / [startPollingQuery]); polling then refetches every
 * interval, live then applies subscription-transport pushes.
 */
public fun <TData> startDirectedQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    directedQuery: DirectedRelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable = when (val dir = directedQuery.directive) {
    is QueryDirective.Live -> startLiveQuery(
        environment = environment,
        scope = scope,
        query = directedQuery.query,
        variables = variables,
        fetchPolicy = fetchPolicy,
        onError = onError,
    )
    is QueryDirective.ClientPolling -> startPollingQuery(
        environment = environment,
        scope = scope,
        query = directedQuery.query,
        variables = variables,
        intervalMs = dir.intervalMs,
        fetchPolicy = fetchPolicy,
        onError = onError,
    )
}

/**
 * Starts the live/polling behavior declared by [query]'s document
 * directives (`@live` / `@client_polling(interval:)`, carried as
 * `request.params.metadata.live`; loop5 L5-3), or returns null when the
 * query carries no such metadata.
 *
 * Dispatch: a polling interval starts [startPollingQuery]; plain
 * `@live` starts [startLiveQuery]. When both directives were present
 * the compiler metadata carries only the interval, so polling wins.
 *
 * [fetchPolicy] governs only the initial fetch of the started handle
 * (default [FetchPolicy.STORE_OR_NETWORK], like [startDirectedQuery]):
 * `useLazyLoadQuery` and [loadQuery] pass [FetchPolicy.STORE_ONLY]
 * because they own the initial load themselves (no double fetch), while
 * interval polls / the live stream still run. Poll failures report to
 * [onError] and polling continues; a live-stream failure reports to
 * [onError] and terminates the stream. Disposing the returned handle
 * stops polling/streaming and releases its retain.
 */
public fun <TData> startMetadataDirectedQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable? {
    val live = query.request.params.metadata?.live ?: return null
    val intervalMs = live.pollingIntervalMs
    return if (intervalMs != null) {
        startPollingQuery(
            environment = environment,
            scope = scope,
            query = query,
            variables = variables,
            intervalMs = intervalMs,
            fetchPolicy = fetchPolicy,
            onError = onError,
        )
    } else {
        startLiveQuery(
            environment = environment,
            scope = scope,
            query = query,
            variables = variables,
            fetchPolicy = fetchPolicy,
            onError = onError,
        )
    }
}

/**
 * Lightweight KMP/JVM/Android counterpart to Relay JS's `JSResource` for
 * lazy entrypoint/screen resolution (loop3 L3-5). Caches the loaded value
 * after the first successful [load]; actual code-splitting (e.g. Play
 * Feature Delivery or DI-managed lazy modules) remains app-level.
 *
 * Concurrent [load] calls coalesce onto one in-flight load: the loader is
 * invoked once and every caller awaits the same result. The shared load
 * runs in a detached supervisor scope inheriting the first caller's
 * dispatcher (same pattern as [RelayEnvironment.execute]'s in-flight
 * dedup), so cancelling one caller only cancels its own await — the load
 * continues for the other awaiters, and even if every caller cancels it
 * still completes and caches its result. A failed load is not cached:
 * all current awaiters receive the failure and the next [load] retries
 * the loader.
 */
public class LazyEntryPointResource<T>(
    private val loader: suspend () -> T,
) {
    private val mutex = Mutex()

    @kotlin.concurrent.Volatile
    private var cached: T? = null
    @kotlin.concurrent.Volatile
    private var loaded: Boolean = false

    /** Guarded by [mutex]. */
    private var inFlight: CompletableDeferred<T>? = null

    public fun getIfLoaded(): T? = if (loaded) cached else null

    public suspend fun load(): T {
        if (loaded) {
            @Suppress("UNCHECKED_CAST")
            return cached as T
        }
        val (deferred, isLeader) = mutex.withLock {
            if (loaded) {
                @Suppress("UNCHECKED_CAST")
                return cached as T
            }
            val existing = inFlight
            if (existing != null) {
                existing to false
            } else {
                val created = CompletableDeferred<T>()
                inFlight = created
                created to true
            }
        }
        if (isLeader) {
            // Detached from the leader's job (but inheriting its
            // dispatcher/context): no single caller's cancellation can
            // kill the shared load for the other awaiters.
            val sharedScope = CoroutineScope(currentCoroutineContext() + SupervisorJob())
            sharedScope.launch {
                try {
                    val value = loader()
                    mutex.withLock {
                        cached = value
                        loaded = true
                        if (inFlight === deferred) inFlight = null
                    }
                    deferred.complete(value)
                } catch (t: Throwable) {
                    // Clear before completing so a retry from an awaiter's
                    // catch block starts a fresh load instead of joining
                    // this failed one.
                    mutex.withLock {
                        if (inFlight === deferred) inFlight = null
                    }
                    deferred.completeExceptionally(t)
                }
            }
        }
        return deferred.await()
    }
}

// --- Typed-variables overloads (loop6 L6-2) ---

/** Typed-variables [startPollingQuery]; see [RelayVariables]. */
public fun <TData, TQuery : RelayQuery<TData>> startPollingQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: TQuery,
    variables: RelayVariables<TQuery>,
    intervalMs: Long,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable = startPollingQuery(
    environment, scope, query, variables.toVariablesMap(), intervalMs, fetchPolicy, onError,
)

/** Typed-variables [startLiveQuery]; see [RelayVariables]. */
public fun <TData, TQuery : RelayQuery<TData>> startLiveQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: TQuery,
    variables: RelayVariables<TQuery>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable = startLiveQuery(
    environment, scope, query, variables.toVariablesMap(), fetchPolicy, onError,
)

// No typed startDirectedQuery overload: DirectedRelayQuery<TData>
// erases the concrete query type the variables would bind to. Use the
// typed startLiveQuery/startPollingQuery overloads, or the Map form.

/** Typed-variables [startMetadataDirectedQuery]; see [RelayVariables]. */
public fun <TData, TQuery : RelayQuery<TData>> startMetadataDirectedQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: TQuery,
    variables: RelayVariables<TQuery>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onError: ((Throwable) -> Unit)? = null,
): Disposable? = startMetadataDirectedQuery(
    environment, scope, query, variables.toVariablesMap(), fetchPolicy, onError,
)

// --- Typed entrypoints (loop6 L6-9b) ---
//
// The untyped RelayEntryPoint above mirrors JS entrypoints: queries in
// a Map<String, PreloadedQuery<*>> (retrieved with an unchecked
// query<TData>(name) cast) and extra props in a Map<String, Any?>.
// The typed variant below keeps TProps and adds TQueries / TExtraProps
// type parameters chosen by the app — typically a data class holding
// one PreloadedQuery<TData> field per query (started with the typed
// loadQuery overload) and a data class (or Unit) for extra props — so
// neither retrieval nor props need casts or string keys. The untyped
// entrypoint remains for dynamic/route-driven query sets.

/**
 * Props returned by [TypedRelayEntryPoint.getPreloadProps]: the typed
 * [queries] bundle, typed [extraProps], and every [Disposable] whose
 * lifecycle the preload owns. With [typedRelayEntryPoint] the
 * [disposables] list is normally omitted: queries started through
 * [EntryPointPreloadScope.loadQuery] (and anything passed to
 * [EntryPointPreloadScope.track]) are owned automatically. The explicit
 * list remains for the raw [TypedRelayEntryPoint] constructor and for
 * disposables created outside the scope; a single-query bundle also
 * needs no list when [queries] itself is that `PreloadedQuery`, since
 * it is [Disposable] and is disposed automatically.
 */
public class TypedEntryPointPreloadProps<TQueries, TExtraProps>(
    public val queries: TQueries,
    public val extraProps: TExtraProps,
    public val disposables: List<Disposable> = emptyList(),
)

/**
 * Typed counterpart of [RelayEntryPoint] (loop6 L6-9b): [getPreloadProps]
 * starts the entrypoint's queries for [TProps] and returns them as the
 * app-chosen [TQueries] type with [TExtraProps] extra props, instead of
 * string-keyed maps. [rootResource] behaves exactly as on
 * [RelayEntryPoint] and is declared first so the trailing-lambda form
 * keeps working.
 */
public class TypedRelayEntryPoint<TProps, TQueries, TExtraProps>(
    public val rootResource: LazyEntryPointResource<*>? = null,
    public val getPreloadProps: (
        environment: RelayEnvironment,
        scope: CoroutineScope,
        props: TProps,
    ) -> TypedEntryPointPreloadProps<TQueries, TExtraProps>,
)

/**
 * A preloaded typed entrypoint: owns the disposables declared by
 * [TypedRelayEntryPoint.getPreloadProps] (plus [queries] itself when it
 * is [Disposable], e.g. a lone `PreloadedQuery`). [dispose] disposes
 * all of them — cancelling in-flight fetches, releasing retains — is
 * idempotent, and, like [PreloadedEntryPoint.dispose], does not cancel
 * the shared [rootResource] load.
 */
public class PreloadedTypedEntryPoint<TProps, TQueries, TExtraProps>(
    public val props: TProps,
    public val queries: TQueries,
    public val extraProps: TExtraProps,
    public val rootResource: LazyEntryPointResource<*>? = null,
    private val disposables: List<Disposable> = emptyList(),
) : Disposable {
    public var isDisposed: Boolean = false
        private set

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        // Identity-deduped: the same handle may be both scope-tracked /
        // listed in disposables and be the queries bundle itself.
        val disposed = mutableListOf<Disposable>()
        for (disposable in disposables + listOfNotNull(queries as? Disposable)) {
            if (disposed.none { it === disposable }) {
                disposed.add(disposable)
                disposable.dispose()
            }
        }
    }
}

/**
 * Starts preloading [entryPoint] for [props]; see [TypedRelayEntryPoint].
 * Root-resource kickoff/failure semantics match [preloadEntryPoint].
 */
public fun <TProps, TQueries, TExtraProps> preloadTypedEntryPoint(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    entryPoint: TypedRelayEntryPoint<TProps, TQueries, TExtraProps>,
    props: TProps,
): PreloadedTypedEntryPoint<TProps, TQueries, TExtraProps> {
    entryPoint.rootResource?.let { resource ->
        scope.launch {
            try {
                resource.load()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                // Surfaced (and retryable) via the next load() await.
            }
        }
    }
    val preloadProps = entryPoint.getPreloadProps(environment, scope, props)
    return PreloadedTypedEntryPoint(
        props = props,
        queries = preloadProps.queries,
        extraProps = preloadProps.extraProps,
        rootResource = entryPoint.rootResource,
        disposables = preloadProps.disposables,
    )
}

/**
 * Receiver of the [typedRelayEntryPoint] preload lambda (loop7):
 * everything started through this scope is owned by the resulting
 * [PreloadedTypedEntryPoint] and disposed with it, so a data-class
 * query bundle no longer has to re-list each `PreloadedQuery` in
 * [TypedEntryPointPreloadProps.disposables] (the loop6 L6-9b partial:
 * bundle disposal was explicit because a plain bundle type carries no
 * way to derive its disposables without reflection/codegen — tracking
 * at creation time needs neither).
 *
 * [loadQuery] mirrors the top-level overloads (Map and typed
 * [RelayVariables] variables) minus the environment/scope arguments,
 * which the scope supplies. [startPollingQuery] / [startLiveQuery]
 * start a tracked polling/live handle alongside the preloaded queries.
 * [track] adopts any other [Disposable] created during preload (a
 * subscription handle, a directed-query handle, …). Handles created
 * outside the scope (via the top-level functions on [environment] /
 * [scope] directly) are *not* tracked — list those in
 * [TypedEntryPointPreloadProps.disposables] as before.
 */
public class EntryPointPreloadScope internal constructor(
    public val environment: RelayEnvironment,
    public val scope: CoroutineScope,
) {
    private val tracked = mutableListOf<Disposable>()

    internal fun trackedDisposables(): List<Disposable> = tracked.toList()

    /** Disposes everything tracked so far, newest first (preload failure cleanup). */
    internal fun disposeTracked() {
        for (disposable in tracked.asReversed()) {
            try {
                disposable.dispose()
            } catch (_: Throwable) {
                // Cleanup must not mask the preload failure being rethrown.
            }
        }
        tracked.clear()
    }

    /** Adopts [disposable] into the preload's lifecycle and returns it. */
    public fun <T : Disposable> track(disposable: T): T {
        tracked.add(disposable)
        return disposable
    }

    /** Tracked [loadQuery] (Map variables); see the top-level function. */
    public fun <TData> loadQuery(
        query: RelayQuery<TData>,
        variables: Map<String, Any?> = emptyMap(),
        fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        enableDirectiveLivePolling: Boolean = true,
        onDirectiveError: ((Throwable) -> Unit)? = null,
    ): PreloadedQuery<TData> = track(
        io.github.palindrom615.relay.runtime.environment.loadQuery(
            environment, scope, query, variables, fetchPolicy,
            enableDirectiveLivePolling, onDirectiveError,
        ),
    )

    /** Tracked [loadQuery] (typed variables); see [RelayVariables]. */
    public fun <TData, TQuery : RelayQuery<TData>> loadQuery(
        query: TQuery,
        variables: RelayVariables<TQuery>,
        fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        enableDirectiveLivePolling: Boolean = true,
        onDirectiveError: ((Throwable) -> Unit)? = null,
    ): PreloadedQuery<TData> = track(
        io.github.palindrom615.relay.runtime.environment.loadQuery(
            environment, scope, query, variables, fetchPolicy,
            enableDirectiveLivePolling, onDirectiveError,
        ),
    )

    /** Tracked [startPollingQuery] (Map variables). */
    public fun <TData> startPollingQuery(
        query: RelayQuery<TData>,
        variables: Map<String, Any?> = emptyMap(),
        intervalMs: Long,
        fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        onError: ((Throwable) -> Unit)? = null,
    ): Disposable = track(
        io.github.palindrom615.relay.runtime.environment.startPollingQuery(
            environment, scope, query, variables, intervalMs, fetchPolicy, onError,
        ),
    )

    /** Tracked [startPollingQuery] (typed variables); see [RelayVariables]. */
    public fun <TData, TQuery : RelayQuery<TData>> startPollingQuery(
        query: TQuery,
        variables: RelayVariables<TQuery>,
        intervalMs: Long,
        fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        onError: ((Throwable) -> Unit)? = null,
    ): Disposable = track(
        io.github.palindrom615.relay.runtime.environment.startPollingQuery(
            environment, scope, query, variables, intervalMs, fetchPolicy, onError,
        ),
    )

    /** Tracked [startLiveQuery] (Map variables). */
    public fun <TData> startLiveQuery(
        query: RelayQuery<TData>,
        variables: Map<String, Any?> = emptyMap(),
        fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        onError: ((Throwable) -> Unit)? = null,
    ): Disposable = track(
        io.github.palindrom615.relay.runtime.environment.startLiveQuery(
            environment, scope, query, variables, fetchPolicy, onError,
        ),
    )

    /** Tracked [startLiveQuery] (typed variables); see [RelayVariables]. */
    public fun <TData, TQuery : RelayQuery<TData>> startLiveQuery(
        query: TQuery,
        variables: RelayVariables<TQuery>,
        fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        onError: ((Throwable) -> Unit)? = null,
    ): Disposable = track(
        io.github.palindrom615.relay.runtime.environment.startLiveQuery(
            environment, scope, query, variables, fetchPolicy, onError,
        ),
    )
}

/**
 * Builds a [TypedRelayEntryPoint] whose preload lambda runs with an
 * [EntryPointPreloadScope] receiver (loop7): queries started via the
 * scope's `loadQuery` are disposed with the preload automatically, so
 * [TypedEntryPointPreloadProps.disposables] can be omitted for a
 * data-class bundle:
 *
 * ```kotlin
 * val profileEntryPoint = typedRelayEntryPoint<ProfileProps, ProfileQueries, ProfileExtra> { props ->
 *     val user = loadQuery(ProfileQuery, ProfileQuery.Variables(id = props.userId))
 *     val feed = loadQuery(FeedQuery, FeedQuery.Variables(first = 20))
 *     TypedEntryPointPreloadProps(ProfileQueries(user, feed), ProfileExtra(title = "Profile"))
 * }
 * ```
 *
 * Explicitly listed disposables are still honored (merged with the
 * tracked ones, identity-deduped at dispose). If the lambda throws
 * after starting queries, everything tracked so far is disposed before
 * the failure propagates — no orphaned retains/fetches. The raw
 * [TypedRelayEntryPoint] constructor remains for preload logic that
 * needs the bare environment/scope pair.
 */
public fun <TProps, TQueries, TExtraProps> typedRelayEntryPoint(
    rootResource: LazyEntryPointResource<*>? = null,
    getPreloadProps: EntryPointPreloadScope.(
        props: TProps,
    ) -> TypedEntryPointPreloadProps<TQueries, TExtraProps>,
): TypedRelayEntryPoint<TProps, TQueries, TExtraProps> =
    TypedRelayEntryPoint(rootResource) { environment, scope, props ->
        val preloadScope = EntryPointPreloadScope(environment, scope)
        try {
            val result = preloadScope.getPreloadProps(props)
            TypedEntryPointPreloadProps(
                queries = result.queries,
                extraProps = result.extraProps,
                disposables = result.disposables + preloadScope.trackedDisposables(),
            )
        } catch (t: Throwable) {
            preloadScope.disposeTracked()
            throw t
        }
    }
