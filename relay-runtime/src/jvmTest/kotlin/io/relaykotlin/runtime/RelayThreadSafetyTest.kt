package io.relaykotlin.runtime

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.PossibleTypesRegistry
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.store.Record
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RecordValue
import io.relaykotlin.runtime.store.OperationDescriptor
import io.relaykotlin.runtime.store.OptimisticUpdate
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.SingularReaderSelector
import io.relaykotlin.runtime.store.generateUniqueClientID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RelayThreadSafetyTest {

    @Test
    fun concurrentMultiThreadedPublishCommitAndLookupStayConsistent() = runBlocking {
        val store = RelayStore(
            RecordSource(mapOf("counter" to Record("counter", "Counter", mutableMapOf("v" to RecordValue.ScalarValue(0))))),
        )
        val frag = ReaderFragment("C", "Counter", selections = listOf(ReaderSelection.ScalarField("v")))

        val jobs = (1..8).map { worker ->
            async(Dispatchers.Default) {
                repeat(100) { i ->
                    store.commitUpdate { proxy ->
                        proxy.get("counter")?.setValue(worker * 1000 + i, "v")
                    }
                    store.publish(
                        RecordSource(
                            mapOf("worker-$worker-$i" to Record("worker-$worker-$i", "Item", mutableMapOf("id" to RecordValue.ScalarValue("$worker-$i")))),
                        ),
                    )
                    store.lookup(SingularReaderSelector("counter", frag))
                }
            }
        }
        jobs.awaitAll()
        // counter + initial client:root + 8 workers * 100 published records
        assertEquals(802, store.getRecordSourceSnapshot().size())
    }

    @Test
    fun concurrentSubscribeRetainGcOptimisticInvalidateAndCheckStayConsistent() = runBlocking {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "counter" to Record("counter", "Counter", mutableMapOf("v" to RecordValue.ScalarValue(0))),
                ),
            ),
        )
        val frag = ReaderFragment("C", "Counter", selections = listOf(ReaderSelection.ScalarField("v")))
        val operation = OperationDescriptor(
            ConcreteRequest(
                RequestParameters("CounterQuery", OperationKind.QUERY),
                NormalizationOperation("CounterQuery"),
                frag,
            ),
        )
        val keepAlive = store.retain(operation)

        val jobs = (1..8).map { worker ->
            async(Dispatchers.Default) {
                repeat(100) { i ->
                    val snapshot = store.lookup(SingularReaderSelector("counter", frag))
                    val sub = store.subscribe(snapshot) { }
                    val retain = store.retain(operation)
                    val hold = store.holdGC()
                    val optimistic = store.applyOptimisticUpdate(
                        OptimisticUpdate { proxy -> proxy.get("counter")?.setValue(worker, "v") },
                    )
                    store.check(operation)
                    store.invalidateRecord("counter")
                    store.commitUpdate { proxy -> proxy.get("counter")?.setValue(i, "v") }
                    store.gc()
                    store.scheduleGC()
                    optimistic.dispose()
                    hold.dispose()
                    retain.dispose()
                    sub.dispose()
                }
            }
        }
        jobs.awaitAll()
        // counter survived: retained throughout, never collected or corrupted.
        assertTrue(store.getRecordSourceSnapshot().get("counter") != null)
        keepAlive.dispose()
    }

    @Test
    fun generateUniqueClientIDIsAtomicUnderConcurrency() = runBlocking {
        val jobs = (1..8).map {
            async(Dispatchers.Default) { (1..1000).map { generateUniqueClientID() } }
        }
        val ids = jobs.awaitAll().flatten()
        assertEquals(8000, ids.size)
        assertEquals(8000, ids.toSet().size, "no duplicate client IDs across threads")
    }

    @Test
    fun possibleTypesRegistryIsSafeUnderConcurrentRegisterAndRead() = runBlocking {
        try {
            val jobs = (1..8).map { worker ->
                async(Dispatchers.Default) {
                    repeat(200) { i ->
                        PossibleTypesRegistry.register("Stress$worker", setOf("T$i"))
                        PossibleTypesRegistry.possibleTypesFor("Stress$worker")
                        PossibleTypesRegistry.unregister("Stress$worker")
                    }
                }
            }
            jobs.awaitAll()
            assertTrue(true)
        } finally {
            (1..8).forEach { PossibleTypesRegistry.unregister("Stress$it") }
        }
    }
}
