package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables

@Stable
public data class QueryLoader<TData>(
    val queryRef: PreloadedQuery<TData>?,
    val loadQuery: (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit,
    val disposeQuery: () -> Unit,
    /**
     * [loadQuery] with argument defaults, mirroring React Relay's
     * `loadQuery(variables, options?)`: variables default to empty and
     * fetchPolicy to [FetchPolicy.STORE_OR_NETWORK]. (Defaults cannot be
     * expressed on the [loadQuery] function type itself.)
     */
    val loadQueryWithDefaults: (
        variables: Map<String, Any?>,
        fetchPolicy: FetchPolicy,
    ) -> Unit = loadQuery,
) {
    /** Loads with default variables (empty) and fetch policy (store-or-network). */
    public fun load(): Unit = loadQueryWithDefaults(emptyMap(), FetchPolicy.STORE_OR_NETWORK)

    /** Loads [variables] with the default fetch policy (store-or-network). */
    public fun load(variables: Map<String, Any?>): Unit =
        loadQueryWithDefaults(variables, FetchPolicy.STORE_OR_NETWORK)

    /**
     * Typed-variables [load] (loop6 L6-2):
     * `loader.load(ViewerQuery.Variables(id = id))`. The loader is
     * generic only over the query's data type, so it cannot verify the
     * variables belong to its query — pass that query's own generated
     * `Variables` (the runtime/Compose `loadQuery` overloads do bind).
     */
    public fun load(variables: RelayVariables<*>): Unit =
        loadQueryWithDefaults(variables.toVariablesMap(), FetchPolicy.STORE_OR_NETWORK)

    /** Typed-variables [load] with an explicit [fetchPolicy]; see above. */
    public fun load(variables: RelayVariables<*>, fetchPolicy: FetchPolicy): Unit =
        loadQueryWithDefaults(variables.toVariablesMap(), fetchPolicy)
}

/**
 * Mirrors `react-relay`'s `useQueryLoader` hook for Render-as-You-Fetch triggered by
 * user interactions (e.g., button clicks or navigation). Automatically disposes any
 * active [PreloadedQuery] when the Composable leaves composition; loading again
 * disposes the previous query first. [initialQueryRef] is only the initial
 * value: later changes to the argument are ignored, as in React Relay.
 *
 * Environment swap (loop8): when the provided environment changes, the
 * previous environment's preload is disposed and the loader resets
 * (an [initialQueryRef] belonging to another environment is not
 * adopted) instead of keeping rendering the old environment's query.
 * Calling a captured [QueryLoader.loadQuery]/[QueryLoader.disposeQuery]
 * lambda after unmount (or after an environment swap replaced it) is
 * a no-op instead of starting a preload nobody owns.
 */
@Composable
public fun <TData> useQueryLoader(
    query: RelayQuery<TData>,
    initialQueryRef: PreloadedQuery<TData>? = null,
): QueryLoader<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var queryRef by remember(environment, query) {
        mutableStateOf(initialQueryRef?.takeIf { it.environment === environment })
    }
    // Holder so dispose-on-unmount always sees the latest queryRef, not the
    // value captured when the effect was first composed. Keyed by
    // environment too: the old holder is disposed by its effect when
    // the environment swaps.
    val holder = remember(environment, query) { QueryRefHolder<TData>() }
    holder.ref = queryRef

    DisposableEffect(environment, query) {
        holder.mounted = true
        onDispose {
            holder.mounted = false
            holder.ref?.dispose()
            holder.ref = null
        }
    }

    val load: (Map<String, Any?>, FetchPolicy) -> Unit = remember(environment, scope, query) {
        { variables, fetchPolicy ->
            if (holder.mounted) {
                holder.ref?.dispose()
                val next = loadQuery(environment, scope, query, variables, fetchPolicy)
                holder.ref = next
                queryRef = next
            }
        }
    }

    val dispose: () -> Unit = remember(environment, query) {
        {
            if (holder.mounted) {
                holder.ref?.dispose()
                holder.ref = null
                queryRef = null
            }
        }
    }

    return QueryLoader(
        queryRef = queryRef,
        loadQuery = load,
        disposeQuery = dispose,
        loadQueryWithDefaults = load,
    )
}

private class QueryRefHolder<TData> {
    var ref: PreloadedQuery<TData>? = null

    /** False after unmount / environment swap: stale lambdas no-op. */
    var mounted: Boolean = true
}
