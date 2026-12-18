package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.RelayPaginationFragment
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlinx.coroutines.launch

@Stable
data class PaginationResult<out TData>(
    val data: TData,
    val hasNext: Boolean,
    val hasPrevious: Boolean,
    val isLoadingNext: Boolean,
    val isLoadingPrevious: Boolean,
    val loadNext: (count: Int) -> Unit,
    val loadPrevious: (count: Int) -> Unit,
    val refetch: (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit,
)

@Composable
fun <TKey : FragmentRef<TData>, TData> usePaginationFragment(
    fragment: RelayPaginationFragment<TKey, TData>,
    fragmentRef: TKey,
): PaginationResult<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val data = useFragment(fragment, fragmentRef)

    var isLoadingNext by remember(fragment, fragmentRef.__id) { mutableStateOf(false) }
    var isLoadingPrevious by remember(fragment, fragmentRef.__id) { mutableStateOf(false) }

    val baseVariables = fragmentRef.__fragments[fragment.fragment.name] ?: emptyMap()
    val selector = remember(fragment, fragmentRef.__id, baseVariables) {
        SingularReaderSelector(
            dataID = fragmentRef.__id,
            node = fragment.fragment,
            variables = baseVariables,
        )
    }

    // Extract pageInfo from the raw snapshot at paginationMetadata.connectionPath
    val rawSnapshot = environment.store.lookup(selector)
    val pageInfo = extractPageInfo(rawSnapshot.data, fragment.paginationMetadata.connectionPath)
    val hasNext = (pageInfo?.get("hasNextPage") as? Boolean) ?: false
    val endCursor = pageInfo?.get("endCursor") as? String
    val hasPrevious = (pageInfo?.get("hasPreviousPage") as? Boolean) ?: false
    val startCursor = pageInfo?.get("startCursor") as? String

    val meta = fragment.paginationMetadata

    val loadNext: (Int) -> Unit = remember(environment, fragment, fragmentRef.__id, endCursor, hasNext) {
        { count: Int ->
            if (!isLoadingNext && hasNext) {
                isLoadingNext = true
                scope.launch {
                    try {
                        val vars = baseVariables.toMutableMap()
                        vars["id"] = fragmentRef.__id
                        vars[meta.countVariable] = count
                        vars[meta.cursorVariable] = endCursor
                        environment.execute(fragment.refetchQuery.request, vars)
                    } finally {
                        isLoadingNext = false
                    }
                }
            }
        }
    }

    val loadPrevious: (Int) -> Unit = remember(environment, fragment, fragmentRef.__id, startCursor, hasPrevious) {
        { count: Int ->
            val backwardCountVar = meta.backwardCountVariable
            val backwardCursorVar = meta.backwardCursorVariable
            if (!isLoadingPrevious && hasPrevious && backwardCountVar != null && backwardCursorVar != null) {
                isLoadingPrevious = true
                scope.launch {
                    try {
                        val vars = baseVariables.toMutableMap()
                        vars["id"] = fragmentRef.__id
                        vars[backwardCountVar] = count
                        vars[backwardCursorVar] = startCursor
                        environment.execute(fragment.refetchQuery.request, vars)
                    } finally {
                        isLoadingPrevious = false
                    }
                }
            }
        }
    }

    val refetch: (Map<String, Any?>, FetchPolicy) -> Unit = remember(environment, fragment, fragmentRef.__id) {
        { overrideVars: Map<String, Any?>, _: FetchPolicy ->
            scope.launch {
                val vars = baseVariables.toMutableMap()
                vars["id"] = fragmentRef.__id
                vars.putAll(overrideVars)
                environment.execute(fragment.refetchQuery.request, vars)
            }
        }
    }

    return PaginationResult(
        data = data,
        hasNext = hasNext,
        hasPrevious = hasPrevious,
        isLoadingNext = isLoadingNext,
        isLoadingPrevious = isLoadingPrevious,
        loadNext = loadNext,
        loadPrevious = loadPrevious,
        refetch = refetch,
    )
}

@Suppress("UNCHECKED_CAST")
private fun extractPageInfo(
    rawData: Map<String, Any?>?,
    connectionPath: List<String>,
): Map<String, Any?>? {
    var current: Any? = rawData ?: return null
    for (segment in connectionPath) {
        current = (current as? Map<String, Any?>)?.get(segment) ?: return null
    }
    return (current as? Map<String, Any?>)?.get("pageInfo") as? Map<String, Any?>
}
