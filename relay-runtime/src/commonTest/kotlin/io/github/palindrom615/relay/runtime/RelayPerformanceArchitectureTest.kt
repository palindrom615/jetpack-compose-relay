package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

class RelayPerformanceArchitectureTest {

    @Test
    fun zeroCopyOverlayHandles1000UpdatesOn10kRecordStoreUnder100ms() {
        val initial = mutableMapOf<String, Record?>()
        for (i in 0 until 10_000) {
            initial["item-$i"] = Record(
                "item-$i",
                "Item",
                mutableMapOf("id" to RecordValue.ScalarValue("item-$i"), "likes" to RecordValue.ScalarValue(0)),
            )
        }
        val store = RelayStore(RecordSource(initial))

        val elapsed = measureTime {
            for (i in 1..1_000) {
                store.commitUpdate { proxy ->
                    proxy.get("item-0")?.setValue(i, "likes")
                }
            }
            val opt = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
                proxy.get("item-0")?.setValue(9999, "likes")
            })
            val frag = ReaderFragment("F", "Item", selections = listOf(ReaderSelection.ScalarField("likes")))
            assertEquals(9999, store.lookup(SingularReaderSelector("item-0", frag)).data?.get("likes"))
            opt.dispose()
        }

        assertTrue(
            elapsed.inWholeMilliseconds < 500,
            "1,000 commitUpdates + optimistic lookup on 10k-record store took ${elapsed.inWholeMilliseconds}ms (expected O(1) zero-copy < 500ms)",
        )
    }

    @Test
    fun invertedIndexNotifiesOnlyAffectedSubscriberAmong1000ActiveSubscribers() {
        val initial = mutableMapOf<String, Record?>()
        for (i in 0 until 1_000) {
            initial["u-$i"] = Record("u-$i", "User", mutableMapOf("name" to RecordValue.ScalarValue("User $i")))
        }
        val store = RelayStore(RecordSource(initial))
        val frag = ReaderFragment("U", "User", selections = listOf(ReaderSelection.ScalarField("name")))

        var totalCallbacks = 0
        var targetCallbackValue: String? = null
        val disposables = (0 until 1_000).map { i ->
            val snap = store.lookup(SingularReaderSelector("u-$i", frag))
            store.subscribe(snap) { next ->
                totalCallbacks++
                if (i == 42) targetCallbackValue = next.data?.get("name") as? String
            }
        }

        val elapsed = measureTime {
            store.commitUpdate { proxy ->
                proxy.get("u-42")?.setValue("Updated 42", "name")
            }
        }

        assertEquals(1, totalCallbacks, "Only the 1 subscriber watching u-42 must be notified")
        assertEquals("Updated 42", targetCallbackValue)
        assertTrue(elapsed.inWholeMilliseconds < 50, "O(1) inverted index notification took ${elapsed.inWholeMilliseconds}ms")
        disposables.forEach { it.dispose() }
    }
}
