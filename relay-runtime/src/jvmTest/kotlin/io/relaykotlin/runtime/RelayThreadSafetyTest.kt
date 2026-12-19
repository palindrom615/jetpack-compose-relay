package io.relaykotlin.runtime

import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.store.Record
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RecordValue
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
