package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Edge-case tests ported from Meta Relay `RelayModernStore-test.js` & `ConnectionHandler-test.js`.
 */
class RelayStoreEdgeCasesTest {

    @Test
    fun gcHandlesCyclicReferencesWithoutInfiniteLoop() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("me" to RecordValue.LinkedRecordRef("u1"))),
                    "u1" to Record("u1", "User", mutableMapOf("friend" to RecordValue.LinkedRecordRef("u2"))),
                    "u2" to Record("u2", "User", mutableMapOf("friend" to RecordValue.LinkedRecordRef("u1"))),
                    "cycleOrphan1" to Record("cycleOrphan1", "User", mutableMapOf("friend" to RecordValue.LinkedRecordRef("cycleOrphan2"))),
                    "cycleOrphan2" to Record("cycleOrphan2", "User", mutableMapOf("friend" to RecordValue.LinkedRecordRef("cycleOrphan1"))),
                ),
            ),
        )
        val op = OperationDescriptor(
            ConcreteRequest(
                params = RequestParameters("CycleQuery", OperationKind.QUERY),
                operation = NormalizationOperation("CycleQuery"),
                fragment = ReaderFragment("CycleQuery", "Query"),
            ),
        )
        val retain = store.retain(op)
        store.gc()

        assertNotNull(store.getRecordSourceSnapshot().get("u1"))
        assertNotNull(store.getRecordSourceSnapshot().get("u2"))
        assertNull(store.getRecordSourceSnapshot().get("cycleOrphan1"), "Unreachable cycle must be collected")
        assertNull(store.getRecordSourceSnapshot().get("cycleOrphan2"), "Unreachable cycle must be collected")
        retain.dispose()
    }

    @Test
    fun publishMergesPartialFieldsWithoutWipingExistingFields() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1",
                        "User",
                        mutableMapOf(
                            "id" to RecordValue.ScalarValue("u1"),
                            "name" to RecordValue.ScalarValue("Alice"),
                            "bio" to RecordValue.ScalarValue("Engineer"),
                        ),
                    ),
                ),
            ),
        )
        store.publish(
            RecordSource(
                mapOf(
                    "u1" to Record("u1", "User", mutableMapOf("name" to RecordValue.ScalarValue("Alicia"))),
                ),
            ),
        )
        val rec = store.getRecordSourceSnapshot().get("u1")!!
        assertEquals("Alicia", rec.getScalar("name"))
        assertEquals("Engineer", rec.getScalar("bio"), "Unmentioned existing field must be preserved")
    }

    @Test
    fun filteredConnectionsAreStoredIndependently() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID,
                    ROOT_TYPE,
                    mutableMapOf(
                        "posts(first:1,orderBy:\"NEW\")" to RecordValue.LinkedRecordRef("cNew"),
                        "posts(first:1,orderBy:\"TOP\")" to RecordValue.LinkedRecordRef("cTop"),
                    ),
                ),
                "cNew" to Record("cNew", "PostConnection", mutableMapOf("edges" to RecordValue.LinkedRecordListRef(listOf("eNew")))),
                "cTop" to Record("cTop", "PostConnection", mutableMapOf("edges" to RecordValue.LinkedRecordListRef(listOf("eTop")))),
                "eNew" to Record("eNew", "PostEdge", mutableMapOf("node" to RecordValue.LinkedRecordRef("pNew"))),
                "eTop" to Record("eTop", "PostEdge", mutableMapOf("node" to RecordValue.LinkedRecordRef("pTop"))),
                "pNew" to Record("pNew", "Post", mutableMapOf("id" to RecordValue.ScalarValue("pNew"))),
                "pTop" to Record("pTop", "Post", mutableMapOf("id" to RecordValue.ScalarValue("pTop"))),
            ),
        )
        val proxy = RecordSourceProxy(source)

        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "posts(first:1,orderBy:\"NEW\")",
                handleKey = "__Feed_posts_connection(orderBy:\"NEW\")",
                handle = ConnectionHandler.HANDLE_NAME,
                args = mapOf("first" to 1, "orderBy" to "NEW"),
                filters = listOf("orderBy"),
            ),
        )
        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "posts(first:1,orderBy:\"TOP\")",
                handleKey = "__Feed_posts_connection(orderBy:\"TOP\")",
                handle = ConnectionHandler.HANDLE_NAME,
                args = mapOf("first" to 1, "orderBy" to "TOP"),
                filters = listOf("orderBy"),
            ),
        )

        val newConn = ConnectionHandler.getConnection(proxy.getRoot(), "Feed_posts", mapOf("orderBy" to "NEW"))!!
        val topConn = ConnectionHandler.getConnection(proxy.getRoot(), "Feed_posts", mapOf("orderBy" to "TOP"))!!

        assertEquals(listOf("pNew"), newConn.getLinkedRecords("edges")!!.map { it?.getLinkedRecord("node")?.dataID })
        assertEquals(listOf("pTop"), topConn.getLinkedRecords("edges")!!.map { it?.getLinkedRecord("node")?.dataID })

        // deleteNode on non-existent ID is a safe no-op
        ConnectionHandler.deleteNode(newConn, "non-existent")
        assertEquals(1, newConn.getLinkedRecords("edges")!!.size)
    }
}
