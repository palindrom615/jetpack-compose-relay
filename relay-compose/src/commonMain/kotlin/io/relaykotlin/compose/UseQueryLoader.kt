package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.query.RelayQuery

@Stable
data class QueryLoader<TData>(
    val queryRef: PreloadedQuery<TData>?,
    val loadQuery: (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit,
    val disposeQuery: () -> Unit,
)

/**
 * Mirrors `react-relay`'s `useQueryLoader` hook for Render-as-You-Fetch triggered by
 * user interactions (e.g., button clicks or navigation). Automatically disposes any
 * active [PreloadedQuery] when the Composable leaves composition.
 */
@Composable
fun <TData> useQueryLoader(
    query: RelayQuery<TData>,
    initialQueryRef: PreloadedQuery<TData>? = null,
): QueryLoader<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var queryRef by remember(query) { mutableStateOf(initialQueryRef) }

    DisposableEffect(query) {
        onDispose {
            queryRef?.dispose()
            queryRef = null
        }
    }

    val load: (Map<String, Any?>, FetchPolicy) -> Unit = remember(environment, scope, query) {
        { variables, fetchPolicy ->
            queryRef?.dispose()
            queryRef = loadQuery(environment, scope, query, variables, fetchPolicy)
        }
    }

    val dispose: () -> Unit = remember(query) {
        {
            queryRef?.dispose()
            queryRef = null
        }
    }

    return QueryLoader(
        queryRef = queryRef,
        loadQuery = load,
        disposeQuery = dispose,
    )
}
