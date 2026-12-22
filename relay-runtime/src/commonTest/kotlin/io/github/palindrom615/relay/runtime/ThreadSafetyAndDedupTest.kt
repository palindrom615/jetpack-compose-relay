package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.PossibleTypesRegistry
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Parity item 20: dedup races/cancellation and snapshot immutability.
 * Multi-threaded stress lives in jvmTest `RelayThreadSafetyTest`.
 */
class ThreadSafetyAndDedupTest {

    private fun queryRequest() = ConcreteRequest(
        params = RequestParameters("FeedQuery", OperationKind.QUERY),
        operation = NormalizationOperation(
            "FeedQuery",
            selections = listOf(NormalizationSelection.ScalarField("title")),
        ),
        fragment = ReaderFragment("FeedQuery", "Query", selections = listOf(ReaderSelection.ScalarField("title"))),
    )

    @Test
    fun cancellingDedupLeaderDoesNotCancelOtherAwaiters() = runTest {
        var fetchCount = 0
        val gate = CompletableDeferred<Unit>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetchCount++
                gate.await()
                GraphQLResponse(data = mapOf("title" to "shared"))
            }),
        )
        val req = queryRequest()
        val leader = async { env.execute(req) }
        val follower = async { env.execute(req) }
        testScheduler.advanceUntilIdle()
        assertEquals(1, fetchCount)

        leader.cancel()
        assertFailsWith<CancellationException> { leader.await() }

        gate.complete(Unit)
        assertEquals("shared", follower.await().data?.get("title"))
        assertEquals(1, fetchCount, "shared fetch survived leader cancellation")
    }

    @Test
    fun cancellingDedupFollowerDoesNotCancelLeader() = runTest {
        var fetchCount = 0
        val gate = CompletableDeferred<Unit>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetchCount++
                gate.await()
                GraphQLResponse(data = mapOf("title" to "shared"))
            }),
        )
        val req = queryRequest()
        val leader = async { env.execute(req) }
        val follower = async { env.execute(req) }
        testScheduler.advanceUntilIdle()

        follower.cancel()
        assertFailsWith<CancellationException> { follower.await() }

        gate.complete(Unit)
        assertEquals("shared", leader.await().data?.get("title"))
        assertEquals(1, fetchCount)
    }

    @Test
    fun recordSourceSnapshotIsIsolatedFromStoreBothWays() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "p1" to Record(
                        "p1", "Post",
                        mutableMapOf(
                            "title" to RecordValue.ScalarValue("original"),
                            "__errors" to RecordValue.ScalarValue(
                                mutableMapOf("title" to mutableListOf(mutableMapOf("message" to "e"))),
                            ),
                            "tags" to RecordValue.LinkedRecordListRef(listOf("t1")),
                        ),
                    ),
                ),
            ),
        )

        val snapshot = store.getRecordSourceSnapshot()
        // Mutating the snapshot (incl. nested scalar containers) must not leak.
        val snapRecord = snapshot.get("p1")!!
        snapRecord.setScalar("title", "hacked")
        @Suppress("UNCHECKED_CAST")
        ((snapRecord.getScalar("__errors") as MutableMap<String, Any?>)["title"] as MutableList<Any?>).clear()
        snapshot.delete("p1")
        snapshot.set("evil", Record("evil", "Post"))

        val after = store.getRecordSourceSnapshot()
        assertEquals("original", after.get("p1")?.getScalar("title"))
        @Suppress("UNCHECKED_CAST")
        val errors = after.get("p1")?.getScalar("__errors") as Map<String, List<*>>
        assertEquals(1, errors["title"]?.size)
        assertTrue(after.get("evil") == null)

        // Later store writes must not mutate an earlier snapshot.
        val snapshot2 = store.getBaseRecordSourceSnapshot()
        store.commitUpdate { it.get("p1")?.setValue("updated", "title") }
        assertEquals("original", snapshot2.get("p1")?.getScalar("title"))
        assertEquals("updated", store.getRecordSourceSnapshot().get("p1")?.getScalar("title"))
    }

    @Test
    fun possibleTypesRegistryCopiesOnRegisterAndRead() {
        val types = mutableSetOf("User", "Org")
        PossibleTypesRegistry.register("Actor20", types)
        try {
            types.add("Bot")
            assertEquals(setOf("User", "Org"), PossibleTypesRegistry.possibleTypesFor("Actor20"))
            val read = PossibleTypesRegistry.possibleTypesFor("Actor20")
            @Suppress("UNCHECKED_CAST")
            (read as? MutableSet<String>)?.add("Bot")
            assertEquals(setOf("User", "Org"), PossibleTypesRegistry.possibleTypesFor("Actor20"))
        } finally {
            PossibleTypesRegistry.unregister("Actor20")
        }
    }
}
