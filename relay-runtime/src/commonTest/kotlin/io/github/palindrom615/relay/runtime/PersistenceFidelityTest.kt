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
import io.github.palindrom615.relay.runtime.store.RelayStorePersistence
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Parity item 22: persistence fidelity/versioning and hydration snapshot API. */
class PersistenceFidelityTest {

    @Test
    fun scalarTypesRoundTripWithFidelity() {
        val source = RecordSource(
            mapOf(
                "p1" to Record(
                    "p1", "Post",
                    mutableMapOf(
                        "intVal" to RecordValue.ScalarValue(42),
                        "longVal" to RecordValue.ScalarValue(9_007_199_254_740_993L), // 2^53 + 1
                        "floatVal" to RecordValue.ScalarValue(1.5f),
                        "doubleVal" to RecordValue.ScalarValue(1.5),
                        "boolVal" to RecordValue.ScalarValue(true),
                        "stringVal" to RecordValue.ScalarValue("hello \"world\""),
                        "nullVal" to RecordValue.ScalarValue(null),
                        "listVal" to RecordValue.ScalarValue(listOf(1, 2L, "three", null)),
                        "__errors" to RecordValue.ScalarValue(
                            mapOf("title" to listOf(mapOf("message" to "boom"))),
                        ),
                        "author" to RecordValue.LinkedRecordRef("u1"),
                        "tags" to RecordValue.LinkedRecordListRef(listOf("t1", null, "t2")),
                    ),
                ),
            ),
        )
        source.delete("gone")

        val json = RelayStorePersistence.serialize(source)
        assertTrue(json.contains("\"version\":2"), json)
        val restored = RelayStorePersistence.deserialize(json)
        val record = restored.get("p1")!!

        assertEquals(42, record.getScalar("intVal"))
        assertTrue(record.getScalar("intVal") is Int)
        assertEquals(9_007_199_254_740_993L, record.getScalar("longVal"))
        assertTrue(record.getScalar("longVal") is Long)
        assertEquals(1.5f, record.getScalar("floatVal"))
        assertTrue(record.getScalar("floatVal") is Float)
        assertEquals(1.5, record.getScalar("doubleVal"))
        assertTrue(record.getScalar("doubleVal") is Double)
        assertEquals(true, record.getScalar("boolVal"))
        assertEquals("hello \"world\"", record.getScalar("stringVal"))
        assertEquals(null, record.getScalar("nullVal"))
        assertTrue(record.fields.containsKey("nullVal"))
        assertEquals(listOf(1, 2L, "three", null), record.getScalar("listVal"))
        assertEquals(
            mapOf("title" to listOf(mapOf("message" to "boom"))),
            record.getScalar("__errors"),
        )
        assertEquals("u1", record.getLinkedRecordId("author"))
        assertEquals(listOf("t1", null, "t2"), record.getLinkedRecordIds("tags"))
        assertTrue(restored.isDeleted("gone"))
    }

    @Test
    fun legacyUnversionedSnapshotStillLoads() {
        val legacy = """
            {"client:root":{"id":"client:root","typename":"__Root","fields":{"title":{"k":"s","v":"old"}}},
             "p1":{"id":"p1","typename":"Post","fields":{"likes":{"k":"s","v":7},"rating":{"k":"s","v":4.5}}}}
        """.trimIndent()
        val restored = RelayStorePersistence.deserialize(legacy)
        assertEquals("old", restored.get(ROOT_ID)?.getScalar("title"))
        assertEquals(7, restored.get("p1")?.getScalar("likes"))
        assertEquals(4.5, restored.get("p1")?.getScalar("rating"))
    }

    @Test
    fun unknownVersionAndMalformedInputFailFast() {
        assertFailsWith<IllegalArgumentException> {
            RelayStorePersistence.deserialize("""{"version":99,"records":{}}""")
        }
        assertFailsWith<IllegalArgumentException> {
            RelayStorePersistence.deserialize("not json")
        }
        assertFailsWith<IllegalArgumentException> {
            RelayStorePersistence.deserialize("""{"version":2}""")
        }
    }

    @Test
    fun exportImportHydrationReplacesStateNotifiesAndExcludesOptimistic() {
        val sourceStore = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(
                        ROOT_ID, ROOT_TYPE,
                        mutableMapOf("post" to RecordValue.LinkedRecordRef("p1")),
                    ),
                    "p1" to Record(
                        "p1", "Post",
                        mutableMapOf("title" to RecordValue.ScalarValue("hydrated")),
                    ),
                ),
            ),
        )
        // Optimistic layer must not be exported.
        sourceStore.applyOptimisticUpdate(
            OptimisticUpdate { it.get("p1")?.setValue("optimistic", "title") },
        )
        val snapshot = sourceStore.exportSnapshot()

        val target = RelayStore(
            RecordSource(
                mapOf(
                    "p1" to Record(
                        "p1", "Post",
                        mutableMapOf("title" to RecordValue.ScalarValue("stale local")),
                    ),
                ),
            ),
        )
        target.invalidateStore()
        val frag = ReaderFragment(
            "PostTitle", "Post",
            selections = listOf(ReaderSelection.ScalarField("title")),
        )
        val observed = mutableListOf<Any?>()
        val sub = target.subscribe(target.lookup(SingularReaderSelector("p1", frag))) { next ->
            observed.add(next.data?.get("title"))
        }

        target.importSnapshot(snapshot)

        assertEquals("hydrated", target.lookup(SingularReaderSelector("p1", frag)).data?.get("title"))
        assertEquals<List<Any?>>(listOf("hydrated"), observed, "subscriber notified with hydrated state")

        val operation = OperationDescriptor(
            ConcreteRequest(
                RequestParameters("PostQuery", OperationKind.QUERY),
                NormalizationOperation("PostQuery"),
                ReaderFragment(
                    "PostQuery", "Query",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            "post",
                            selections = listOf(ReaderSelection.ScalarField("title")),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            Availability.AVAILABLE,
            target.check(operation),
            "hydrated records are fresh, not stale from the pre-import invalidation",
        )
        sub.dispose()

        // Cold-start restore entry point.
        val restored = RelayStore.restoreSnapshot(snapshot)
        assertEquals("hydrated", restored.lookup(SingularReaderSelector("p1", frag)).data?.get("title"))
    }

    @Test
    fun failedImportLeavesStoreUnchanged() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "p1" to Record(
                        "p1", "Post",
                        mutableMapOf("title" to RecordValue.ScalarValue("keep me")),
                    ),
                ),
            ),
        )
        assertFailsWith<IllegalArgumentException> {
            store.importSnapshot("""{"version":99,"records":{}}""")
        }
        assertEquals("keep me", store.getRecordSourceSnapshot().get("p1")?.getScalar("title"))
    }
}
