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
import io.github.palindrom615.relay.runtime.store.GcScheduler
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Parity item 18: GC scheduling, release buffer, subscriber/optimistic/in-flight protection. */
class GcSchedulingProtectionTest {

    private fun operation(name: String, field: String): OperationDescriptor =
        OperationDescriptor(
            ConcreteRequest(
                params = RequestParameters(name, OperationKind.QUERY),
                operation = NormalizationOperation(
                    name,
                    selections = listOf(
                        NormalizationSelection.LinkedField(
                            name = field,
                            concreteType = "User",
                            selections = listOf(NormalizationSelection.ScalarField("id")),
                        ),
                    ),
                ),
                fragment = ReaderFragment(
                    name, "Query",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = field,
                            concreteType = "User",
                            selections = listOf(ReaderSelection.ScalarField("id")),
                        ),
                    ),
                ),
            ),
        )

    private fun sourceWith(vararg users: Pair<String, String>): RecordSource {
        val records = mutableMapOf<String, Record>(
            ROOT_ID to Record(
                ROOT_ID, "Query",
                users.associate { (field, id) ->
                    field to RecordValue.LinkedRecordRef(id)
                }.toMutableMap(),
            ),
        )
        for ((_, id) in users) {
            records[id] = Record(
                id, "User",
                mutableMapOf("id" to RecordValue.ScalarValue(id)),
            )
        }
        return RecordSource(records)
    }

    private class ManualScheduler : GcScheduler {
        val tasks = mutableListOf<() -> Unit>()
        override fun schedule(task: () -> Unit) {
            tasks.add(task)
        }
        fun runAll() {
            val pending = tasks.toList()
            tasks.clear()
            pending.forEach { it() }
        }
    }

    @Test
    fun disposeSchedulesGcThroughSchedulerAndHoldDefers() {
        val scheduler = ManualScheduler()
        val store = RelayStore(sourceWith("viewer" to "u1"), gcReleaseBufferSize = 0, gcScheduler = scheduler)
        val retain = store.retain(operation("ViewerQuery", "viewer"))
        retain.dispose()
        assertEquals(1, scheduler.tasks.size, "dispose with empty buffer schedules GC")
        assertTrue(store.getBaseRecordSourceSnapshot().has("u1"), "not collected until scheduled run")
        scheduler.runAll()
        assertFalse(store.getBaseRecordSourceSnapshot().has("u1"))

        // holdGC defers scheduled runs until released.
        val store2 = RelayStore(sourceWith("viewer" to "u1"), gcReleaseBufferSize = 0, gcScheduler = scheduler)
        val hold = store2.holdGC()
        store2.retain(operation("ViewerQuery", "viewer")).dispose()
        assertTrue(scheduler.tasks.isEmpty(), "held: nothing scheduled yet")
        hold.dispose()
        assertEquals(1, scheduler.tasks.size, "releasing the hold schedules the pending GC")
        scheduler.runAll()
        assertFalse(store2.getBaseRecordSourceSnapshot().has("u1"))
    }

    @Test
    fun releaseBufferOverflowSchedulesGcAndProtectsBuffered() {
        val scheduler = ManualScheduler()
        val store = RelayStore(
            sourceWith("viewer" to "u1", "friend" to "u2"),
            gcReleaseBufferSize = 1,
            gcScheduler = scheduler,
        )
        store.retain(operation("ViewerQuery", "viewer")).dispose()
        assertTrue(scheduler.tasks.isEmpty(), "buffered release does not schedule yet")
        store.gc()
        assertTrue(store.getBaseRecordSourceSnapshot().has("u1"), "release buffer protects u1")
        assertFalse(store.getBaseRecordSourceSnapshot().has("u2"), "unretained u2 collected")

        // Releasing a second operation pushes the first out of the buffer.
        store.retain(operation("FriendQuery", "friend")).dispose()
        assertEquals(1, scheduler.tasks.size, "buffer overflow schedules GC")
        scheduler.runAll()
        assertFalse(store.getBaseRecordSourceSnapshot().has("u1"), "evicted from buffer: collected")
    }

    @Test
    fun subscriberSeenRecordsSurviveGcWithoutRetain() {
        val store = RelayStore(sourceWith("viewer" to "u1", "friend" to "u2"))
        val fragment = ReaderFragment(
            "ViewerFrag", "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "viewer",
                    concreteType = "User",
                    selections = listOf(ReaderSelection.ScalarField("id")),
                ),
            ),
        )
        val sub = store.subscribe(
            store.lookup(SingularReaderSelector(ROOT_ID, fragment)),
        ) { }
        store.gc()
        assertTrue(store.getBaseRecordSourceSnapshot().has("u1"), "subscriber protects u1")
        assertFalse(store.getBaseRecordSourceSnapshot().has("u2"), "u2 still collected")
        sub.dispose()
        store.gc()
        assertFalse(store.getBaseRecordSourceSnapshot().has("u1"), "collected after unsubscribe")
    }

    @Test
    fun gcDeferredWhileOptimisticActiveThenRunsOnDrain() {
        val store = RelayStore(sourceWith("viewer" to "u1"))
        val optimistic = store.applyOptimisticUpdate { proxy ->
            proxy.get("u1")?.setValue("optimistic", "name")
        }
        store.gc()
        assertTrue(
            store.getBaseRecordSourceSnapshot().has("u1"),
            "GC deferred while optimistic update active",
        )
        optimistic.dispose()
        assertFalse(
            store.getBaseRecordSourceSnapshot().has("u1"),
            "pending GC runs when optimistic layer drains",
        )
    }

    @Test
    fun inFlightQueryRetainsOperationAndRecentQueryEntersReleaseBuffer() = runTest {
        val gate = CompletableDeferred<GraphQLResponse>()
        val store = RelayStore(gcReleaseBufferSize = 1)
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> gate.await() }),
            store = store,
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val request = operation("ViewerQuery", "viewer").request
        val job = async { env.execute(request) }
        runCurrent()
        // Publish viewer data from another path while the query is in flight,
        // then GC: the in-flight retain must protect it.
        store.commitUpdate { proxy ->
            val user = proxy.create("u1", "User")
            user.setValue("u1", "id")
            proxy.get(ROOT_ID)?.setLinkedRecord(user, "viewer")
        }
        store.gc()
        assertTrue(store.getBaseRecordSourceSnapshot().has("u1"), "in-flight retain protects u1")

        gate.complete(
            GraphQLResponse(data = mapOf("viewer" to mapOf("id" to "u1"))),
        )
        job.await()
        // After completion the query sits in the release buffer (size 1).
        store.gc()
        assertTrue(store.getBaseRecordSourceSnapshot().has("u1"), "release buffer protects recent query")
    }
}
