package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Parity item 19: OperationTracker / RelayPublishQueue / QueryResponseCache
 * are wired into the environment/store execution path (not standalone).
 */
class TrackerPublishQueueCacheIntegrationTest {

    private fun request(name: String, kind: OperationKind) = ConcreteRequest(
        params = RequestParameters(name, kind),
        operation = NormalizationOperation(name, selections = listOf(NormalizationSelection.ScalarField("title"))),
        fragment = ReaderFragment(name, "Query", selections = listOf(ReaderSelection.ScalarField("title"))),
    )

    @Test
    fun operationTrackerTracksInFlightMutationAffectingRetainedOwner() = runTest {
        val gate = CompletableDeferred<Unit>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                gate.await()
                GraphQLResponse(data = mapOf("title" to "done"))
            }),
        )
        val owner = OperationDescriptor(request("FeedQuery", OperationKind.QUERY))
        val retain = env.store.retain(owner)
        assertFalse(env.operationTracker.isPending(owner))

        val mutation = async { env.executeMutation(request("LikeMutation", OperationKind.MUTATION)) }
        testScheduler.advanceUntilIdle()

        assertTrue(env.operationTracker.isPending(owner), "retained owner sees pending mutation")
        val pending = env.operationTracker.getPendingOperationsAffectingOwner(owner).value
        assertEquals(listOf("LikeMutation"), pending.map { it.request.params.name })

        gate.complete(Unit)
        mutation.await()
        assertFalse(env.operationTracker.isPending(owner), "completed mutation clears pending")
        retain.dispose()
    }

    @Test
    fun operationTrackerTracksSubscriptionUntilCancelled() = runTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flow {
                        emit(GraphQLResponse(data = mapOf("title" to "live")))
                        awaitCancellation()
                    }
                },
            ),
        )
        val owner = OperationDescriptor(request("FeedQuery", OperationKind.QUERY))
        val retain = env.store.retain(owner)

        val sub = async {
            env.executeSubscription(request("LiveSub", OperationKind.SUBSCRIPTION)).collect { }
        }
        testScheduler.advanceUntilIdle()
        assertTrue(env.operationTracker.isPending(owner))

        sub.cancel()
        testScheduler.advanceUntilIdle()
        assertFalse(env.operationTracker.isPending(owner), "cancelled subscription clears pending")
        retain.dispose()
    }

    @Test
    fun publishQueueBatchesStagedWorksIntoOneNotification() {
        val store = RelayStore(
            RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("step" to RecordValue.ScalarValue(0))))),
        )
        val frag = ReaderFragment("U", "User", selections = listOf(ReaderSelection.ScalarField("step")))
        val observed = mutableListOf<Int>()
        val sub = store.subscribe(store.lookup(SingularReaderSelector("u1", frag))) { next ->
            observed.add(next.data?.get("step") as Int)
        }

        store.publishQueue.commitUpdate { it.get("u1")?.setValue(1, "step") }
        store.publishQueue.commitSource(
            RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("step" to RecordValue.ScalarValue(5))))),
        )
        store.publishQueue.commitUpdate { proxy ->
            val cur = proxy.get("u1")?.getValue("step") as Int
            proxy.get("u1")?.setValue(cur + 1, "step")
        }
        assertEquals(emptyList(), observed, "staged works are not visible before run()")

        store.publishQueue.run()
        assertEquals(listOf(6), observed, "one notification with the batch's final state")
        sub.dispose()
    }

    @Test
    fun reentrantCommitUpdateIsDeferredUntilBatchNotificationsFinish() {
        val store = RelayStore(
            RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("step" to RecordValue.ScalarValue(0))))),
        )
        val frag = ReaderFragment("U", "User", selections = listOf(ReaderSelection.ScalarField("step")))
        val observed = mutableListOf<Int>()
        var stepSeenInsideCallback: Any? = null
        val sub = store.subscribe(store.lookup(SingularReaderSelector("u1", frag))) { next ->
            val v = next.data?.get("step") as Int
            observed.add(v)
            if (v == 2) {
                store.commitUpdate { it.get("u1")?.setValue(3, "step") }
                // Deferred: not yet applied while this notification runs.
                stepSeenInsideCallback = store.lookup(SingularReaderSelector("u1", frag)).data?.get("step")
            }
        }

        store.commitUpdate { it.get("u1")?.setValue(2, "step") }
        assertEquals(listOf(2, 3), observed)
        assertEquals(2, stepSeenInsideCallback)
        assertEquals(3, store.lookup(SingularReaderSelector("u1", frag)).data?.get("step"))
        sub.dispose()
    }

    @Test
    fun throwingWorkInBatchKeepsAppliedWorksAndRequeuesRest() {
        val store = RelayStore(
            RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("step" to RecordValue.ScalarValue(0))))),
        )
        val frag = ReaderFragment("U", "User", selections = listOf(ReaderSelection.ScalarField("step")))

        store.publishQueue.commitUpdate { it.get("u1")?.setValue(1, "step") }
        store.publishQueue.commitUpdate { error("boom") }
        store.publishQueue.commitUpdate { it.get("u1")?.setValue(9, "step") }

        assertFailsWith<IllegalStateException> { store.publishQueue.run() }
        assertEquals(1, store.lookup(SingularReaderSelector("u1", frag)).data?.get("step"))

        store.publishQueue.run()
        assertEquals(9, store.lookup(SingularReaderSelector("u1", frag)).data?.get("step"))
    }

    @Test
    fun queryResponseCacheServesFreshHitsAndExpiresByTtl() = runTest {
        var now = 1_000L
        var fetchCount = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetchCount++
                GraphQLResponse(data = mapOf("title" to "fetch-$fetchCount"))
            }),
            queryResponseCache = QueryResponseCache(size = 10, ttlMs = 500L, clock = { now }),
        )
        val query = request("FeedQuery", OperationKind.QUERY)

        assertEquals("fetch-1", env.execute(query).data?.get("title"))
        assertEquals("fetch-1", env.execute(query).data?.get("title"), "fresh cache hit, no network")
        assertEquals(1, fetchCount)
        // Cached response is published to the store.
        assertEquals("fetch-1", env.store.getRecordSourceSnapshot().get(ROOT_ID)?.getScalar("title"))

        now += 501L
        assertEquals("fetch-2", env.execute(query).data?.get("title"), "expired entry refetches")
        assertEquals(2, fetchCount)

        assertEquals("fetch-3", env.execute(query, mapOf("first" to 5)).data?.get("title"))
        assertEquals(3, fetchCount, "different variables miss the cache")
    }

    @Test
    fun queryResponseCacheNeverCachesMutationsOrErrors() = runTest {
        var fetchCount = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, _ ->
                fetchCount++
                if (params.name == "BadQuery") {
                    GraphQLResponse(
                        data = mapOf("title" to "partial"),
                        errors = listOf(GraphQLError("nope")),
                    )
                } else {
                    GraphQLResponse(data = mapOf("title" to "m$fetchCount"))
                }
            }),
            queryResponseCache = QueryResponseCache(size = 10, ttlMs = 60_000L, clock = { 0L }),
        )

        val mutation = request("LikeMutation", OperationKind.MUTATION)
        env.executeMutation(mutation)
        env.executeMutation(mutation)
        assertEquals(2, fetchCount, "mutations always hit the network")

        val bad = request("BadQuery", OperationKind.QUERY)
        // Default DELIVER (loop6 L6-10): partial data + errors are
        // delivered, not thrown — and still never cached, so the
        // second execute hits the network again.
        val first = env.execute(bad)
        assertEquals("partial", first.data?.get("title"))
        assertEquals(listOf("nope"), first.errors?.map { it.message })
        val second = env.execute(bad)
        assertEquals(listOf("nope"), second.errors?.map { it.message })
        assertEquals(4, fetchCount, "error responses are not cached")
    }

    @Test
    fun queryResponseCacheDefaultClockIsRealWallClock() {
        val cache = QueryResponseCache(size = 10, ttlMs = 60_000L)
        cache.set("Q", emptyMap(), GraphQLResponse(data = mapOf("title" to "x")))
        assertNotNull(cache.get("Q"), "immediate hit with the default (real) clock")

        val expired = QueryResponseCache(size = 10, ttlMs = -1L)
        expired.set("Q", emptyMap(), GraphQLResponse(data = mapOf("title" to "x")))
        assertNull(expired.get("Q"), "negative TTL is already expired under a real clock")
    }
}
