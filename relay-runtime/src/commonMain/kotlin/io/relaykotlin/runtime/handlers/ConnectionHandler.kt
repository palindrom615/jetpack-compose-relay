package io.relaykotlin.runtime.handlers

import io.relaykotlin.runtime.store.DataID
import io.relaykotlin.runtime.store.HandleFieldPayload
import io.relaykotlin.runtime.store.Handler
import io.relaykotlin.runtime.store.RecordProxy
import io.relaykotlin.runtime.store.RecordSourceProxy
import io.relaykotlin.runtime.store.StorageKey
import io.relaykotlin.runtime.store.generateClientID

/**
 * Relay `@connection` handler, mirroring relay-runtime's `ConnectionHandler`
 * semantics (verified by the cross-language golden traces in
 * `tools/golden-traces`):
 *
 * - The client connection record ID is
 *   `generateClientID(parentID, handleKey)` (e.g.
 *   `client:root:__Feed_feed_connection`), matching `getConnectionID`.
 * - Server edges are cloned into client edge records
 *   (`<connectionID>:edges:<n>`, counter in `__connection_next_edge_index`)
 *   and pageInfo is cloned (`<connectionID>:pageInfo`) with
 *   hasNextPage/hasPreviousPage/endCursor/startCursor defaults, so later
 *   server payloads cannot mutate the merged client connection in place.
 * - Forward merge requires `after` to equal the current endCursor (or fill
 *   the current page); backward merge requires `before` to equal the current
 *   startCursor; otherwise the update is a no-op (relay-runtime warns).
 *   Merging deduplicates by node ID. A refetch (no after/before) replaces
 *   the edges and copies server pageInfo wholesale.
 */
object ConnectionHandler : Handler {
    const val HANDLE_NAME = "connection"

    private const val EDGES = "edges"
    private const val NODE = "node"
    private const val CURSOR = "cursor"
    private const val PAGE_INFO = "pageInfo"
    private const val PAGE_INFO_TYPE = "PageInfo"
    private const val HAS_NEXT_PAGE = "hasNextPage"
    private const val HAS_PREV_PAGE = "hasPreviousPage"
    private const val END_CURSOR = "endCursor"
    private const val START_CURSOR = "startCursor"
    private const val NEXT_EDGE_INDEX = "__connection_next_edge_index"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val serverConnection = record.getLinkedRecordByStorageKey(payload.fieldKey)
        val serverPageInfo = serverConnection?.getLinkedRecord(PAGE_INFO)
        if (serverConnection == null) {
            record.setLinkedRecordByStorageKey(null, payload.handleKey)
            return
        }

        val clientConnectionID = generateClientID(record.dataID, payload.handleKey)
        val clientConnectionField = record.getLinkedRecordByStorageKey(payload.handleKey)
        val clientConnection = clientConnectionField ?: store.get(clientConnectionID)
        var clientPageInfo = clientConnection?.getLinkedRecord(PAGE_INFO)

        if (clientConnection == null) {
            val connection = store.create(clientConnectionID, serverConnection.typename)
            connection.setValue(0, NEXT_EDGE_INDEX)
            connection.copyFieldsFrom(serverConnection)
            serverConnection.getLinkedRecords(EDGES)?.let { serverEdges ->
                connection.setLinkedRecords(
                    serverEdges.map { edge -> edge?.let { buildConnectionEdge(store, connection, it) } },
                    EDGES,
                )
            }
            record.setLinkedRecordByStorageKey(connection, payload.handleKey)

            clientPageInfo = store.create(
                generateClientID(connection.dataID, PAGE_INFO),
                PAGE_INFO_TYPE,
            )
            clientPageInfo.setValue(false, HAS_NEXT_PAGE)
            clientPageInfo.setValue(false, HAS_PREV_PAGE)
            clientPageInfo.setValue(null, END_CURSOR)
            clientPageInfo.setValue(null, START_CURSOR)
            if (serverPageInfo != null) {
                clientPageInfo.copyFieldsFrom(serverPageInfo)
            }
            connection.setLinkedRecord(clientPageInfo, PAGE_INFO)
            return
        }

        if (clientConnectionField == null) {
            record.setLinkedRecordByStorageKey(clientConnection, payload.handleKey)
        }
        val serverEdges = serverConnection.getLinkedRecords(EDGES)
            ?.map { edge -> edge?.let { buildConnectionEdge(store, clientConnection, it) } }
        val prevEdges = clientConnection.getLinkedRecords(EDGES)
        val prevPageInfo = clientConnection.getLinkedRecord(PAGE_INFO)
        clientConnection.copyFieldsFrom(serverConnection)
        if (prevEdges != null) {
            clientConnection.setLinkedRecords(prevEdges, EDGES)
        }
        if (prevPageInfo != null) {
            clientConnection.setLinkedRecord(prevPageInfo, PAGE_INFO)
        }

        val after = payload.args["after"] as? String
        val before = payload.args["before"] as? String
        var nextEdges: List<RecordProxy?>? = null
        if (prevEdges != null && serverEdges != null) {
            when {
                after != null -> {
                    val clientEndCursor = clientPageInfo?.getValue(END_CURSOR) as? String
                    val serverEndCursor = serverPageInfo?.getValue(END_CURSOR) as? String
                    val isAddingEdgesAfterCurrentPage =
                        clientPageInfo != null && after == clientEndCursor
                    val isFillingOutCurrentPage =
                        clientPageInfo != null && clientEndCursor == serverEndCursor
                    if (isAddingEdgesAfterCurrentPage || isFillingOutCurrentPage) {
                        val nodeIDs = mutableSetOf<DataID>()
                        val merged = mutableListOf<RecordProxy?>()
                        mergeEdges(prevEdges, merged, nodeIDs)
                        mergeEdges(serverEdges, merged, nodeIDs)
                        nextEdges = merged
                    } else {
                        // relay-runtime warns: edges must be fetched from the
                        // end of the list. The update is dropped.
                        return
                    }
                }
                before != null -> {
                    if (clientPageInfo != null &&
                        before == (clientPageInfo.getValue(START_CURSOR) as? String)
                    ) {
                        val nodeIDs = mutableSetOf<DataID>()
                        val merged = mutableListOf<RecordProxy?>()
                        mergeEdges(serverEdges, merged, nodeIDs)
                        mergeEdges(prevEdges, merged, nodeIDs)
                        nextEdges = merged
                    } else {
                        return
                    }
                }
                else -> nextEdges = serverEdges
            }
        } else if (serverEdges != null) {
            nextEdges = serverEdges
        } else {
            nextEdges = prevEdges
        }
        if (nextEdges != null && nextEdges !== prevEdges) {
            clientConnection.setLinkedRecords(nextEdges, EDGES)
        }

        if (clientPageInfo != null && serverPageInfo != null) {
            when {
                after == null && before == null ->
                    clientPageInfo.copyFieldsFrom(serverPageInfo)
                before != null || (after == null && payload.args["last"] != null) -> {
                    clientPageInfo.setValue(
                        serverPageInfo.getValue(HAS_PREV_PAGE) == true,
                        HAS_PREV_PAGE,
                    )
                    (serverPageInfo.getValue(START_CURSOR) as? String)?.let {
                        clientPageInfo.setValue(it, START_CURSOR)
                    }
                }
                after != null || (before == null && payload.args["first"] != null) -> {
                    clientPageInfo.setValue(
                        serverPageInfo.getValue(HAS_NEXT_PAGE) == true,
                        HAS_NEXT_PAGE,
                    )
                    (serverPageInfo.getValue(END_CURSOR) as? String)?.let {
                        clientPageInfo.setValue(it, END_CURSOR)
                    }
                }
            }
        }
    }

    fun buildConnectionEdge(
        store: RecordSourceProxy,
        connection: RecordProxy,
        edge: RecordProxy,
    ): RecordProxy {
        // Connections created by ConnectionHandler.update always carry
        // __connection_next_edge_index; hand-built/local connections may not,
        // in which case continue after the existing edges.
        val edgeIndex = (connection.getValue(NEXT_EDGE_INDEX) as? Number)?.toInt()
            ?: connection.getLinkedRecords(EDGES)?.size
            ?: 0
        val edgeID = generateClientID(connection.dataID, EDGES, edgeIndex)
        val connectionEdge = store.create(edgeID, edge.typename)
        connectionEdge.copyFieldsFrom(edge)
        if (connectionEdge.getValue(CURSOR) == null) {
            connectionEdge.setValue(null, CURSOR)
        }
        connection.setValue(edgeIndex + 1, NEXT_EDGE_INDEX)
        return connectionEdge
    }

    private fun mergeEdges(
        sourceEdges: List<RecordProxy?>,
        targetEdges: MutableList<RecordProxy?>,
        nodeIDs: MutableSet<DataID>,
    ) {
        for (edge in sourceEdges) {
            if (edge == null) continue
            val nodeID = edge.getLinkedRecordId(NODE)
            if (nodeID != null) {
                if (nodeID in nodeIDs) continue
                nodeIDs.add(nodeID)
            }
            targetEdges.add(edge)
        }
    }

    fun getConnection(
        record: RecordProxy,
        key: String,
        filters: Map<String, Any?>? = null,
    ): RecordProxy? {
        val handleKey = StorageKey.formatHandle(key, HANDLE_NAME, filters)
        return record.getLinkedRecordByStorageKey(handleKey)
    }

    /** Mirrors relay-runtime `ConnectionHandler.getConnectionID`. */
    fun getConnectionID(
        recordID: DataID,
        key: String,
        filters: Map<String, Any?>? = null,
    ): DataID {
        val handleKey = StorageKey.formatHandle(key, HANDLE_NAME, filters)
        return generateClientID(recordID, handleKey)
    }

    fun createEdge(
        store: RecordSourceProxy,
        connection: RecordProxy,
        node: RecordProxy,
        edgeType: String,
    ): RecordProxy {
        val edgeID = generateClientID(connection.dataID, node.dataID)
        val edge = store.get(edgeID) ?: store.create(edgeID, edgeType)
        edge.setLinkedRecord(node, NODE)
        if (edge.getValue(CURSOR) == null) {
            edge.setValue(null, CURSOR)
        }
        return edge
    }

    fun insertEdgeAfter(
        connection: RecordProxy,
        newEdge: RecordProxy,
        cursor: String? = null,
    ) {
        val edges = connection.getLinkedRecords(EDGES)
        if (edges == null) {
            connection.setLinkedRecords(listOf(newEdge), EDGES)
            return
        }
        if (cursor == null) {
            connection.setLinkedRecords(edges + newEdge, EDGES)
            return
        }
        val nextEdges = mutableListOf<RecordProxy?>()
        var foundCursor = false
        for (edge in edges) {
            nextEdges.add(edge)
            if (edge != null && cursor == edge.getValue(CURSOR)) {
                nextEdges.add(newEdge)
                foundCursor = true
            }
        }
        if (!foundCursor) {
            nextEdges.add(newEdge)
        }
        connection.setLinkedRecords(nextEdges, EDGES)
    }

    fun insertEdgeBefore(
        connection: RecordProxy,
        newEdge: RecordProxy,
        cursor: String? = null,
    ) {
        val edges = connection.getLinkedRecords(EDGES)
        if (edges == null) {
            connection.setLinkedRecords(listOf(newEdge), EDGES)
            return
        }
        if (cursor == null) {
            connection.setLinkedRecords(listOf(newEdge) + edges, EDGES)
            return
        }
        val nextEdges = mutableListOf<RecordProxy?>()
        var foundCursor = false
        for (edge in edges) {
            if (edge != null && cursor == edge.getValue(CURSOR)) {
                nextEdges.add(newEdge)
                foundCursor = true
            }
            nextEdges.add(edge)
        }
        if (!foundCursor) {
            nextEdges.add(0, newEdge)
        }
        connection.setLinkedRecords(nextEdges, EDGES)
    }

    fun deleteNode(connection: RecordProxy, nodeID: DataID) {
        val edges = connection.getLinkedRecords(EDGES) ?: return
        // Compare raw linked IDs, not resolved records: @deleteRecord may
        // already have deleted the node record before @deleteEdge runs.
        // (relay-runtime resolves the node record and so cannot delete the
        // edge in that order; this is a deliberate superset, parity item 06.)
        val filtered = edges.filter { edge -> edge?.getLinkedRecordId(NODE) != nodeID }
        if (filtered.size != edges.size) {
            connection.setLinkedRecords(filtered, EDGES)
        }
    }
}
