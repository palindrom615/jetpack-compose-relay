package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.handlers.AppendEdgeHandler
import io.github.palindrom615.relay.runtime.handlers.DeleteRecordHandler
import io.github.palindrom615.relay.runtime.handlers.PrependEdgeHandler
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequiredAction
import io.github.palindrom615.relay.runtime.query.RequiredFieldMissingException
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayReader
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ported from Meta Relay `RelayReader-Required-test.js` & declarative mutation handler tests.
 */
class RelayDirectivesTest {

    @Test
    fun requiredActionThrowThrowsWhenFieldIsNull() {
        val source = RecordSource(
            mapOf("u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue(null)))),
        )
        val frag = ReaderFragment(
            name = "UserFrag",
            type = "User",
            selections = listOf(
                ReaderSelection.RequiredField(
                    field = ReaderSelection.ScalarField("name"),
                    action = RequiredAction.THROW,
                    path = "name",
                ),
            ),
        )
        val ex = assertFailsWith<RequiredFieldMissingException> {
            RelayReader(source).read(SingularReaderSelector("u1", frag))
        }
        assertEquals("name", ex.path)
    }

    @Test
    fun requiredActionNoneBubblesNullToEnclosingFragment() {
        val source = RecordSource(
            mapOf(
                "u1" to Record(
                    "u1",
                    "User",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("u1"),
                        "name" to RecordValue.ScalarValue(null),
                    ),
                ),
            ),
        )
        val frag = ReaderFragment(
            name = "UserFrag",
            type = "User",
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                ReaderSelection.RequiredField(
                    field = ReaderSelection.ScalarField("name"),
                    action = RequiredAction.NONE,
                    path = "name",
                ),
            ),
        )
        val snap = RelayReader(source).read(SingularReaderSelector("u1", frag))
        assertNull(snap.data, "@required(action: NONE) on null field must bubble null to enclosing object")
    }

    @Test
    fun deleteRecordAppendEdgeAndPrependEdgeHandlersWork() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID,
                    ROOT_TYPE,
                    mutableMapOf(
                        "deletedId" to RecordValue.ScalarValue("old-post"),
                        "newEdge" to RecordValue.LinkedRecordRef("eNew"),
                        "topEdge" to RecordValue.LinkedRecordRef("eTop"),
                    ),
                ),
                "old-post" to Record("old-post", "Post", mutableMapOf("id" to RecordValue.ScalarValue("old-post"))),
                "conn1" to Record("conn1", "PostConnection", mutableMapOf("edges" to RecordValue.LinkedRecordListRef(listOf("e1")))),
                "e1" to Record("e1", "PostEdge", mutableMapOf("node" to RecordValue.LinkedRecordRef("p1"))),
                "eNew" to Record("eNew", "PostEdge", mutableMapOf("node" to RecordValue.LinkedRecordRef("pNew"))),
                "eTop" to Record("eTop", "PostEdge", mutableMapOf("node" to RecordValue.LinkedRecordRef("pTop"))),
                "p1" to Record("p1", "Post"),
                "pNew" to Record("pNew", "Post"),
                "pTop" to Record("pTop", "Post"),
            ),
        )
        val proxy = RecordSourceProxy(source)

        // @deleteRecord
        DeleteRecordHandler.update(
            proxy,
            HandleFieldPayload(ROOT_ID, "deletedId", "__deletedId", DeleteRecordHandler.HANDLE_NAME, emptyMap(), null),
        )
        assertTrue(source.isDeleted("old-post"))

        // @appendEdge
        AppendEdgeHandler.update(
            proxy,
            HandleFieldPayload(ROOT_ID, "newEdge", "__newEdge", AppendEdgeHandler.HANDLE_NAME, mapOf("connections" to listOf("conn1")), null),
        )
        // @prependEdge
        PrependEdgeHandler.update(
            proxy,
            HandleFieldPayload(ROOT_ID, "topEdge", "__topEdge", PrependEdgeHandler.HANDLE_NAME, mapOf("connections" to listOf("conn1")), null),
        )

        // @appendEdge/@prependEdge clone server edges into the client
        // connection (conn1:edges:<n>), preserving node order.
        val edgeIds = source.get("conn1")!!.getLinkedRecordIds("edges")!!
        assertEquals(
            listOf("pTop", "p1", "pNew"),
            edgeIds.map { source.get(it!!)?.getLinkedRecordId("node") },
        )
        assertTrue(edgeIds.none { it == "eTop" || it == "eNew" })
    }
}
