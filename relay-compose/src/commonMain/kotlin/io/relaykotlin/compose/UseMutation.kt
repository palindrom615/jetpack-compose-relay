package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.environment.commitMutationDisposable
import io.relaykotlin.runtime.network.GraphQLError
import io.relaykotlin.runtime.query.RelayMutation
import io.relaykotlin.runtime.store.Disposable
import io.relaykotlin.runtime.store.RecordSourceProxy

public data class MutationConfig<TData>(
    val variables: Map<String, Any?> = emptyMap(),
    val optimisticResponse: Map<String, Any?>? = null,
    val optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
    val updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    val onCompleted: ((TData?) -> Unit)? = null,
    val onError: ((Throwable) -> Unit)? = null,
    /**
     * relay-runtime-shaped completion callback (loop5 L5-8): receives
     * `(data, errors)`. Under `GraphQLErrorPolicy.DELIVER`, errors
     * accompanying partial data arrive here instead of [onError];
     * under the default THROW they go to [onError] and this fires only
     * with an empty error list. Fires in addition to [onCompleted]
     * when both are set.
     */
    val onCompletedWithErrors: ((TData?, List<GraphQLError>) -> Unit)? = null,
)

public typealias MutationCommit<TData> = (MutationConfig<TData>) -> Unit

@Stable
public data class MutationResult<TData>(
    val commit: MutationCommit<TData>,
    /** True while at least one committed mutation is in flight. */
    val isInFlight: Boolean,
    /**
     * Like [commit] but returns a [Disposable]: disposing cancels that
     * mutation, rolls back its optimistic layer, and suppresses its
     * callbacks, mirroring react-relay's `commit(config): Disposable`.
     */
    val commitWithDisposable: (MutationConfig<TData>) -> Disposable,
)

/**
 * Returns a `(commit, isInFlight)` pair for executing a [RelayMutation] with optional
 * `optimisticResponse`, `optimisticUpdater`, and server `updater`.
 * `isInFlight` stays true until ALL concurrent commits settle.
 * [MutationConfig.onCompleted] fires only on success; GraphQL errors and
 * network failures go to [MutationConfig.onError] exactly once under the
 * default THROW policy (under DELIVER, partial-data errors arrive via
 * [MutationConfig.onCompletedWithErrors]); neither fires on
 * cancellation/disposal.
 */
@Composable
public fun <TData> useMutation(
    mutation: RelayMutation<TData>,
): Pair<MutationCommit<TData>, Boolean> {
    val result = useMutationState(mutation)
    return result.commit to result.isInFlight
}

/** [MutationResult]-returning variant of [useMutation] with disposable commits. */
@Composable
public fun <TData> useMutationState(
    mutation: RelayMutation<TData>,
): MutationResult<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var inFlightCount by remember(mutation) { mutableIntStateOf(0) }

    val commitWithDisposable: (MutationConfig<TData>) -> Disposable =
        remember(environment, mutation, scope) {
            { config ->
                inFlightCount++
                var settled = false
                fun settle() {
                    if (!settled) {
                        settled = true
                        inFlightCount--
                    }
                }
                val disposable = commitMutationDisposable(
                    environment = environment,
                    scope = scope,
                    mutation = mutation,
                    variables = config.variables,
                    optimisticResponse = config.optimisticResponse,
                    optimisticUpdater = config.optimisticUpdater,
                    updater = config.updater,
                    onCompleted = { data ->
                        settle()
                        config.onCompleted?.invoke(data)
                    },
                    onError = { error ->
                        settle()
                        config.onError?.invoke(error)
                    },
                    onCompletedWithErrors = { data, errors ->
                        settle()
                        config.onCompletedWithErrors?.invoke(data, errors)
                    },
                )
                Disposable {
                    disposable.dispose()
                    settle()
                }
            }
        }

    val commit: MutationCommit<TData> = remember(commitWithDisposable) {
        { config -> commitWithDisposable(config) }
    }

    return MutationResult(
        commit = commit,
        isInFlight = inFlightCount > 0,
        commitWithDisposable = commitWithDisposable,
    )
}
