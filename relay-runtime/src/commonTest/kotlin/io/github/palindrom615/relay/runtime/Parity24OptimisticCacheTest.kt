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
import kotlin.test.assertFailsWith

/**
 * Parity item 24: optimistic overlay is cached (updaters run once per
 * layer/base-change, not per lookup) and apply/dispose notify only
 * subscribers of actually-affected records.
 */
class Parity24OptimisticCacheTest {

    private val nameFrag = ReaderFragment(
        "NameFrag", "User",
        selections = listOf(ReaderSelection.ScalarField("name")),
    )
    private val likesFrag = ReaderFragment(
        "LikesFrag", "Post",
        selections = listOf(ReaderSelection.ScalarField("likes")),
    )
    private val valFrag = ReaderFragment(
        "ValFrag", "Thing",
        selections = listOf(ReaderSelection.ScalarField("val")),
    )

    private fun storeWith(vararg records: Record): RelayStore =
        RelayStore(RecordSource(records.associateBy { it.id }))

    private fun user(id: String, name: String) = Record(
        id, "User",
        mutableMapOf(
            "id" to RecordValue.ScalarValue(id),
            "name" to RecordValue.ScalarValue(name),
        ),
    )

    @Test
    fun updaterRunsOnceAcrossManyLookupsAndOnceAfterBaseWrite() {
        val store = storeWith(
            Record(
                "p1", "Post",
                mutableMapOf("likes" to RecordValue.ScalarValue(1)),
            ),
        )
        var updaterCalls = 0
        val disposable = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            updaterCalls++
            val post = proxy.get("p1")!!
            val base = (post.getValue("likes") as Int)
            post.setValue(base + 1, "likes")
        })
        assertEquals(1, updaterCalls, "apply runs the updater exactly once")
        repeat(50) {
            assertEquals(
                2,
                store.lookup(SingularReaderSelector("p1", likesFrag)).data?.get("likes"),
            )
        }
        store.getRecordSourceSnapshot()
        assertEquals(1, updaterCalls, "cached overlay: lookups do not re-apply updaters")

        // A base write invalidates the cache precisely: next read rebuilds
        // once, observing the new base value; later reads reuse it.
        store.commitUpdate { proxy -> proxy.get("p1")?.setValue(100, "likes") }
        assertEquals(
            101,
            store.lookup(SingularReaderSelector("p1", likesFrag)).data?.get("likes"),
        )
        assertEquals(2, updaterCalls)
        repeat(10) { store.lookup(SingularReaderSelector("p1", likesFrag)) }
        assertEquals(2, updaterCalls)

        disposable.dispose()
        assertEquals(
            100,
            store.lookup(SingularReaderSelector("p1", likesFrag)).data?.get("likes"),
        )
        assertEquals(2, updaterCalls, "dispose does not re-run the removed updater")
    }

    @Test
    fun applyAndDisposeNotifyOnlyAffectedSubscribers() {
        val store = storeWith(user("u1", "One"), user("u2", "Two"), user("u3", "Three"))
        val callbacks = mutableMapOf<String, MutableList<String?>>()
        val disposables = listOf("u1", "u2", "u3").map { id ->
            val snap = store.lookup(SingularReaderSelector(id, nameFrag))
            store.subscribe(snap) { next ->
                callbacks.getOrPut(id) { mutableListOf() }
                    .add(next.data?.get("name") as? String)
            }
        }

        // Updater reads u3 (proxy.get copy) but only changes u2.
        val optimistic = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            proxy.get("u3")?.getValue("name")
            proxy.get("u2")?.setValue("Two (optimistic)", "name")
        })
        assertEquals(emptyList<String?>(), callbacks["u1"].orEmpty())
        assertEquals(listOf<String?>("Two (optimistic)"), callbacks["u2"].orEmpty())
        assertEquals(
            emptyList<String?>(), callbacks["u3"].orEmpty(),
            "read-only touch must not notify",
        )

        optimistic.dispose()
        assertEquals(emptyList<String?>(), callbacks["u1"].orEmpty())
        assertEquals(listOf<String?>("Two (optimistic)", "Two"), callbacks["u2"].orEmpty())
        assertEquals(emptyList<String?>(), callbacks["u3"].orEmpty())
        disposables.forEach { it.dispose() }
    }

    @Test
    fun disposingEarlierLayerReappliesAndNotifiesLaterLayerDependents() {
        val store = storeWith(
            Record("a", "Thing", mutableMapOf("val" to RecordValue.ScalarValue(1))),
            Record("b", "Thing", mutableMapOf("val" to RecordValue.ScalarValue(0))),
        )
        var firstCalls = 0
        var secondCalls = 0
        val first = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            firstCalls++
            proxy.get("a")?.setValue(10, "val")
        })
        val second = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            secondCalls++
            val a = proxy.get("a")?.getValue("val") as Int
            proxy.get("b")?.setValue(a + 1, "val")
        })
        val bValues = mutableListOf<Int?>()
        val sub = store.subscribe(store.lookup(SingularReaderSelector("b", valFrag))) { next ->
            bValues.add(next.data?.get("val") as? Int)
        }
        assertEquals(
            11,
            store.lookup(SingularReaderSelector("b", valFrag)).data?.get("val"),
        )
        assertEquals(1, firstCalls)
        assertEquals(1, secondCalls)

        // Removing the first layer changes what the second layer reads:
        // it re-applies exactly once and its dependent subscriber is
        // notified even though b is only in the second layer's delta.
        first.dispose()
        assertEquals(listOf<Int?>(2), bValues)
        assertEquals(1, firstCalls)
        assertEquals(2, secondCalls)
        repeat(10) { store.lookup(SingularReaderSelector("b", valFrag)) }
        assertEquals(2, secondCalls, "rebuilt overlay is cached again")

        second.dispose()
        assertEquals(listOf<Int?>(2, 0), bValues)
        sub.dispose()
    }

    @Test
    fun throwingUpdaterNeverEntersLayerOrPoisonsCache() {
        val store = storeWith(user("u1", "One"))
        var calls = 0
        assertFailsWith<IllegalStateException> {
            store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
                calls++
                proxy.get("u1")?.setValue("Broken", "name")
                throw IllegalStateException("boom")
            })
        }
        assertEquals(1, calls)
        repeat(5) {
            assertEquals(
                "One",
                store.lookup(SingularReaderSelector("u1", nameFrag)).data?.get("name"),
            )
        }
        assertEquals(1, calls, "throwing updater is not re-applied on reads")
    }
}
