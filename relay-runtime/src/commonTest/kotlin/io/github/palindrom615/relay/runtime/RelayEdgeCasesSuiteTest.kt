package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.QueryResponseCache
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.testing.MockPayloadGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayEdgeCasesSuiteTest {

    @Test
    fun publishWhileOptimisticUpdateActiveMergesBaseAndRevertsCleanly() {
        val store = RelayStore(
            RecordSource(
                mapOf("u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alice"), "score" to RecordValue.ScalarValue(1)))),
            ),
        )
        val frag = ReaderFragment("U", "User", selections = listOf(ReaderSelection.ScalarField("name"), ReaderSelection.ScalarField("score")))

        val opt = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            proxy.get("u1")?.setValue(99, "score")
        })
        assertEquals(99, store.lookup(SingularReaderSelector("u1", frag)).data?.get("score"))

        // Server publishes unrelated field `name` while optimistic update is active
        store.publish(RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alicia"))))))
        val duringOpt = store.lookup(SingularReaderSelector("u1", frag)).data!!
        assertEquals("Alicia", duringOpt["name"])
        assertEquals(99, duringOpt["score"])

        // Reverting optimistic update keeps server's `name` and restores `score` to 1
        opt.dispose()
        val afterOpt = store.lookup(SingularReaderSelector("u1", frag)).data!!
        assertEquals("Alicia", afterOpt["name"])
        assertEquals(1, afterOpt["score"])
    }

    @Test
    fun deepFourLevelLinkedRecordsTrackAllSeenRecords() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("a" to RecordValue.LinkedRecordRef("a1"))),
                    "a1" to Record("a1", "A", mutableMapOf("b" to RecordValue.LinkedRecordRef("b1"))),
                    "b1" to Record("b1", "B", mutableMapOf("c" to RecordValue.LinkedRecordRef("c1"))),
                    "c1" to Record("c1", "C", mutableMapOf("leaf" to RecordValue.ScalarValue("deep"))),
                ),
            ),
        )
        val frag = ReaderFragment(
            "Deep",
            "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    "a",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            "b",
                            selections = listOf(
                                ReaderSelection.LinkedField(
                                    "c",
                                    selections = listOf(ReaderSelection.ScalarField("leaf")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector(ROOT_ID, frag))
        assertEquals(setOf(ROOT_ID, "a1", "b1", "c1"), snap.seenRecords)
    }

    @Test
    fun graphQLJsonCodecRoundTripsNestedVariablesAndQueryResponseCacheClearWorks() {
        val encoded = GraphQLJsonCodec.encodeRequest(
            RequestParameters("ComplexQuery", OperationKind.QUERY, text = "query ComplexQuery { ok }"),
            mapOf("filter" to mapOf("tags" to listOf("a", "b"), "active" to true, "limit" to 5, "empty" to null)),
        )
        assertTrue(encoded.contains("\"active\":true"))
        assertTrue(encoded.contains("\"empty\":null"))

        val cache = QueryResponseCache(size = 10, ttlMs = 60_000L)
        cache.set("Q", emptyMap(), GraphQLResponse(data = mapOf("ok" to true)))
        cache.clear()
        assertNull(cache.get("Q", emptyMap()))
    }

    @Test
    fun mockPayloadGeneratorHandlesPluralListsAndInlineFragments() {
        val op = NormalizationOperation(
            name = "PolyListQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "items",
                    plural = true,
                    concreteType = "Post",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.InlineFragment(
                            type = "Post",
                            selections = listOf(NormalizationSelection.ScalarField("title")),
                        ),
                    ),
                ),
            ),
        )
        val resp = MockPayloadGenerator.generate(op)
        @Suppress("UNCHECKED_CAST")
        val items = resp.data?.get("items") as List<Map<String, Any?>>
        assertEquals(1, items.size)
        assertTrue((items[0]["id"] as String).contains("Post"))
        assertTrue((items[0]["title"] as String).contains("title"))
    }
}
