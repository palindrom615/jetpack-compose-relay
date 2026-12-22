package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Ported from Meta Relay `RelayModernStore-test.js`.
 */
class RelayStoreBehaviorTest {

    private fun userFragment() = ReaderFragment(
        name = "UserFragment",
        type = "User",
        selections = listOf(
            ReaderSelection.ScalarField("id"),
            ReaderSelection.ScalarField("name"),
        ),
    )

    @Test
    fun subscribeDoesNotFireWhenUnrelatedRecordChanges() {
        val source = RecordSource(
            mapOf(
                "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"), "name" to RecordValue.ScalarValue("Alice"))),
                "u2" to Record("u2", "User", mutableMapOf("id" to RecordValue.ScalarValue("u2"), "name" to RecordValue.ScalarValue("Bob"))),
            ),
        )
        val store = RelayStore(source)
        val snap = store.lookup(SingularReaderSelector("u1", userFragment()))

        var callCount = 0
        val sub = store.subscribe(snap) { callCount++ }

        // Mutate unrelated u2
        store.commitUpdate { proxy ->
            proxy.get("u2")?.setValue("Bobby", "name")
        }
        assertEquals(0, callCount, "Subscriber to u1 must not fire when only u2 changes")

        // Mutate u1
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Alicia", "name")
        }
        assertEquals(1, callCount, "Subscriber to u1 must fire when u1 changes")
        sub.dispose()
    }

    @Test
    fun subscribeDoesNotFireOnNoOpPublish() {
        val source = RecordSource(
            mapOf(
                "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"), "name" to RecordValue.ScalarValue("Alice"))),
            ),
        )
        val store = RelayStore(source)
        val snap = store.lookup(SingularReaderSelector("u1", userFragment()))

        var callCount = 0
        store.subscribe(snap) { callCount++ }

        // Publish identical values
        val same = RecordSource(
            mapOf(
                "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"), "name" to RecordValue.ScalarValue("Alice"))),
            ),
        )
        store.publish(same)
        assertEquals(0, callCount, "No-op publish must not notify subscribers")
    }

    @Test
    fun retainReferenceCountingAndNestedReachabilityGc() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("viewer" to RecordValue.LinkedRecordRef("u1"))),
                "u1" to Record("u1", "User", mutableMapOf("bestFriend" to RecordValue.LinkedRecordRef("u2"))),
                "u2" to Record("u2", "User", mutableMapOf("name" to RecordValue.ScalarValue("Bob"))),
                "orphan" to Record("orphan", "User", mutableMapOf("name" to RecordValue.ScalarValue("Orphan"))),
            ),
        )
        val store = RelayStore(source, gcReleaseBufferSize = 0)
        val op = OperationDescriptor(
            ConcreteRequest(
                params = RequestParameters("ViewerQuery", OperationKind.QUERY),
                operation = NormalizationOperation("ViewerQuery"),
                fragment = ReaderFragment("ViewerQuery", "Query"),
            ),
        )

        val r1 = store.retain(op)
        val r2 = store.retain(op)

        store.gc()
        assertNotNull(store.getRecordSourceSnapshot().get("u1"))
        assertNotNull(store.getRecordSourceSnapshot().get("u2"), "Transitively reachable u2 must survive GC")
        assertNull(store.getRecordSourceSnapshot().get("orphan"), "Unreachable orphan must be collected")

        // Disposing one of two retains must still keep records alive
        r1.dispose()
        store.gc()
        assertNotNull(store.getRecordSourceSnapshot().get("u2"))

        // Disposing the last retain collects everything
        r2.dispose()
        store.gc()
        assertNull(store.getRecordSourceSnapshot().get("u1"))
        assertNull(store.getRecordSourceSnapshot().get("u2"))
    }

    @Test
    fun stackedOptimisticUpdatesLayerAndRevertInOrder() {
        val store = RelayStore(
            RecordSource(
                mapOf("p1" to Record("p1", "Post", mutableMapOf("likes" to RecordValue.ScalarValue(10)))),
            ),
        )
        val frag = ReaderFragment("PostLikes", "Post", selections = listOf(ReaderSelection.ScalarField("likes")))

        val opt1 = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            val current = proxy.get("p1")?.getValue("likes") as Int
            proxy.get("p1")?.setValue(current + 1, "likes")
        })
        assertEquals(11, store.lookup(SingularReaderSelector("p1", frag)).data?.get("likes"))

        val opt2 = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            val current = proxy.get("p1")?.getValue("likes") as Int
            proxy.get("p1")?.setValue(current + 5, "likes")
        })
        assertEquals(16, store.lookup(SingularReaderSelector("p1", frag)).data?.get("likes"))

        opt1.dispose()
        assertEquals(15, store.lookup(SingularReaderSelector("p1", frag)).data?.get("likes"))

        opt2.dispose()
        assertEquals(10, store.lookup(SingularReaderSelector("p1", frag)).data?.get("likes"))
    }

    @Test
    fun checkReturnsMissingWhenAnyRequiredFieldIsAbsent() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"))), // missing 'name'
                ),
            ),
        )
        val op = OperationDescriptor(
            ConcreteRequest(
                params = RequestParameters("UserQuery", OperationKind.QUERY),
                operation = NormalizationOperation("UserQuery"),
                fragment = ReaderFragment(
                    name = "UserQuery",
                    type = "Query",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "user",
                            selections = listOf(
                                ReaderSelection.ScalarField("id"),
                                ReaderSelection.ScalarField("name"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(Availability.MISSING, store.check(op))
    }
}
