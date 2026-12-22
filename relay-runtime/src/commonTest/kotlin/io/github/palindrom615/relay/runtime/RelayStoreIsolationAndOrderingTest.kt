package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression tests for the two audit defects in [RelayStore]:
 * 1. Constructor ownership isolation: mutating the caller's `initialSource`
 *    after constructing `RelayStore(initialSource)` must not silently mutate
 *    store state without locking, bumping version, or notifying subscribers.
 * 2. Causal notification ordering: re-entrant updates triggered inside a
 *    subscriber callback must never cause another subscriber to observe
 *    snapshots out of order (newer snapshot overwritten by an older one).
 */
class RelayStoreIsolationAndOrderingTest {

    private val userFragment = ReaderFragment(
        "User_fields",
        "User",
        selections = listOf(
            ReaderSelection.ScalarField("name"),
            ReaderSelection.ScalarField("tags"),
        ),
    )
    private val userSelector = SingularReaderSelector("user:1", userFragment)

    private fun userNameSource(name: String): RecordSource = RecordSource(
        mapOf(
            "user:1" to Record(
                "user:1",
                "User",
                mutableMapOf("name" to RecordValue.ScalarValue(name)),
            ),
        ),
    )

    @Test
    fun constructorDeepCopiesInitialSourceAndIsolatesExternalMutations() {
        val originalTags = mutableListOf<Any?>("a", "b")
        val initialSource = RecordSource(
            mapOf(
                "user:1" to Record(
                    "user:1",
                    "User",
                    mutableMapOf(
                        "name" to RecordValue.ScalarValue("Alice"),
                        "tags" to RecordValue.ScalarValue(originalTags),
                    ),
                ),
            ),
        )
        val store = RelayStore(initialSource)

        // Mutate the caller's RecordSource after store construction.
        initialSource.get("user:1")?.setScalar("name", "Hacked")
        @Suppress("UNCHECKED_CAST")
        (initialSource.get("user:1")?.getScalar("tags") as? MutableList<Any?>)?.add("injected")
        originalTags.add("direct-list-mutation")
        initialSource.set(
            "user:2",
            Record("user:2", "User", mutableMapOf("name" to RecordValue.ScalarValue("Ghost"))),
        )
        initialSource.delete("user:1")

        // Store state must remain completely unaffected.
        val snap = store.lookup(userSelector)
        assertEquals("Alice", snap.data?.get("name"), "scalar mutation on initialSource leaked into store")
        assertEquals(listOf("a", "b"), snap.data?.get("tags"), "collection mutation on initialSource leaked into store")
        val fullSnapshot = store.getRecordSourceSnapshot()
        assertFalse(fullSnapshot.has("user:2"), "new record added to initialSource leaked into store")
        assertFalse(fullSnapshot.isDeleted("user:1"), "delete on initialSource leaked into store")

        // Conversely, mutating the store must not mutate initialSource.
        store.commitUpdate { proxy ->
            proxy.get("user:1")?.setValue("Bob", "name")
        }
        assertTrue(initialSource.isDeleted("user:1"), "store commit must not mutate caller's initialSource")
        assertEquals("Bob", store.lookup(userSelector).data?.get("name"))
    }

    @Test
    fun reentrantOptimisticUpdateInsideSubscriberDeliversNotificationsInCausalOrder() {
        val store = RelayStore(userNameSource("v0"))
        val initial = store.lookup(userSelector)

        val sub1Observed = mutableListOf<String?>()
        val sub2Observed = mutableListOf<String?>()
        var triggered = false

        store.subscribe(initial) { next ->
            val name = next.data?.get("name") as String?
            sub1Observed.add(name)
            if (!triggered && name == "v1") {
                triggered = true
                store.applyOptimisticUpdate(
                    OptimisticUpdate { proxy ->
                        proxy.get("user:1")?.setValue("v2", "name")
                    },
                )
            }
        }
        store.subscribe(initial) { next ->
            sub2Observed.add(next.data?.get("name") as String?)
        }

        store.publish(userNameSource("v1"))

        assertEquals<List<String?>>(listOf("v1", "v2"), sub1Observed, "sub1 must observe v1 then v2")
        assertEquals<List<String?>>(listOf("v1", "v2"), sub2Observed, "sub2 must observe v1 then v2, never stale v1 after v2")
        assertEquals("v2", store.lookup(userSelector).data?.get("name"))
    }

    @Test
    fun reentrantPublishReplacingOptimisticDeliversNotificationsInCausalOrder() {
        val store = RelayStore(userNameSource("v0"))
        val optimistic = OptimisticUpdate { proxy ->
            proxy.get("user:1")?.setValue("v1", "name")
        }

        val initial = store.lookup(userSelector)
        val sub1Observed = mutableListOf<String?>()
        val sub2Observed = mutableListOf<String?>()
        var triggered = false

        store.subscribe(initial) { next ->
            val name = next.data?.get("name") as String?
            sub1Observed.add(name)
            if (!triggered && name == "v1") {
                triggered = true
                store.publishReplacingOptimistic(optimistic, userNameSource("v2"))
            }
        }
        store.subscribe(initial) { next ->
            sub2Observed.add(next.data?.get("name") as String?)
        }

        // Apply optimistic layer -> triggers v1; inside sub1, replace it with server payload v2.
        store.applyOptimisticUpdate(optimistic)

        assertEquals<List<String?>>(listOf("v1", "v2"), sub1Observed, "sub1 must observe v1 then v2")
        assertEquals<List<String?>>(listOf("v1", "v2"), sub2Observed, "sub2 must observe v1 then v2")
        assertEquals("v2", store.lookup(userSelector).data?.get("name"))
    }

    @Test
    fun disposingSubscriberDuringNotificationSuppressesQueuedDelivery() {
        val store = RelayStore(userNameSource("v0"))
        val initial = store.lookup(userSelector)

        val sub2Observed = mutableListOf<String?>()
        var sub2Disposable: Disposable? = null

        store.subscribe(initial) {
            sub2Disposable?.dispose()
        }
        sub2Disposable = store.subscribe(initial) { next ->
            sub2Observed.add(next.data?.get("name") as String?)
        }

        store.publish(userNameSource("v1"))

        assertEquals(emptyList<String?>(), sub2Observed, "disposed subscriber must not receive queued notifications")
    }
}
