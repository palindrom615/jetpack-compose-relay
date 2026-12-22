package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.OperationTracker
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ported from Meta Relay `RelayOperationTracker-test.js` & concurrent store edge cases.
 */
class RelayOperationTrackerAndStoreTest {

    private fun op(name: String) = OperationDescriptor(
        ConcreteRequest(
            params = RequestParameters(name, OperationKind.QUERY),
            operation = NormalizationOperation(name),
            fragment = ReaderFragment(name, "Query"),
        ),
    )

    @Test
    fun operationTrackerTracksMultiplePendingOperationsPerOwner() {
        val tracker = OperationTracker()
        val owner1 = op("FeedQuery")
        val owner2 = op("ProfileQuery")
        val mut1 = op("LikeMutation")
        val mut2 = op("CommentMutation")

        assertFalse(tracker.isPending(owner1))
        val flow1 = tracker.getPendingOperationsAffectingOwner(owner1)
        assertTrue(flow1.value.isEmpty())

        tracker.update(mut1, setOf(owner1, owner2))
        tracker.update(mut2, setOf(owner1))

        assertTrue(tracker.isPending(owner1))
        assertTrue(tracker.isPending(owner2))
        assertEquals(setOf(mut1, mut2), flow1.value)

        tracker.complete(mut1)
        assertTrue(tracker.isPending(owner1))
        assertFalse(tracker.isPending(owner2))
        assertEquals(setOf(mut2), flow1.value)

        tracker.complete(mut2)
        assertFalse(tracker.isPending(owner1))
        assertTrue(flow1.value.isEmpty())
    }

    @Test
    fun multipleSubscribersWhereOneUnsubscribesAndLinkedRecordDeletionNotifies() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("post" to RecordValue.LinkedRecordRef("p1"))),
                    "p1" to Record("p1", "Post", mutableMapOf("title" to RecordValue.ScalarValue("Initial"))),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "RootPost",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "post",
                    selections = listOf(ReaderSelection.ScalarField("title")),
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, frag))
        var sub1Calls = 0
        var sub2Calls = 0
        var lastPostData: Any? = "unset"

        val d1 = store.subscribe(snap) { sub1Calls++ }
        val d2 = store.subscribe(snap) { next ->
            sub2Calls++
            lastPostData = next.data?.get("post")
        }

        d1.dispose()

        // Delete linked record p1 -> sub2 must be notified with post=null, sub1 must NOT fire
        store.commitUpdate { proxy -> proxy.delete("p1") }
        assertEquals(0, sub1Calls)
        assertEquals(1, sub2Calls)
        assertNull(lastPostData)
        d2.dispose()
    }

    @Test
    fun concurrentOptimisticMutationsOneFailsOneCommits() {
        val store = RelayStore(
            RecordSource(
                mapOf("p1" to Record("p1", "Post", mutableMapOf("count" to RecordValue.ScalarValue(0)))),
            ),
        )
        val frag = ReaderFragment("PostCount", "Post", selections = listOf(ReaderSelection.ScalarField("count")))

        val optA = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            val cur = proxy.get("p1")?.getValue("count") as Int
            proxy.get("p1")?.setValue(cur + 10, "count")
        })
        val optB = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            val cur = proxy.get("p1")?.getValue("count") as Int
            proxy.get("p1")?.setValue(cur + 1, "count")
        })
        assertEquals(11, store.lookup(SingularReaderSelector("p1", frag)).data?.get("count"))

        // Mutation A fails -> rolls back; Mutation B commits server value 1
        optA.dispose()
        assertEquals(1, store.lookup(SingularReaderSelector("p1", frag)).data?.get("count"))

        optB.dispose()
        store.commitUpdate { proxy -> proxy.get("p1")?.setValue(1, "count") }
        assertEquals(1, store.lookup(SingularReaderSelector("p1", frag)).data?.get("count"))
    }
}
