@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression tests for Compose hooks under concurrent and re-entrant store
 * updates: a late callback for an older snapshot must never overwrite newer
 * data or pair an older snapshot with a newer store version.
 */
class ComposeNotificationOrderingTest {

    private class NoOpApplier : AbstractApplier<Unit>(Unit) {
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private class Headless(private val scope: TestScope) {
        private val frameClock = BroadcastFrameClock()
        private val recomposer = Recomposer(scope.coroutineContext + frameClock)
        private val composition = Composition(NoOpApplier(), recomposer)

        init {
            scope.launch(frameClock) { recomposer.runRecomposeAndApplyChanges() }
        }

        fun setContent(content: @Composable () -> Unit) {
            composition.setContent(content)
            pump()
        }

        fun pump() {
            repeat(5) {
                Snapshot.sendApplyNotifications()
                frameClock.sendFrame(System.nanoTime())
                scope.advanceUntilIdle()
            }
        }

        fun dispose() {
            composition.dispose()
            recomposer.cancel()
            scope.advanceUntilIdle()
        }
    }

    private val userFragment = object : RelayFragment<FragmentRef<String>, String> {
        override val fragment = ReaderFragment(
            "User_name",
            "User",
            selections = listOf(ReaderSelection.ScalarField("name")),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["name"] as String
    }

    private val userClientQuery = object : RelayQuery<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("UserClientQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                "UserClientQuery",
                selections = listOf(NormalizationSelection.ScalarField("status")),
            ),
            fragment = ReaderFragment(
                "UserClientQuery",
                "Query",
                selections = listOf(ReaderSelection.ScalarField("status")),
            ),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["status"] as String
    }

    private fun userSource(name: String, status: String = name): RecordSource = RecordSource(
        mapOf(
            ROOT_ID to Record(
                ROOT_ID,
                "__Root",
                mutableMapOf(
                    "__typename" to RecordValue.ScalarValue("__Root"),
                    "status" to RecordValue.ScalarValue(status),
                ),
            ),
            "user:1" to Record(
                "user:1",
                "User",
                mutableMapOf("name" to RecordValue.ScalarValue(name)),
            ),
        ),
    )

    private fun makeEnv(store: RelayStore): RelayEnvironment = RelayEnvironment(
        network = Network.create(fetchFn = { _, _ -> GraphQLResponse() }),
        store = store,
        normalizationDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun useFragmentDoesNotRegressToStaleDataUnderReentrantUpdate() = runTest {
        val store = RelayStore(userSource("v0"))
        val env = makeEnv(store)
        val userSelector = SingularReaderSelector("user:1", userFragment.fragment)

        // Register a subscriber BEFORE useFragment mounts so its callback runs first on v1.
        var triggered = false
        val triggerSub = store.subscribe(store.lookup(userSelector)) { next ->
            if (!triggered && next.data?.get("name") == "v1") {
                triggered = true
                store.applyOptimisticUpdate(
                    OptimisticUpdate { proxy ->
                        proxy.get("user:1")?.setValue("v2", "name")
                    },
                )
            }
        }

        val ref = DefaultFragmentRef<String>("user:1", mapOf("User_name" to emptyMap()))
        var rendered: String? = null
        val headless = Headless(this)
        headless.setContent {
            RelayEnvironmentProvider(env) {
                rendered = useFragment(userFragment, ref)
            }
        }
        assertEquals("v0", rendered)

        store.publish(userSource("v1"))
        headless.pump()

        assertEquals("v2", store.lookup(userSelector).data?.get("name"))
        assertEquals(
            "v2",
            rendered,
            "useFragment must render latest value v2, not regress to stale v1",
        )
        triggerSub.dispose()
        headless.dispose()
    }

    @Test
    fun useFragmentDoesNotRegressToStaleDataUnderConcurrentPublishAndOptimisticUpdate() = runTest {
        val store = RelayStore(userSource("v0"))
        val env = makeEnv(store)
        val userSelector = SingularReaderSelector("user:1", userFragment.fragment)

        val blockerEnteredV1 = CountDownLatch(1)
        val allowBlockerToProceed = CountDownLatch(1)
        val blockerSub = store.subscribe(store.lookup(userSelector)) { next ->
            if (next.data?.get("name") == "v1") {
                blockerEnteredV1.countDown()
                allowBlockerToProceed.await(5, TimeUnit.SECONDS)
            }
        }

        val ref = DefaultFragmentRef<String>("user:1", mapOf("User_name" to emptyMap()))
        var rendered: String? = null
        val headless = Headless(this)
        headless.setContent {
            RelayEnvironmentProvider(env) {
                rendered = useFragment(userFragment, ref)
            }
        }
        assertEquals("v0", rendered)

        val threadA = thread(name = "compose-publish-v1") {
            store.publish(userSource("v1"))
        }
        assertTrue(blockerEnteredV1.await(5, TimeUnit.SECONDS))

        val threadB = thread(name = "compose-optimistic-v2") {
            store.applyOptimisticUpdate(
                OptimisticUpdate { proxy ->
                    proxy.get("user:1")?.setValue("v2", "name")
                },
            )
        }
        // Wait for Thread B to commit v2 under the store lock.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline && store.lookup(userSelector).data?.get("name") != "v2") {
            Thread.yield()
        }
        assertEquals("v2", store.lookup(userSelector).data?.get("name"))
        // Give Thread B a brief window to deliver v2 before Thread A if unserialized.
        Thread.sleep(150)

        allowBlockerToProceed.countDown()
        threadA.join(5_000)
        threadB.join(5_000)
        assertTrue(!threadA.isAlive && !threadB.isAlive)

        headless.pump()

        assertEquals(
            "v2",
            rendered,
            "useFragment must converge to v2 after concurrent publish(v1) + optimistic(v2)",
        )
        blockerSub.dispose()
        headless.dispose()
    }

    @Test
    fun useClientQueryAndUsePluralFragmentDoNotRegressUnderReentrantUpdate() = runTest {
        val store = RelayStore(userSource("v0", status = "s0"))
        val env = makeEnv(store)
        val userSelector = SingularReaderSelector("user:1", userFragment.fragment)

        var triggered = false
        val triggerSub = store.subscribe(store.lookup(userSelector)) { next ->
            if (!triggered && next.data?.get("name") == "v1") {
                triggered = true
                store.applyOptimisticUpdate(
                    OptimisticUpdate { proxy ->
                        proxy.get("user:1")?.setValue("v2", "name")
                        proxy.getRoot().setValue("s2", "status")
                    },
                )
            }
        }

        val refs = listOf(DefaultFragmentRef<String>("user:1", mapOf("User_name" to emptyMap())))
        var renderedPlural: List<String> = emptyList()
        var renderedClientStatus: String? = null
        val headless = Headless(this)
        headless.setContent {
            RelayEnvironmentProvider(env) {
                renderedPlural = usePluralFragment(userFragment, refs)
                renderedClientStatus = useClientQuery(userClientQuery)
            }
        }
        assertEquals(listOf("v0"), renderedPlural)
        assertEquals("s0", renderedClientStatus)

        store.publish(userSource("v1", status = "s1"))
        headless.pump()

        assertEquals(listOf("v2"), renderedPlural, "usePluralFragment must render v2, not stale v1")
        assertEquals("s2", renderedClientStatus, "useClientQuery must render s2, not stale s1")
        triggerSub.dispose()
        headless.dispose()
    }
}
