package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.store.Disposable
import io.relaykotlin.runtime.store.OperationDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * `@live` / `@client_polling` equivalents and entrypoint preloading
 * (parity item 17).
 *
 * The OSS relay-compiler 21.0.1 does not accept `@live` or
 * `@client_polling` directives (verified against the pinned compiler:
 * both are "Unknown directive"; `@live_query` was removed in v21), so
 * these are runtime APIs with the same semantics rather than document
 * directives:
 *
 * - [startPollingQuery]: `@client_polling(interval)` — refetch on an
 *   interval while active.
 * - [startLiveQuery]: `@live` — initial fetch, then server-pushed updates
 *   over the subscription transport, published under the query root.
 * - [RelayEntryPoint] / [preloadEntryPoint]: JS entrypoints bundle a root
 *   component module with `getPreloadProps` returning preloaded queries;
 *   here the bundle is the entrypoint object (query + props factory) and
 *   the preloaded handle owns the retain/dispose lifecycle. There is no
 *   code-split module loading on JVM/Android — lazy module loading stays
 *   with the app's DI/navigation layer.
 */

/**
 * Polls [query] every [intervalMs] (first poll after one interval; the
 * initial load is the caller's, e.g. `useLazyLoadQuery`/`loadQuery`).
 * Each poll is a network fetch publishing into the store, so subscribers
 * update reactively. A failed poll reports to [onError] and polling
 * continues. Disposing stops polling; a poll already in flight is
 * cancelled and its result is not published by this handle (the shared
 * in-flight dedup in [RelayEnvironment.execute] may still complete it for
 * other awaiters).
 */
fun <TData> startPollingQuery(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    intervalMs: Long,
    onError: ((Throwable) -> Unit)? = null,
): Disposable {
    require(intervalMs > 0) { "Polling interval must be positive, was $intervalMs" }
    val operation = OperationDescriptor(query.request, variables)
    val retain = environment.store.retain(operation)
    val job = scope.launch {
        while (true) {
            delay(intervalMs)
            try {
                environment.execute(query.request, variables)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                onError?.invoke(t)
            }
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
fun <TData> startLiveQuery(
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
            val shouldFetch = when (fetchPolicy) {
                FetchPolicy.STORE_OR_NETWORK ->
                    environment.store.check(operation) !=
                        io.relaykotlin.runtime.store.Availability.AVAILABLE
                FetchPolicy.STORE_AND_NETWORK, FetchPolicy.NETWORK_ONLY -> true
                FetchPolicy.STORE_ONLY -> false
            }
            if (shouldFetch) environment.execute(query.request, variables)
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
class EntryPointPreloadProps(
    val queries: Map<String, PreloadedQuery<*>>,
    val props: Map<String, Any?> = emptyMap(),
)

/**
 * Entrypoint bundle: [getPreloadProps] starts the entrypoint's queries
 * (via [loadQuery]) for the given entrypoint [TProps] (e.g. route params).
 * This is the module-ish bundle equivalent of a JS entrypoint's
 * `{root, getPreloadProps}`; the root composable itself is supplied by the
 * app at the call site (`EntryPointContainer` in relay-compose).
 */
class RelayEntryPoint<TProps>(
    val getPreloadProps: (
        environment: RelayEnvironment,
        scope: CoroutineScope,
        props: TProps,
    ) -> EntryPointPreloadProps,
)

/**
 * A preloaded entrypoint: owns every query started by
 * [RelayEntryPoint.getPreloadProps]. Each query retains its operation;
 * [dispose] disposes all of them (cancelling in-flight fetches, releasing
 * retains) and is idempotent.
 */
class PreloadedEntryPoint<TProps>(
    val props: TProps,
    val queries: Map<String, PreloadedQuery<*>>,
    val extraProps: Map<String, Any?> = emptyMap(),
) : Disposable {
    var isDisposed: Boolean = false
        private set

    @Suppress("UNCHECKED_CAST")
    fun <TData> query(name: String): PreloadedQuery<TData> =
        queries[name] as? PreloadedQuery<TData>
            ?: error("Entrypoint has no preloaded query named '$name' (have: ${queries.keys})")

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true
        queries.values.forEach { it.dispose() }
    }
}

/** Starts preloading [entryPoint] for [props]; see [RelayEntryPoint]. */
fun <TProps> preloadEntryPoint(
    environment: RelayEnvironment,
    scope: CoroutineScope,
    entryPoint: RelayEntryPoint<TProps>,
    props: TProps,
): PreloadedEntryPoint<TProps> {
    val preloadProps = entryPoint.getPreloadProps(environment, scope, props)
    return PreloadedEntryPoint(props, preloadProps.queries, preloadProps.props)
}

/**
 * Directive-style query execution modifiers (loop3 L3-5).
 *
 * Because OSS `relay-compiler@21.0.1` rejects `@live` and `@client_polling`
 * in GraphQL documents as unknown directives, these Kotlin-side directive
 * descriptors let callers attach equivalent semantics directly to a
 * [RelayQuery] and execute it uniformly via [startDirectedQuery].
 */
sealed interface QueryDirective {
    /** Equivalent of `@live`: initial fetch followed by subscription-transport pushes. */
    data object Live : QueryDirective

    /** Equivalent of `@client_polling(interval)`: periodic refetch every [intervalMs] ms. */
    data class ClientPolling(val intervalMs: Long) : QueryDirective {
        init {
            require(intervalMs > 0) { "Polling interval must be positive, was $intervalMs" }
        }
    }
}

/** A [RelayQuery] paired with a client-side [QueryDirective]. */
class DirectedRelayQuery<TData>(
    val query: RelayQuery<TData>,
    val directive: QueryDirective,
)

/** Attaches `@live` semantics to this query. */
fun <TData> RelayQuery<TData>.withLive(): DirectedRelayQuery<TData> =
    DirectedRelayQuery(this, QueryDirective.Live)

/** Attaches `@client_polling(interval)` semantics to this query. */
fun <TData> RelayQuery<TData>.withClientPolling(intervalMs: Long): DirectedRelayQuery<TData> =
    DirectedRelayQuery(this, QueryDirective.ClientPolling(intervalMs))

/** Executes a [DirectedRelayQuery] according to its [QueryDirective]. */
fun <TData> startDirectedQuery(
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
        onError = onError,
    )
}

/**
 * Lightweight KMP/JVM/Android counterpart to Relay JS's `JSResource` for
 * lazy entrypoint/screen resolution (loop3 L3-5). Caches the loaded value
 * after first [load] call; actual code-splitting (e.g. Play Feature
 * Delivery or DI-managed lazy modules) remains app-level.
 */
class LazyEntryPointResource<T>(
    private val loader: suspend () -> T,
) {
    @kotlin.concurrent.Volatile
    private var cached: T? = null
    @kotlin.concurrent.Volatile
    private var loaded: Boolean = false

    fun getIfLoaded(): T? = if (loaded) cached else null

    suspend fun load(): T {
        if (loaded) {
            @Suppress("UNCHECKED_CAST")
            return cached as T
        }
        val value = loader()
        cached = value
        loaded = true
        return value
    }
}
