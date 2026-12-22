package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Deterministic multi-threaded regression tests for subscriber notification
 * ordering in [RelayStore].
 */
class RelayStoreConcurrentOrderingTest {

    private val userFragment = ReaderFragment(
        "User_name",
        "User",
        selections = listOf(ReaderSelection.ScalarField("name")),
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

    private fun awaitStoreValue(store: RelayStore, expected: String, timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (store.lookup(userSelector).data?.get("name") == expected) return true
            Thread.yield()
        }
        return false
    }

    @Test
    fun concurrentPublishAndOptimisticUpdateDeliverNotificationsInOrder() {
        val store = RelayStore(userNameSource("v0"))
        val initial = store.lookup(userSelector)

        val blockerEnteredV1 = CountDownLatch(1)
        val allowBlockerToProceed = CountDownLatch(1)
        val observerSawV2 = CountDownLatch(1)
        val observed = Collections.synchronizedList(mutableListOf<String?>())

        store.subscribe(initial) { next ->
            if (next.data?.get("name") == "v1") {
                blockerEnteredV1.countDown()
                allowBlockerToProceed.await(5, TimeUnit.SECONDS)
            }
        }
        store.subscribe(initial) { next ->
            val name = next.data?.get("name") as String?
            observed.add(name)
            if (name == "v2") observerSawV2.countDown()
        }

        // Thread A publishes v1 and pauses inside blockerSub before observerSub gets v1.
        val threadA = thread(name = "publisher-v1") {
            store.publish(userNameSource("v1"))
        }
        assertTrue(blockerEnteredV1.await(5, TimeUnit.SECONDS), "Thread A did not enter blocker callback")

        // Thread B commits v2 via optimistic update while Thread A is mid-delivery of v1.
        val threadB = thread(name = "optimistic-v2") {
            store.applyOptimisticUpdate(
                OptimisticUpdate { proxy ->
                    proxy.get("user:1")?.setValue("v2", "name")
                },
            )
        }
        assertTrue(awaitStoreValue(store, "v2"), "Thread B did not commit v2 to store")

        // Give Thread B a brief window to race ahead if delivery is unserialized.
        observerSawV2.await(150, TimeUnit.MILLISECONDS)

        // Release Thread A and wait for both threads to finish.
        allowBlockerToProceed.countDown()
        threadA.join(5_000)
        threadB.join(5_000)
        assertTrue(!threadA.isAlive && !threadB.isAlive, "worker threads must complete without deadlock")

        assertEquals(
            listOf<String?>("v1", "v2"),
            observed.toList(),
            "observer must receive v1 before v2, never stale v1 overwriting v2",
        )
        assertEquals("v2", store.lookup(userSelector).data?.get("name"))
    }

    @Test
    fun concurrentOptimisticUpdatesDeliverNotificationsInOrder() {
        val store = RelayStore(userNameSource("v0"))
        val initial = store.lookup(userSelector)

        val blockerEnteredV1 = CountDownLatch(1)
        val allowBlockerToProceed = CountDownLatch(1)
        val observerSawV2 = CountDownLatch(1)
        val observed = Collections.synchronizedList(mutableListOf<String?>())

        store.subscribe(initial) { next ->
            if (next.data?.get("name") == "v1") {
                blockerEnteredV1.countDown()
                allowBlockerToProceed.await(5, TimeUnit.SECONDS)
            }
        }
        store.subscribe(initial) { next ->
            val name = next.data?.get("name") as String?
            observed.add(name)
            if (name == "v2") observerSawV2.countDown()
        }

        val threadA = thread(name = "opt-v1") {
            store.applyOptimisticUpdate(
                OptimisticUpdate { proxy -> proxy.get("user:1")?.setValue("v1", "name") },
            )
        }
        assertTrue(blockerEnteredV1.await(5, TimeUnit.SECONDS))

        val threadB = thread(name = "opt-v2") {
            store.applyOptimisticUpdate(
                OptimisticUpdate { proxy -> proxy.get("user:1")?.setValue("v2", "name") },
            )
        }
        assertTrue(awaitStoreValue(store, "v2"))
        observerSawV2.await(150, TimeUnit.MILLISECONDS)

        allowBlockerToProceed.countDown()
        threadA.join(5_000)
        threadB.join(5_000)
        assertTrue(!threadA.isAlive && !threadB.isAlive, "worker threads must complete without deadlock")

        assertEquals(
            listOf<String?>("v1", "v2"),
            observed.toList(),
            "concurrent optimistic updates must notify in causal order",
        )
    }

    @Test
    fun concurrentMixedWritersAlwaysConvergeSubscribersToLatestState() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "user:1" to Record(
                        "user:1",
                        "User",
                        mutableMapOf("name" to RecordValue.ScalarValue("init")),
                    ),
                ),
            ),
        )
        val initial = store.lookup(userSelector)
        val subscriberLastValues = Array(4) { Collections.synchronizedList(mutableListOf<String?>()) }
        val disposables = subscriberLastValues.map { list ->
            store.subscribe(initial) { next ->
                // Small jitter to maximize interleaving if callbacks aren't serialized.
                Thread.yield()
                list.add(next.data?.get("name") as String?)
            }
        }

        val seq = AtomicInteger(0)
        val startGate = CountDownLatch(1)
        val workers = (1..6).map { workerId ->
            thread(name = "mixed-writer-$workerId") {
                startGate.await(5, TimeUnit.SECONDS)
                repeat(40) { step ->
                    val tag = "w$workerId-s$step-#${seq.incrementAndGet()}"
                    when ((workerId + step) % 4) {
                        0 -> store.publish(userNameSource(tag))
                        1 -> store.commitUpdate { proxy -> proxy.get("user:1")?.setValue(tag, "name") }
                        2 -> {
                            val d = store.applyOptimisticUpdate(
                                OptimisticUpdate { proxy -> proxy.get("user:1")?.setValue(tag, "name") },
                            )
                            d.dispose()
                        }
                        else -> {
                            val opt = OptimisticUpdate { proxy ->
                                proxy.get("user:1")?.setValue("$tag-opt", "name")
                            }
                            store.applyOptimisticUpdate(opt)
                            store.publishReplacingOptimistic(opt, userNameSource(tag))
                        }
                    }
                }
            }
        }
        startGate.countDown()
        workers.forEach {
            it.join(15_000)
            assertTrue(!it.isAlive, "worker ${it.name} must finish without deadlock")
        }

        val finalValue = store.lookup(userSelector).data?.get("name") as String?
        for ((index, list) in subscriberLastValues.withIndex()) {
            assertEquals(
                finalValue,
                list.lastOrNull(),
                "subscriber #$index ended on stale value ${list.lastOrNull()} instead of store's $finalValue",
            )
            // All subscribers must observe the exact same sequence of values.
            assertEquals(
                subscriberLastValues[0],
                list,
                "subscriber #$index observed a different sequence than subscriber #0",
            )
        }
        disposables.forEach { it.dispose() }
    }
}
