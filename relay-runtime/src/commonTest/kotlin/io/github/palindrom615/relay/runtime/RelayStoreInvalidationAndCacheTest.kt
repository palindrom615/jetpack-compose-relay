package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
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
 * Ported from Meta Relay `RelayModernStore-Invalidation-test.js`, `gcReleaseBufferSize` tests,
 * and `RelayQueryResponseCache-test.js`.
 */
class RelayStoreInvalidationAndCacheTest {

    private fun userOp() = OperationDescriptor(
        ConcreteRequest(
            params = RequestParameters("UserQuery", OperationKind.QUERY),
            operation = NormalizationOperation("UserQuery"),
            fragment = ReaderFragment(
                name = "UserQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        selections = listOf(ReaderSelection.ScalarField("name")),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun invalidateStoreAndInvalidateRecordMakeCheckReturnStaleUntilRepublished() {
        val store = RelayStore()
        store.publish(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alice"))),
                ),
            ),
        )
        val op = userOp()
        assertEquals(Availability.AVAILABLE, store.check(op))

        // Record-level invalidation
        store.commitUpdate { proxy -> proxy.get("u1")?.invalidateRecord() }
        assertEquals(Availability.STALE, store.check(op))

        // Republishing u1 restores AVAILABLE
        store.publish(RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alice2"))))))
        assertEquals(Availability.AVAILABLE, store.check(op))

        // Global store invalidation
        store.invalidateStore()
        assertEquals(Availability.STALE, store.check(op))

        // Republishing root + u1 restores AVAILABLE
        store.publish(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alice3"))),
                ),
            ),
        )
        assertEquals(Availability.AVAILABLE, store.check(op))
    }

    // Golden-trace batch2 (2026-12-21): relay-runtime check() returns
    // STALE ahead of MISSING when the store was globally invalidated
    // after (or before) the operation was written, and when a reachable
    // record was invalidated, even if some data is also missing
    // (RelayModernStore.check / getAvailabilityStatus precedence).
    @Test
    fun globalInvalidationBeforeWriteChecksStaleNotMissing() {
        val store = RelayStore()
        val op = userOp()
        store.invalidateStore()
        assertEquals(Availability.STALE, store.check(op))
    }

    @Test
    fun invalidationWithMissingDataChecksStaleNotMissing() {
        val store = RelayStore()
        // user linked record present but its `name` field absent: missing.
        store.publish(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"))),
                ),
            ),
        )
        val op = userOp()
        assertEquals(Availability.MISSING, store.check(op))
        store.invalidateStore()
        assertEquals(Availability.STALE, store.check(op))
    }

    // Golden-trace batch2: invalidateRecord inside an optimistic updater
    // is a no-op (RelayPublishQueue._applyUpdates drops invalidation IDs
    // marked during optimistic updates), matching invalidateStore.
    @Test
    fun invalidateRecordInOptimisticUpdaterIsNoOp() {
        val store = RelayStore()
        store.publish(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alice"))),
                ),
            ),
        )
        val op = userOp()
        assertEquals(Availability.AVAILABLE, store.check(op))
        val optimistic = store.applyOptimisticUpdate(
            OptimisticUpdate { proxy -> proxy.get("u1")?.invalidateRecord() },
        )
        assertEquals(Availability.AVAILABLE, store.check(op))
        optimistic.dispose()
        assertEquals(Availability.AVAILABLE, store.check(op))
    }

    @Test
    fun gcReleaseBufferSizeProtectsRecentlyDisposedOperationsFromGc() {
        val store = RelayStore(
            initialSource = RecordSource(
                mapOf(
                    "op1" to Record("op1", "Node", mutableMapOf("id" to RecordValue.ScalarValue("op1"))),
                    "op2" to Record("op2", "Node", mutableMapOf("id" to RecordValue.ScalarValue("op2"))),
                ),
            ),
            gcReleaseBufferSize = 1,
        )
        val req = ConcreteRequest(RequestParameters("Q", OperationKind.QUERY), NormalizationOperation("Q"), ReaderFragment("Q", "Node"))
        val d1 = store.retain(OperationDescriptor(req, root = SingularReaderSelector("op1", req.fragment)))
        val d2 = store.retain(OperationDescriptor(req, root = SingularReaderSelector("op2", req.fragment)))

        // Dispose op1 -> enters releaseBuffer (size 1) -> survives gc()
        d1.dispose()
        store.gc()
        assertNotNull(store.getRecordSourceSnapshot().get("op1"))

        // Dispose op2 -> evicts op1 from releaseBuffer -> op1 is collected, op2 survives
        d2.dispose()
        store.gc()
        assertNull(store.getRecordSourceSnapshot().get("op1"))
        assertNotNull(store.getRecordSourceSnapshot().get("op2"))
    }

    @Test
    fun queryResponseCacheRespectsTtlAndLruSize() {
        var now = 1000L
        val cache = QueryResponseCache(size = 2, ttlMs = 500L, clock = { now })

        val r1 = GraphQLResponse(data = mapOf("k" to 1))
        val r2 = GraphQLResponse(data = mapOf("k" to 2))
        val r3 = GraphQLResponse(data = mapOf("k" to 3))

        cache.set("Q", mapOf("id" to "1"), r1)
        cache.set("Q", mapOf("id" to "2"), r2)
        assertEquals(r1, cache.get("Q", mapOf("id" to "1")))

        // Inserting r3 evicts LRU ("2") because "1" was just accessed
        cache.set("Q", mapOf("id" to "3"), r3)
        assertNull(cache.get("Q", mapOf("id" to "2")))
        assertEquals(r1, cache.get("Q", mapOf("id" to "1")))

        // Advance clock past TTL -> expired
        now += 600L
        assertNull(cache.get("Q", mapOf("id" to "1")))
    }
}
