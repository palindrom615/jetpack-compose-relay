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
