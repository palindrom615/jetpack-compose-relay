package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.PreloadedEntryPoint
import io.github.palindrom615.relay.runtime.environment.PreloadedTypedEntryPoint
import io.github.palindrom615.relay.runtime.environment.RelayEntryPoint
import io.github.palindrom615.relay.runtime.environment.TypedRelayEntryPoint
import io.github.palindrom615.relay.runtime.environment.preloadEntryPoint
import io.github.palindrom615.relay.runtime.environment.preloadTypedEntryPoint
import io.github.palindrom615.relay.runtime.environment.startLiveQuery
import io.github.palindrom615.relay.runtime.environment.startPollingQuery
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables

/**
 * `@client_polling(interval)` equivalent (parity item 17): loads [query]
 * like [useLazyLoadQuery] and refetches it every [intervalMs] while
 * composed. Poll failures keep the last data and report to [onPollError];
 * polling stops on unmount / variables / interval change. For a query
 * whose document already carries `@client_polling`, plain
 * [useLazyLoadQuery] auto-starts polling (loop5 L5-3) and this hook is
 * only needed to override the interval/callback; either way polling
 * does not double-start.
 */
@Composable
public fun <TData> usePollingQuery(
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    intervalMs: Long,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onPollError: ((Throwable) -> Unit)? = null,
): QueryResult<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val currentOnPollError by rememberUpdatedState(onPollError)
    DisposableEffect(environment, query, variables, intervalMs) {
        // STORE_ONLY here: useLazyLoadQuery owns the initial fetch; the
        // polling handle only refetches on the interval (and retains).
        val disposable = startPollingQuery(
            environment, scope, query, variables, intervalMs, FetchPolicy.STORE_ONLY,
        ) { currentOnPollError?.invoke(it) }
        onDispose { disposable.dispose() }
    }
    // Opt out of directive auto-start: this hook owns live/polling.
    return useLazyLoadQuery(
        query, variables, fetchPolicy,
        enableDirectiveLivePolling = false,
    )
}

/**
 * `@live` equivalent (parity item 17): loads [query] like
 * [useLazyLoadQuery] and applies server-pushed live updates over the
 * subscription transport while composed. The server must support live
 * queries on its subscription endpoint. Stream errors keep the last data
 * and report to [onLiveError]; the stream stops on unmount. For a query
 * whose document already carries `@live`, plain [useLazyLoadQuery]
 * auto-starts the stream (loop5 L5-3); either way it does not
 * double-start.
 */
@Composable
public fun <TData> useLiveQuery(
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onLiveError: ((Throwable) -> Unit)? = null,
): QueryResult<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val currentOnLiveError by rememberUpdatedState(onLiveError)
    DisposableEffect(environment, query, variables) {
        // STORE_ONLY here: useLazyLoadQuery owns the initial fetch; the
        // live handle only opens the update stream (and retains).
        val disposable = startLiveQuery(
            environment, scope, query, variables, FetchPolicy.STORE_ONLY,
        ) { currentOnLiveError?.invoke(it) }
        onDispose { disposable.dispose() }
    }
    // Opt out of directive auto-start: this hook owns live/polling.
    return useLazyLoadQuery(
        query, variables, fetchPolicy,
        enableDirectiveLivePolling = false,
    )
}

/** Loader returned by [useEntryPointLoader]. */
public class EntryPointLoader<TProps>(
    public val preloadedEntryPoint: PreloadedEntryPoint<TProps>?,
    public val loadEntryPoint: (props: TProps) -> Unit,
    public val disposeEntryPoint: () -> Unit,
)

/**
 * `useEntryPointLoader` equivalent (parity item 17): preloads a
 * [RelayEntryPoint]'s queries on demand (e.g. on navigation intent),
 * disposing the previous preload when loading again and the active preload
 * on unmount. Environment swap disposes the old environment's preload
 * and resets the loader (loop8, as in `useQueryLoader`); calling a
 * captured load/dispose lambda after unmount or swap is a no-op.
 */
@Composable
public fun <TProps> useEntryPointLoader(
    entryPoint: RelayEntryPoint<TProps>,
): EntryPointLoader<TProps> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var preloaded by remember(environment, entryPoint) {
        mutableStateOf<PreloadedEntryPoint<TProps>?>(null)
    }
    val holder = remember(environment, entryPoint) {
        LoaderHolder<PreloadedEntryPoint<TProps>>()
    }
    DisposableEffect(environment, entryPoint) {
        holder.mounted = true
        onDispose {
            holder.mounted = false
            holder.ref?.dispose()
            holder.ref = null
        }
    }
    val load: (TProps) -> Unit = remember(environment, scope, entryPoint) {
        { props ->
            if (holder.mounted) {
                holder.ref?.dispose()
                val next = preloadEntryPoint(environment, scope, entryPoint, props)
                holder.ref = next
                preloaded = next
            }
        }
    }
    val dispose: () -> Unit = remember(environment, entryPoint) {
        {
            if (holder.mounted) {
                holder.ref?.dispose()
                holder.ref = null
                preloaded = null
            }
        }
    }
    return EntryPointLoader(preloaded, load, dispose)
}

/** Loader preload holder; [mounted] false after unmount/swap (loop8). */
private class LoaderHolder<T> {
    var ref: T? = null
    var mounted: Boolean = true
}

/**
 * `EntryPointContainer` equivalent: renders [content] with the preloaded
 * entrypoint's queries/props. The root composable is supplied by the app;
 * if the entrypoint declared a `rootResource` (`JSResource` counterpart),
 * [useEntryPointLoader]/`preloadEntryPoint` already started its coalesced
 * load in parallel with the queries, and [content] can read it via
 * `preloadedEntryPoint.rootResource?.getIfLoaded()`. Disposal is owned by
 * whoever preloaded ([useEntryPointLoader] disposes on unmount / reload),
 * not by the container, so conditional rendering does not kill the preload.
 */
@Composable
public fun <TProps> EntryPointContainer(
    preloadedEntryPoint: PreloadedEntryPoint<TProps>,
    content: @Composable (queries: Map<String, PreloadedQuery<*>>, props: TProps) -> Unit,
) {
    content(preloadedEntryPoint.queries, preloadedEntryPoint.props)
}

/** Typed-variables [usePollingQuery] (loop6 L6-2); see [RelayVariables]. */
@Composable
public fun <TData, TQuery : RelayQuery<TData>> usePollingQuery(
    query: TQuery,
    variables: RelayVariables<TQuery>,
    intervalMs: Long,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onPollError: ((Throwable) -> Unit)? = null,
): QueryResult<TData> = usePollingQuery(
    query, variables.toVariablesMap(), intervalMs, fetchPolicy, onPollError,
)

/** Typed-variables [useLiveQuery] (loop6 L6-2); see [RelayVariables]. */
@Composable
public fun <TData, TQuery : RelayQuery<TData>> useLiveQuery(
    query: TQuery,
    variables: RelayVariables<TQuery>,
    fetchPolicy: FetchPolicy = FetchPolicy.STORE_OR_NETWORK,
    onLiveError: ((Throwable) -> Unit)? = null,
): QueryResult<TData> = useLiveQuery(
    query, variables.toVariablesMap(), fetchPolicy, onLiveError,
)

/** Loader returned by [useTypedEntryPointLoader]. */
public class TypedEntryPointLoader<TProps, TQueries, TExtraProps>(
    public val preloadedEntryPoint: PreloadedTypedEntryPoint<TProps, TQueries, TExtraProps>?,
    public val loadEntryPoint: (props: TProps) -> Unit,
    public val disposeEntryPoint: () -> Unit,
)

/**
 * Typed counterpart of [useEntryPointLoader] (loop6 L6-9b): preloads a
 * [TypedRelayEntryPoint]'s queries on demand, disposing the previous
 * preload when loading again and the active preload on unmount. The
 * preloaded queries/extra props keep their app-chosen types — no
 * string keys or unchecked casts at the render site. Environment
 * swap / stale-lambda semantics match [useEntryPointLoader] (loop8).
 */
@Composable
public fun <TProps, TQueries, TExtraProps> useTypedEntryPointLoader(
    entryPoint: TypedRelayEntryPoint<TProps, TQueries, TExtraProps>,
): TypedEntryPointLoader<TProps, TQueries, TExtraProps> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var preloaded by remember(environment, entryPoint) {
        mutableStateOf<PreloadedTypedEntryPoint<TProps, TQueries, TExtraProps>?>(null)
    }
    val holder = remember(environment, entryPoint) {
        LoaderHolder<PreloadedTypedEntryPoint<TProps, TQueries, TExtraProps>>()
    }
    DisposableEffect(environment, entryPoint) {
        holder.mounted = true
        onDispose {
            holder.mounted = false
            holder.ref?.dispose()
            holder.ref = null
        }
    }
    val load: (TProps) -> Unit = remember(environment, scope, entryPoint) {
        { props ->
            if (holder.mounted) {
                holder.ref?.dispose()
                val next = preloadTypedEntryPoint(environment, scope, entryPoint, props)
                holder.ref = next
                preloaded = next
            }
        }
    }
    val dispose: () -> Unit = remember(environment, entryPoint) {
        {
            if (holder.mounted) {
                holder.ref?.dispose()
                holder.ref = null
                preloaded = null
            }
        }
    }
    return TypedEntryPointLoader(preloaded, load, dispose)
}

/**
 * Typed counterpart of [EntryPointContainer] (loop6 L6-9b): renders
 * [content] with the preloaded entrypoint's typed queries, extra
 * props, and props. Disposal is owned by whoever preloaded
 * ([useTypedEntryPointLoader] disposes on unmount / reload), not by
 * the container.
 */
@Composable
public fun <TProps, TQueries, TExtraProps> TypedEntryPointContainer(
    preloadedEntryPoint: PreloadedTypedEntryPoint<TProps, TQueries, TExtraProps>,
    content: @Composable (
        queries: TQueries,
        extraProps: TExtraProps,
        props: TProps,
    ) -> Unit,
) {
    content(preloadedEntryPoint.queries, preloadedEntryPoint.extraProps, preloadedEntryPoint.props)
}
