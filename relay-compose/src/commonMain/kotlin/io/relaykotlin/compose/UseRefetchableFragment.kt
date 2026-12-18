package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.RelayRefetchableFragment
import kotlinx.coroutines.launch

typealias RefetchFn = (variables: Map<String, Any?>, fetchPolicy: FetchPolicy) -> Unit

/**
 * Relay `useRefetchableFragment` hook for `@refetchable` fragments.
 */
@Composable
fun <TKey : FragmentRef<TData>, TData> useRefetchableFragment(
    fragment: RelayRefetchableFragment<TKey, TData>,
    fragmentRef: TKey,
): Pair<TData, RefetchFn> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    val data = useFragment(fragment, fragmentRef)
    val baseVariables = fragmentRef.__fragments[fragment.fragment.name] ?: emptyMap()

    val refetch: RefetchFn = remember(environment, fragment, fragmentRef.__id, baseVariables) {
        { overrideVars, _ ->
            scope.launch {
                val vars = baseVariables.toMutableMap()
                vars["id"] = fragmentRef.__id
                vars.putAll(overrideVars)
                environment.execute(fragment.refetchQuery.request, vars)
            }
        }
    }

    return data to refetch
}
