package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.CatchTo
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayResult
import io.github.palindrom615.relay.runtime.query.RequiredAction
import io.github.palindrom615.relay.runtime.query.RequiredFieldMissingException
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.readInlineData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Ported from Meta Relay `@catch`, `@inline` (`readInlineData`), and `MissingFieldHandlers` tests.
 */
class RelayPhase3FeaturesTest {

    @Test
    fun catchToResultWrapsOkAndErrFromRequiredThrow() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alice"))),
                    "u2" to Record("u2", "User", mutableMapOf("name" to RecordValue.ScalarValue(null))),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "CatchFrag",
            type = "User",
            selections = listOf(
                ReaderSelection.CatchField(
                    field = ReaderSelection.RequiredField(
                        field = ReaderSelection.ScalarField("name"),
                        action = RequiredAction.THROW,
                        path = "name",
                    ),
                    to = CatchTo.RESULT,
                ),
            ),
        )

        val okSnap = store.lookup(SingularReaderSelector("u1", frag))
        val okResult = assertIs<RelayResult.Ok<*>>(okSnap.data?.get("name"))
        assertEquals("Alice", okResult.value)

        val errSnap = store.lookup(SingularReaderSelector("u2", frag))
        val errResult = assertIs<RelayResult.Err>(errSnap.data?.get("name"))
        assertIs<RequiredFieldMissingException>(errResult.errors.first())
    }

    @Test
    fun catchToNullSwallowsRequiredThrowAndReturnsNull() {
        val store = RelayStore(
            RecordSource(
                mapOf("u2" to Record("u2", "User", mutableMapOf("name" to RecordValue.ScalarValue(null)))),
            ),
        )
        val frag = ReaderFragment(
            name = "CatchNullFrag",
            type = "User",
            selections = listOf(
                ReaderSelection.CatchField(
                    field = ReaderSelection.RequiredField(
                        field = ReaderSelection.ScalarField("name"),
                        action = RequiredAction.THROW,
                        path = "name",
                    ),
                    to = CatchTo.NULL,
                ),
            ),
        )
        val snap = store.lookup(SingularReaderSelector("u2", frag))
        assertNull(snap.data?.get("name"))
    }

    @Test
    fun nodeMissingFieldHandlerResolvesNodeFromStoreWithoutNetwork() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE), // Note: no `node(id:"u1")` field on root!
                    "u1" to Record("u1", "User", mutableMapOf("id" to RecordValue.ScalarValue("u1"), "name" to RecordValue.ScalarValue("Alice"))),
                ),
            ),
        )
        val queryFrag = ReaderFragment(
            name = "NodeQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "node",
                    args = listOf(ReaderArgument.Variable("id", "id")),
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("name"),
                    ),
                ),
            ),
        )

        val snap = store.lookup(SingularReaderSelector(ROOT_ID, queryFrag, mapOf("id" to "u1")))
        assertFalse(snap.isMissingData, "NodeMissingFieldHandler must resolve u1 directly from store")
        @Suppress("UNCHECKED_CAST")
        val node = snap.data?.get("node") as Map<String, Any?>
        assertEquals("Alice", node["name"])
    }

    interface InlineUserKey : FragmentRef<String>

    @Test
    fun readInlineDataSynchronouslyUnmasksFragment() {
        val store = RelayStore(
            RecordSource(
                mapOf("u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("InlineAlice")))),
            ),
        )
        val inlineFrag = object : RelayFragment<InlineUserKey, String> {
            override val fragment = ReaderFragment("InlineUser_user", "User", selections = listOf(ReaderSelection.ScalarField("name")))
            override fun parseData(raw: Map<String, Any?>): String = (raw["name"] as? String).orEmpty()
        }
        val ref = DefaultFragmentRef<String>("u1", mapOf("InlineUser_user" to emptyMap()))
        val key = object : InlineUserKey, FragmentRef<String> by ref {}

        assertEquals("InlineAlice", readInlineData(store, inlineFrag, key))
    }
}
