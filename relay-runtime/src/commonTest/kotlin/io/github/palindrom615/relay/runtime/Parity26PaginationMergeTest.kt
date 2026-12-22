package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.OverlayRecordSource
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.RecordValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Parity item 26: pagination merge works at ID level — accumulated
 * previous edges are not proxied/copied into the publish delta per page.
 */
class Parity26PaginationMergeTest {

    private fun edge(id: String, nodeID: String, cursor: String) = Record(
        id, "PostEdge",
        mutableMapOf(
            "cursor" to RecordValue.ScalarValue(cursor),
            "node" to RecordValue.LinkedRecordRef(nodeID),
        ),
    )

    private fun pageInfo(id: String, endCursor: String) = Record(
        id, "PageInfo",
        mutableMapOf(
            "hasNextPage" to RecordValue.ScalarValue(true),
            "hasPreviousPage" to RecordValue.ScalarValue(false),
            "endCursor" to RecordValue.ScalarValue(endCursor),
            "startCursor" to RecordValue.ScalarValue("c0"),
        ),
    )

    @Test
    fun forwardMergeDoesNotCopyAccumulatedEdgesIntoDelta() {
        val prevCount = 100
        val records = mutableMapOf<String, Record?>()
        val prevEdgeIDs = (0 until prevCount).map { "client:conn:edges:$it" }
        records[ROOT_ID] = Record(
            ROOT_ID, ROOT_TYPE,
            mutableMapOf(
                "__Feed_feed_connection" to RecordValue.LinkedRecordRef("client:conn"),
                "feed" to RecordValue.LinkedRecordRef("server:conn2"),
            ),
        )
        records["client:conn"] = Record(
            "client:conn", "PostConnection",
            mutableMapOf(
                "edges" to RecordValue.LinkedRecordListRef(prevEdgeIDs),
                "pageInfo" to RecordValue.LinkedRecordRef("client:conn:pageInfo"),
                "__connection_next_edge_index" to RecordValue.ScalarValue(prevCount),
            ),
        )
        records["client:conn:pageInfo"] = pageInfo("client:conn:pageInfo", "c99")
        for (i in 0 until prevCount) {
            records[prevEdgeIDs[i]] = edge(prevEdgeIDs[i], "p$i", "c$i")
            records["p$i"] = Record("p$i", "Post", mutableMapOf("id" to RecordValue.ScalarValue("p$i")))
        }
        // Next server page: one duplicate node (p99) and one new node.
        records["server:conn2"] = Record(
            "server:conn2", "PostConnection",
            mutableMapOf(
                "edges" to RecordValue.LinkedRecordListRef(
                    listOf("server:edge99", "server:edge100"),
                ),
                "pageInfo" to RecordValue.LinkedRecordRef("server:pageInfo2"),
            ),
        )
        records["server:edge99"] = edge("server:edge99", "p99", "c99")
        records["server:edge100"] = edge("server:edge100", "p100", "c100")
        records["p100"] = Record("p100", "Post", mutableMapOf("id" to RecordValue.ScalarValue("p100")))
        records["server:pageInfo2"] = pageInfo("server:pageInfo2", "c100")

        val base = RecordSource(records)
        val overlay = OverlayRecordSource(base)
        val proxy = RecordSourceProxy(overlay)
        ConnectionHandler.update(
            proxy,
            HandleFieldPayload(
                dataID = ROOT_ID,
                fieldKey = "feed",
                handleKey = "__Feed_feed_connection",
                handle = "connection",
                args = mapOf("after" to "c99", "first" to 2),
                filters = null,
            ),
        )

        val deltaIDs = overlay.deltaEntries().keys
        assertTrue(
            deltaIDs.intersect(prevEdgeIDs.toSet()).isEmpty(),
            "accumulated edges must not be copied into the delta: " +
                deltaIDs.intersect(prevEdgeIDs.toSet()),
        )
        assertTrue(
            deltaIDs.size < 10,
            "delta should be O(page), not O(accumulated): $deltaIDs",
        )
        val mergedIDs = overlay.get("client:conn")?.getLinkedRecordIds("edges").orEmpty()
        assertEquals(prevCount + 1, mergedIDs.size, "duplicate node deduped, new node appended")
        assertEquals(prevEdgeIDs, mergedIDs.dropLast(1))
        // Cloned server edge for the new node gets the next index after
        // the deduped clone consumed one (relay-runtime allocation).
        assertEquals("client:conn:edges:101", mergedIDs.last())
        assertEquals(
            "c100",
            overlay.get("client:conn:pageInfo")?.getScalar("endCursor"),
        )
    }

    @Test
    fun deleteNodeAndInsertDoNotCopyOtherEdges() {
        val records = mutableMapOf<String, Record?>()
        val edgeIDs = (0 until 50).map { "e$it" }
        records["conn"] = Record(
            "conn", "PostConnection",
            mutableMapOf("edges" to RecordValue.LinkedRecordListRef(edgeIDs)),
        )
        for (i in 0 until 50) {
            records[edgeIDs[i]] = edge(edgeIDs[i], "p$i", "c$i")
        }
        val overlay = OverlayRecordSource(RecordSource(records))
        val proxy = RecordSourceProxy(overlay)
        val connection = proxy.get("conn")!!

        ConnectionHandler.deleteNode(connection, "p25")
        var deltaIDs = overlay.deltaEntries().keys
        assertTrue(
            deltaIDs.intersect(edgeIDs.toSet()).isEmpty(),
            "deleteNode delta must not contain edge copies: $deltaIDs",
        )
        assertEquals(49, overlay.get("conn")?.getLinkedRecordIds("edges")?.size)

        val newEdge = proxy.create("eNew", "PostEdge")
        newEdge.setValue("cNew", "cursor")
        ConnectionHandler.insertEdgeAfter(connection, newEdge, cursor = "c10")
        deltaIDs = overlay.deltaEntries().keys
        assertTrue(
            deltaIDs.intersect(edgeIDs.toSet()).isEmpty(),
            "insertEdgeAfter delta must not contain edge copies: $deltaIDs",
        )
        val ids = overlay.get("conn")?.getLinkedRecordIds("edges").orEmpty()
        assertEquals(50, ids.size)
        assertEquals("eNew", ids[11])
    }
}
