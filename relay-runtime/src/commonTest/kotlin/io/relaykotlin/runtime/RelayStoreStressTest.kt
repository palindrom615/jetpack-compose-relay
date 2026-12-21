package io.relaykotlin.runtime

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.store.OperationDescriptor
import io.relaykotlin.runtime.store.ROOT_ID
import io.relaykotlin.runtime.store.RelayResponseNormalizer
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

class RelayStoreStressTest {

    @Test
    fun normalizesReadsAndGarbageCollectsTenThousandRecordsLinearly() {
        val count = 10_000
        val normOp = NormalizationOperation(
            name = "BigFeedQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "items",
                    plural = true,
                    concreteType = "Item",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("title"),
                    ),
                ),
            ),
        )
        val readerFrag = ReaderFragment(
            name = "BigFeedQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "items",
                    plural = true,
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("title"),
                    ),
                ),
            ),
        )
        val payload = mapOf(
            "items" to (0 until count).map { i ->
                mapOf("id" to "item-$i", "title" to "Title $i")
            },
        )

        val store = RelayStore(gcReleaseBufferSize = 0)
        val elapsed = measureTime {
            val normalized = RelayResponseNormalizer().normalize(normOp, emptyMap(), payload)
            store.publish(normalized.recordSource)

            val snap = store.lookup(SingularReaderSelector(ROOT_ID, readerFrag))
            @Suppress("UNCHECKED_CAST")
            val items = snap.data?.get("items") as List<Map<String, Any?>>
            assertEquals(count, items.size)
            assertEquals("Title 9999", items.last()["title"])

            val op = OperationDescriptor(
                ConcreteRequest(RequestParameters("BigFeedQuery", OperationKind.QUERY), normOp, readerFrag),
            )
            val retain = store.retain(op)
            store.gc()
            assertEquals(count + 1, store.getRecordSourceSnapshot().size())

            retain.dispose()
            store.gc()
            // Nothing retained: everything is swept, including the
            // query root (relay-runtime parity, golden gc-retain).
            assertEquals(0, store.getRecordSourceSnapshot().size())
            assertNull(store.getRecordSourceSnapshot().get(ROOT_ID))
        }

        assertTrue(elapsed.inWholeMilliseconds < 5_000, "10k-record cycle took ${elapsed.inWholeMilliseconds}ms (expected < 5000ms)")
    }
}
