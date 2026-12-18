package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.query.RelayMutation
import io.relaykotlin.runtime.store.RecordSourceProxy
import kotlinx.coroutines.launch

data class MutationConfig<TData>(
    val variables: Map<String, Any?> = emptyMap(),
    val optimisticResponse: Map<String, Any?>? = null,
    val optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
    val updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    val onCompleted: ((TData?) -> Unit)? = null,
    val onError: ((Throwable) -> Unit)? = null,
)

typealias MutationCommit<TData> = (MutationConfig<TData>) -> Unit

/**
 * Returns a `(commit, isInFlight)` pair for executing a [RelayMutation] with optional
 * `optimisticResponse`, `optimisticUpdater`, and server `updater`.
 */
@Composable
fun <TData> useMutation(
    mutation: RelayMutation<TData>,
): Pair<MutationCommit<TData>, Boolean> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var isInFlight by remember(mutation) { mutableStateOf(false) }

    val commit: MutationCommit<TData> = remember(environment, mutation) {
        { config ->
            isInFlight = true
            scope.launch {
                try {
                    val response = environment.executeMutation(
                        request = mutation.request,
                        variables = config.variables,
                        optimisticResponse = config.optimisticResponse,
                        optimisticUpdater = config.optimisticUpdater,
                        updater = config.updater?.let { userUpdater ->
                            { proxy, raw ->
                                val parsed = raw?.let { mutation.parseData(it) }
                                userUpdater(proxy, parsed)
                            }
                        },
                    )
                    val parsed = response.data?.let { mutation.parseData(it) }
                    config.onCompleted?.invoke(parsed)
                } catch (t: Throwable) {
                    config.onError?.invoke(t)
                } finally {
                    isInFlight = false
                }
            }
        }
    }

    return commit to isInFlight
}
