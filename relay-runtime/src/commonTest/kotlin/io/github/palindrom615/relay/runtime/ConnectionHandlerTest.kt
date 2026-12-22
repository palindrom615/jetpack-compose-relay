package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.RecordValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Ported from Meta Relay `ConnectionHandler-test.js`.
 */
class ConnectionHandlerTest {

    private fun setupStoreWithConnection(): Pair<RecordSourceProxy, RecordSource> {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("friends(first:2)" to RecordValue.LinkedRecordRef("conn1"))),
                "conn1" to Record(
                    "conn1",
                    "FriendsConnection",
                    mutableMapOf(
                        "edges" to RecordValue.LinkedRecordListRef(listOf("e1", "e2")),
                        "pageInfo" to RecordValue.LinkedRecordRef("pi1"),
                    ),
                ),
                "e1" to Record("e1", "FriendsEdge", mutableMapOf("cursor" to RecordValue.ScalarValue("c1"), "node" to RecordValue.LinkedRecordRef("n1"))),
                "e2" to Record("e2", "FriendsEdge", mutableMapOf("cursor" to RecordValue.ScalarValue("c2"), "node" to RecordValue.LinkedRecordRef("n2"))),
                "n1" to Record("n1", "User", mutableMapOf("id" to RecordValue.ScalarValue("n1"))),
                "n2" to Record("n2", "User", mutableMapOf("id" to RecordValue.ScalarValue("n2"))),
                "pi1" to Record(
                    "pi1",
                    "PageInfo",
                    mutableMapOf(
                        "hasNextPage" to RecordValue.ScalarValue(true),
                        "endCursor" to RecordValue.ScalarValue("c2"),
                        "hasPreviousPage" to RecordValue.ScalarValue(true),
                        "startCursor" to RecordValue.ScalarValue("c1"),
                    ),
                ),
            ),
        )
        val proxy = RecordSourceProxy(source)
        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "friends(first:2)",
                handleKey = "__Friends_friends_connection",
                handle = ConnectionHandler.HANDLE_NAME,
                args = mapOf("first" to 2),
                filters = null,
            ),
        )
        return proxy to source
    }

    @Test
    fun insertEdgeAfterAndBeforeWithAndWithoutCursor() {
        val (proxy, _) = setupStoreWithConnection()
        val conn = ConnectionHandler.getConnection(proxy.getRoot(), "Friends_friends")
        assertNotNull(conn)

        val n3 = proxy.create("n3", "User")
        val e3 = ConnectionHandler.createEdge(proxy, conn, n3, "FriendsEdge")
        ConnectionHandler.insertEdgeAfter(conn, e3, cursor = "c1")

        val idsAfter = conn.getLinkedRecords("edges")!!.map { it?.getLinkedRecord("node")?.dataID }
        assertEquals(listOf("n1", "n3", "n2"), idsAfter)

        val n0 = proxy.create("n0", "User")
        val e0 = ConnectionHandler.createEdge(proxy, conn, n0, "FriendsEdge")
        ConnectionHandler.insertEdgeBefore(conn, e0)

        val idsBefore = conn.getLinkedRecords("edges")!!.map { it?.getLinkedRecord("node")?.dataID }
        assertEquals(listOf("n0", "n1", "n3", "n2"), idsBefore)
    }

    @Test
    fun backwardPaginationPrependsEdgesAndDeduplicates() {
        val (proxy, source) = setupStoreWithConnection()

        // Add backward page with overlapping n1 and new n0
        source.set("n0", Record("n0", "User", mutableMapOf("id" to RecordValue.ScalarValue("n0"))))
        source.set("e0", Record("e0", "FriendsEdge", mutableMapOf("cursor" to RecordValue.ScalarValue("c0"), "node" to RecordValue.LinkedRecordRef("n0"))))
        source.set("e1_dup", Record("e1_dup", "FriendsEdge", mutableMapOf("cursor" to RecordValue.ScalarValue("c1"), "node" to RecordValue.LinkedRecordRef("n1"))))
        source.set("pi_prev", Record("pi_prev", "PageInfo", mutableMapOf("hasPreviousPage" to RecordValue.ScalarValue(false), "startCursor" to RecordValue.ScalarValue("c0"))))
        source.set(
            "conn_prev",
            Record(
                "conn_prev",
                "FriendsConnection",
                mutableMapOf(
                    "edges" to RecordValue.LinkedRecordListRef(listOf("e0", "e1_dup")),
                    "pageInfo" to RecordValue.LinkedRecordRef("pi_prev"),
                ),
            ),
        )
        source.get(ROOT_ID)!!.setLinkedRecordId("friends(before:\"c1\",last:2)", "conn_prev")

        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "friends(before:\"c1\",last:2)",
                handleKey = "__Friends_friends_connection",
                handle = ConnectionHandler.HANDLE_NAME,
                args = mapOf("last" to 2, "before" to "c1"),
                filters = null,
            ),
        )

        val conn = ConnectionHandler.getConnection(proxy.getRoot(), "Friends_friends")!!
        val nodeIds = conn.getLinkedRecords("edges")!!.map { it?.getLinkedRecord("node")?.dataID }
        assertEquals(listOf("n0", "n1", "n2"), nodeIds, "Backward pagination must prepend and deduplicate n1")
        assertEquals(false, conn.getLinkedRecord("pageInfo")?.getValue("hasPreviousPage"))
        assertEquals("c0", conn.getLinkedRecord("pageInfo")?.getValue("startCursor"))
    }
}
