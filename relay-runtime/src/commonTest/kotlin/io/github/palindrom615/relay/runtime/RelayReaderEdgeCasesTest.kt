package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderArgumentDefinition
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayReader
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Edge-case tests ported from Meta Relay `RelayReader-test.js` & `RelayResponseNormalizer-test.js`.
 */
class RelayReaderEdgeCasesTest {

    @Test
    fun readsNullLinkedRecordAndNullItemsInPluralListWithoutMissingData() {
        val normOp = NormalizationOperation(
            name = "ListQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "bestFriend",
                    concreteType = "User",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
                NormalizationSelection.LinkedField(
                    name = "friends",
                    plural = true,
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("name"),
                    ),
                ),
            ),
        )
        val payload = mapOf(
            "bestFriend" to null,
            "friends" to listOf(
                mapOf("id" to "u1", "name" to "Alice"),
                null,
                mapOf("id" to "u2", "name" to "Bob"),
            ),
        )
        val normalized = RelayResponseNormalizer().normalize(normOp, emptyMap(), payload)

        val frag = ReaderFragment(
            name = "ListQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "bestFriend",
                    selections = listOf(ReaderSelection.ScalarField("id")),
                ),
                ReaderSelection.LinkedField(
                    name = "friends",
                    plural = true,
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("name"),
                    ),
                ),
            ),
        )
        val snap = RelayReader(normalized.recordSource).read(SingularReaderSelector(ROOT_ID, frag))
        assertFalse(snap.isMissingData)
        assertNull(snap.data?.get("bestFriend"))
        @Suppress("UNCHECKED_CAST")
        val friends = snap.data?.get("friends") as List<Map<String, Any?>?>
        assertEquals(3, friends.size)
        assertEquals("Alice", friends[0]?.get("name"))
        assertNull(friends[1])
        assertEquals("Bob", friends[2]?.get("name"))
    }

    @Test
    fun deletedRecordReadsAsNullWithoutMarkingMissingData() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("user" to RecordValue.LinkedRecordRef("u1"))),
            ),
        )
        source.delete("u1")

        val frag = ReaderFragment(
            name = "UserQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "user",
                    selections = listOf(ReaderSelection.ScalarField("id")),
                ),
            ),
        )
        val snap = RelayReader(source).read(SingularReaderSelector(ROOT_ID, frag))
        assertNull(snap.data?.get("user"))
        assertFalse(snap.isMissingData, "Explicitly deleted record must not set isMissingData=true")
    }

    @Test
    fun multipleFragmentSpreadsOnSameRecordAllAppearInFragmentsMap() {
        val source = RecordSource(
            mapOf(
                "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"))),
            ),
        )
        val frag = ReaderFragment(
            name = "Parent_user",
            type = "User",
            argumentDefinitions = listOf(
                ReaderArgumentDefinition.LocalArgument("size", defaultValue = 48),
            ),
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                ReaderSelection.FragmentSpread("Avatar_user", args = listOf(ReaderArgument.Variable("size", "size"))),
                ReaderSelection.FragmentSpread("Badge_user", args = listOf(ReaderArgument.Literal("compact", true))),
            ),
        )
        val snap = RelayReader(source).read(SingularReaderSelector("u1", frag))
        assertEquals("u1", snap.data?.get("__id"))
        @Suppress("UNCHECKED_CAST")
        val fragments = snap.data?.get("__fragments") as Map<String, Map<String, Any?>>
        assertEquals(mapOf("size" to 48), fragments["Avatar_user"])
        assertEquals(mapOf("compact" to true), fragments["Badge_user"])
    }

    @Test
    fun inlineFragmentMatchesConcreteTypeAndSkipsNonMatchingType() {
        val source = RecordSource(
            mapOf(
                "p1" to Record(
                    "p1",
                    "Post",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("p1"),
                        "title" to RecordValue.ScalarValue("Hello"),
                    ),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "NodeFrag",
            type = "Node",
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                ReaderSelection.InlineFragment(
                    type = "Post",
                    selections = listOf(ReaderSelection.ScalarField("title")),
                ),
                ReaderSelection.InlineFragment(
                    type = "User",
                    selections = listOf(ReaderSelection.ScalarField("username")),
                ),
            ),
        )
        val snap = RelayReader(source).read(SingularReaderSelector("p1", frag))
        assertFalse(snap.isMissingData, "Non-matching InlineFragment must be skipped without marking missing data")
        assertEquals("Hello", snap.data?.get("title"))
        assertFalse(snap.data!!.containsKey("username"))
    }
}
