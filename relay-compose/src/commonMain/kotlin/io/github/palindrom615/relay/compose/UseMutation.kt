package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.environment.commitMutationDisposable
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

public data class MutationConfig<TData>(
    val variables: Map<String, Any?> = emptyMap(),
    val optimisticResponse: Map<String, Any?>? = null,
    val optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
    val updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
    val onCompleted: ((TData?) -> Unit)? = null,
    val onError: ((Throwable) -> Unit)? = null,
    /**
     * relay-runtime-shaped completion callback (loop5 L5-8): receives
     * `(data, errors)`. Under `GraphQLErrorPolicy.DELIVER` (the
     * default since loop6 L6-10), errors accompanying partial data
     * arrive here instead of [onError]; under opt-in THROW they go to
     * [onError] and this fires only with an empty error list. Fires in
     * addition to [onCompleted] when both are set.
     */
    val onCompletedWithErrors: ((TData?, List<GraphQLError>) -> Unit)? = null,
) {
    /**
     * Typed-variables constructor (loop6 L6-2):
     * `MutationConfig(variables = LikePostMutation.Variables(id = post.id))`.
     * The generated `Variables` fields are checked at compile time; the
     * config itself is generic only over [TData], so unlike the runtime
     * `commitMutation(environment, mutation, variables)` overload it
     * cannot also verify that the variables belong to the mutation the
     * hook was created for — pass that mutation's own `Variables`.
     */
    public constructor(
        variables: RelayVariables<*>,
        optimisticResponse: Map<String, Any?>? = null,
        optimisticUpdater: ((RecordSourceProxy) -> Unit)? = null,
        updater: ((RecordSourceProxy, TData?) -> Unit)? = null,
        onCompleted: ((TData?) -> Unit)? = null,
        onError: ((Throwable) -> Unit)? = null,
        onCompletedWithErrors: ((TData?, List<GraphQLError>) -> Unit)? = null,
    ) : this(
        variables = variables.toVariablesMap(),
        optimisticResponse = optimisticResponse,
        optimisticUpdater = optimisticUpdater,
        updater = updater,
        onCompleted = onCompleted,
        onError = onError,
        onCompletedWithErrors = onCompletedWithErrors,
    )
}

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
 * What happens to in-flight `useMutation` commits when the composable
 * that created the hook leaves composition (loop6 L6-9a). The policy
 * value in effect at commit time governs that commit.
 */
public enum class MutationUnmountPolicy {
    /**
     * Default, matching React Relay: a commit is an environment-level
     * operation, so unmounting does not cancel it. The mutation runs
     * to completion in a detached scope (inheriting the composition
     * scope's dispatcher), publishes its result/optimistic replacement
     * to the store, and still invokes the config callbacks after
     * unmount — callbacks must therefore not assume the composable is
     * alive. Disposing the [MutationResult.commitWithDisposable]
     * handle still cancels that commit at any time.
     */
    CONTINUE_ON_UNMOUNT,

    /**
     * Unmounting (or the hook's mutation/environment changing) disposes
     * every in-flight commit: the request is cancelled, its optimistic
     * layer is rolled back, a late server response is not published,
     * and neither completion nor error callbacks fire. This was the
     * implicit pre-L6-9a behavior (commits ran in the composition
     * scope); choose it for mutations whose result is only meaningful
     * while the screen is alive.
     */
    CANCEL_ON_UNMOUNT,
}

/**
 * Returns a `(commit, isInFlight)` pair for executing a [RelayMutation] with optional
 * `optimisticResponse`, `optimisticUpdater`, and server `updater`.
 * `isInFlight` stays true until ALL concurrent commits settle.
 * In-flight commits follow [unmountPolicy] when this composable leaves
 * composition; the default [MutationUnmountPolicy.CONTINUE_ON_UNMOUNT]
 * matches React Relay (see the enum for both policies' exact semantics).
 * Under the default DELIVER policy (loop6 L6-10), partial-data
 * GraphQL errors arrive via [MutationConfig.onCompletedWithErrors]
 * (and [MutationConfig.onCompleted] still fires); errors without
 * data and network failures go to [MutationConfig.onError] exactly
 * once. Under opt-in THROW, GraphQL errors go to
 * [MutationConfig.onError] and [MutationConfig.onCompleted] fires
 * only on error-free success. Neither fires on cancellation/disposal.
 * An exception thrown by [MutationConfig.onCompleted] /
 * [MutationConfig.onCompletedWithErrors] themselves is not routed
 * to [MutationConfig.onError] (loop8): both callbacks still run,
 * then the first exception propagates as uncaught.
 */
@Composable
public fun <TData> useMutation(
    mutation: RelayMutation<TData>,
    unmountPolicy: MutationUnmountPolicy = MutationUnmountPolicy.CONTINUE_ON_UNMOUNT,
): Pair<MutationCommit<TData>, Boolean> {
    val result = useMutationState(mutation, unmountPolicy)
    return result.commit to result.isInFlight
}

/** [MutationResult]-returning variant of [useMutation] with disposable commits. */
@Composable
public fun <TData> useMutationState(
    mutation: RelayMutation<TData>,
    unmountPolicy: MutationUnmountPolicy = MutationUnmountPolicy.CONTINUE_ON_UNMOUNT,
): MutationResult<TData> {
    val environment = useRelayEnvironment()
    val scope = rememberCoroutineScope()
    var inFlightCount by remember(mutation) { mutableIntStateOf(0) }
    val currentPolicy by rememberUpdatedState(unmountPolicy)
    // Detached scope for CONTINUE_ON_UNMOUNT commits: same dispatcher
    // as the composition scope, but its own supervisor job, so leaving
    // composition (which cancels rememberCoroutineScope) does not
    // cancel the mutation. A failing commit cannot cancel siblings:
    // commitMutationDisposable already routes failures to onError.
    val detachedScope = remember(scope) {
        CoroutineScope(scope.coroutineContext + SupervisorJob())
    }
    // In-flight commit handles, for CANCEL_ON_UNMOUNT disposal. Only
    // commits made under that policy are tracked: CONTINUE commits
    // must survive unmount untouched.
    val cancellableCommits = remember(mutation) { mutableSetOf<Disposable>() }

    DisposableEffect(environment, mutation) {
        onDispose {
            // Copy first: disposing settles, which removes from the set.
            cancellableCommits.toList().forEach { it.dispose() }
            cancellableCommits.clear()
        }
    }

    val commitWithDisposable: (MutationConfig<TData>) -> Disposable =
        remember(environment, mutation, scope, detachedScope) {
            { config ->
                inFlightCount++
                val policyAtCommit = currentPolicy
                var settled = false
                var handle: Disposable? = null
                fun settle() {
                    if (!settled) {
                        settled = true
                        inFlightCount--
                        handle?.let { cancellableCommits.remove(it) }
                    }
                }
                // Loop8: both completion callbacks are invoked from
                // the single onCompletedWithErrors slot so an
                // exception in onCompleted neither skips
                // onCompletedWithErrors nor is routed to onError by
                // the runtime's catch block; the guard makes the
                // error wrapper rethrow the callback's own failure.
                val callbackGuard = CallbackGuard()
                val disposable = commitMutationDisposable(
                    environment = environment,
                    scope = if (policyAtCommit == MutationUnmountPolicy.CONTINUE_ON_UNMOUNT) {
                        detachedScope
                    } else {
                        // Supervisor child: unmount still cancels the
                        // commit, callback exceptions go to the
                        // exception handler (loop8).
                        scope.supervisorChildScope()
                    },
                    mutation = mutation,
                    variables = config.variables,
                    optimisticResponse = config.optimisticResponse,
                    optimisticUpdater = config.optimisticUpdater,
                    updater = config.updater,
                    onCompleted = null,
                    onError = { error ->
                        if (callbackGuard.isOwnFailure(error)) throw error
                        settle()
                        config.onError?.invoke(error)
                    },
                    onCompletedWithErrors = { data, errors ->
                        settle()
                        var failure: Throwable? = null
                        try {
                            callbackGuard.invoke { config.onCompleted?.invoke(data) }
                        } catch (t: Throwable) {
                            failure = t
                        }
                        try {
                            callbackGuard.invoke {
                                config.onCompletedWithErrors?.invoke(data, errors)
                            }
                        } catch (t: Throwable) {
                            if (failure == null) failure = t
                        }
                        failure?.let { throw it }
                    },
                )
                val commitHandle = Disposable {
                    disposable.dispose()
                    settle()
                }
                handle = commitHandle
                if (policyAtCommit == MutationUnmountPolicy.CANCEL_ON_UNMOUNT) {
                    cancellableCommits.add(commitHandle)
                }
                commitHandle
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
