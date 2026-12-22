@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.Snapshot

/**
 * `useClientQuery` (parity item 16): reads a client-only query — client
 * schema extension fields and/or Relay Resolvers, possibly mixed with
 * already-fetched server fields — directly from the store and re-renders
 * when the records it depends on change. Never touches the network and
 * never suspends: unwritten client-extension fields read as null.
 *
 * Throws [IllegalStateException] if the query selects server data that is
 * missing from the store (React Relay would suspend/fetch; a client query
 * by definition has nothing to fetch, so missing server fields are a
 * programming error — fetch them first or select only client fields).
 */
@Composable
public fun <TData> useClientQuery(
    query: RelayQuery<TData>,
    variables: Map<String, Any?> = emptyMap(),
): TData {
    val environment = useRelayEnvironment()
    val operation = remember(query, variables) { OperationDescriptor(query.request, variables) }
    var snapshotState by remember(environment, operation) {
        mutableStateOf<Pair<Snapshot, Long>>(
            environment.store.lookupWithVersion(operation.root),
        )
    }
    val snapshot = snapshotState.first
    DisposableEffect(environment, operation) {
        // Loop8: atomic registration; a publish between composition
        // and effect reconciles state instead of being lost.
        val sub = environment.store.subscribeCurrent(
            selector = operation.root,
            initial = snapshotState,
            onCurrent = { fresh, version -> snapshotState = fresh to version },
        ) { next, version ->
            snapshotState = next to version
        }
        onDispose { sub.dispose() }
    }
    check(!snapshot.isMissingData) {
        "useClientQuery ${query.request.params.name} is missing server data in the store; " +
            "fetch it first or select only client fields"
    }
    return query.parseData(snapshot.data ?: emptyMap())
}

/** Typed-variables [useClientQuery] (loop6 L6-2); see [RelayVariables]. */
@Composable
public fun <TData, TQuery : RelayQuery<TData>> useClientQuery(
    query: TQuery,
    variables: RelayVariables<TQuery>,
): TData = useClientQuery(query, variables.toVariablesMap())
