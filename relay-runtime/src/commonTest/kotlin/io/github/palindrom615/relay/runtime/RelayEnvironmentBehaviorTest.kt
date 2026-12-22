package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Ported from Meta Relay `RelayModernEnvironment-ExecuteMutation-test.js`.
 */
class RelayEnvironmentBehaviorTest {

    private val likeMutation = ConcreteRequest(
        params = RequestParameters("LikePostMutation", OperationKind.MUTATION),
        operation = NormalizationOperation(
            name = "LikePostMutation",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "likePost",
                    concreteType = "Post",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("likes"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment("LikePostMutation", "Mutation"),
    )

    private val postFragment = ReaderFragment(
        name = "PostFragment",
        type = "Post",
        selections = listOf(ReaderSelection.ScalarField("likes")),
    )

    @Test
    fun mutationAppliesOptimisticResponseAndRollsBackOnError() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = RelayStore(
            RecordSource(
                mapOf("p1" to Record("p1", "Post", mutableMapOf("id" to RecordValue.ScalarValue("p1"), "likes" to RecordValue.ScalarValue(5)))),
            ),
        )
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    gate.await()
                    throw IllegalStateException("Network failure")
                },
            ),
            store = store,
        )

        val job = launch {
            assertFailsWith<IllegalStateException> {
                env.executeMutation(
                    request = likeMutation,
                    optimisticResponse = mapOf("likePost" to mapOf("id" to "p1", "likes" to 6)),
                )
            }
        }
        testScheduler.advanceUntilIdle()
        // While in-flight, optimistic response is visible
        assertEquals(6, store.lookup(SingularReaderSelector("p1", postFragment)).data?.get("likes"))

        // Release network error -> optimistic response must roll back to 5
        gate.complete(Unit)
        job.join()
        assertEquals(5, store.lookup(SingularReaderSelector("p1", postFragment)).data?.get("likes"))
    }

    @Test
    fun mutationCommitsServerResponseAndRunsUpdater() = runTest {
        val store = RelayStore(
            RecordSource(
                mapOf("p1" to Record("p1", "Post", mutableMapOf("id" to RecordValue.ScalarValue("p1"), "likes" to RecordValue.ScalarValue(5)))),
            ),
        )
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(data = mapOf("likePost" to mapOf("id" to "p1", "likes" to 10)))
                },
            ),
            store = store,
        )

        env.executeMutation(
            request = likeMutation,
            updater = { proxy, _ ->
                proxy.get("p1")?.setValue(true, "likedByMe")
            },
        )

        assertEquals(10, store.lookup(SingularReaderSelector("p1", postFragment)).data?.get("likes"))
        assertEquals(true, store.getRecordSourceSnapshot().get("p1")?.getScalar("likedByMe"))
    }
}
