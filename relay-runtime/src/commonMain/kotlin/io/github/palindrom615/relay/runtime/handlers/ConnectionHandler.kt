package io.github.palindrom615.relay.runtime.handlers

import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.Handler
import io.github.palindrom615.relay.runtime.store.RecordProxy
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.StorageKey
import io.github.palindrom615.relay.runtime.store.generateClientID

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
public object ConnectionHandler : Handler {
    public const val HANDLE_NAME: String = "connection"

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
        val prevEdgeIDs = clientConnection.getLinkedRecordIds(EDGES)
        val prevPageInfo = clientConnection.getLinkedRecord(PAGE_INFO)
        val after = payload.args["after"] as? String
        val before = payload.args["before"] as? String
        val serverHasEdges = serverConnection.getLinkedRecordIds(EDGES) != null

        // Validate the cursor BEFORE cloning edges or copying fields
        // (loop8): the rejection path previously cloned server edges
        // (orphan records + consumed edge-index counter) and copied
        // server fields onto the client connection, then returned —
        // a partial apply of a dropped update.
        if (prevEdgeIDs != null && serverHasEdges) {
            when {
                after != null -> {
                    val clientEndCursor = clientPageInfo?.getValue(END_CURSOR) as? String
                    val serverEndCursor = serverPageInfo?.getValue(END_CURSOR) as? String
                    val isAddingEdgesAfterCurrentPage =
                        clientPageInfo != null && after == clientEndCursor
                    val isFillingOutCurrentPage =
                        clientPageInfo != null && clientEndCursor == serverEndCursor
                    if (!isAddingEdgesAfterCurrentPage && !isFillingOutCurrentPage) {
                        // relay-runtime warns: edges must be fetched from
                        // the end of the list. The update is dropped,
                        // leaving the client connection untouched.
                        return
                    }
                }
                before != null -> {
                    if (clientPageInfo == null ||
                        before != (clientPageInfo.getValue(START_CURSOR) as? String)
                    ) {
                        return
                    }
                }
                else -> Unit
            }
        }

        // Parity item 26: merge at ID level. Previous edges are read as
        // raw IDs (no RecordProxy per edge, no copy-on-write copy of
        // every accumulated edge record into the publish delta — that
        // made page N cost O(N) copies). Server edges are still cloned
        // via buildConnectionEdge exactly as relay-runtime does
        // (including edge-index allocation for later-deduped edges).
        val serverEdgeIDs = serverConnection.getLinkedRecords(EDGES)
            ?.map { edge -> edge?.let { buildConnectionEdge(store, clientConnection, it).dataID } }
        clientConnection.copyFieldsFrom(serverConnection)
        if (prevEdgeIDs != null) {
            clientConnection.setLinkedRecordIds(prevEdgeIDs, EDGES)
        }
        if (prevPageInfo != null) {
            clientConnection.setLinkedRecord(prevPageInfo, PAGE_INFO)
        } else if (serverPageInfo != null) {
            // No client pageInfo yet: clone the server's instead of
            // aliasing it (copyFieldsFrom above linked the server
            // record directly), so later server payloads cannot mutate
            // the client connection's cursors in place.
            val clonedPageInfo = store.create(
                generateClientID(clientConnection.dataID, PAGE_INFO),
                PAGE_INFO_TYPE,
            )
            clonedPageInfo.setValue(false, HAS_NEXT_PAGE)
            clonedPageInfo.setValue(false, HAS_PREV_PAGE)
            clonedPageInfo.setValue(null, END_CURSOR)
            clonedPageInfo.setValue(null, START_CURSOR)
            clonedPageInfo.copyFieldsFrom(serverPageInfo)
            clientConnection.setLinkedRecord(clonedPageInfo, PAGE_INFO)
            clientPageInfo = clonedPageInfo
        }

        var nextEdgeIDs: List<DataID?>? = null
        if (prevEdgeIDs != null && serverEdgeIDs != null) {
            when {
                after != null -> {
                    val nodeIDs = mutableSetOf<DataID>()
                    val merged = mutableListOf<DataID?>()
                    mergeEdgeIDs(clientConnection, prevEdgeIDs, merged, nodeIDs)
                    mergeEdgeIDs(clientConnection, serverEdgeIDs, merged, nodeIDs)
                    nextEdgeIDs = merged
                }
                before != null -> {
                    val nodeIDs = mutableSetOf<DataID>()
                    val merged = mutableListOf<DataID?>()
                    mergeEdgeIDs(clientConnection, serverEdgeIDs, merged, nodeIDs)
                    mergeEdgeIDs(clientConnection, prevEdgeIDs, merged, nodeIDs)
                    nextEdgeIDs = merged
                }
                else -> nextEdgeIDs = serverEdgeIDs
            }
        } else if (serverEdgeIDs != null) {
            nextEdgeIDs = serverEdgeIDs
        } else {
            nextEdgeIDs = prevEdgeIDs
        }
        if (nextEdgeIDs != null && nextEdgeIDs !== prevEdgeIDs) {
            clientConnection.setLinkedRecordIds(nextEdgeIDs, EDGES)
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

    public fun buildConnectionEdge(
        store: RecordSourceProxy,
        connection: RecordProxy,
        edge: RecordProxy,
    ): RecordProxy {
        // Connections created by ConnectionHandler.update always carry
        // __connection_next_edge_index; hand-built/local connections may not,
        // in which case continue after the existing edges.
        val edgeIndex = (connection.getValue(NEXT_EDGE_INDEX) as? Number)?.toInt()
            ?: connection.getLinkedRecordIds(EDGES)?.size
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

    /**
     * Appends [sourceEdgeIDs] to [targetEdgeIDs], deduplicating by node
     * ID. Node IDs are read through [connection] without copy-on-write,
     * so accumulated edges are never copied into the publish delta.
     * The merged ID list itself is necessarily O(total edges) — it is
     * the connection's new field value — but no per-edge proxy/record
     * copies are made.
     */
    private fun mergeEdgeIDs(
        connection: RecordProxy,
        sourceEdgeIDs: List<DataID?>,
        targetEdgeIDs: MutableList<DataID?>,
        nodeIDs: MutableSet<DataID>,
    ) {
        for (edgeID in sourceEdgeIDs) {
            if (edgeID == null) continue
            val nodeID = connection.childLinkedRecordId(edgeID, NODE)
            if (nodeID != null) {
                if (nodeID in nodeIDs) continue
                nodeIDs.add(nodeID)
            }
            targetEdgeIDs.add(edgeID)
        }
    }

    public fun getConnection(
        record: RecordProxy,
        key: String,
        filters: Map<String, Any?>? = null,
    ): RecordProxy? {
        val handleKey = StorageKey.formatHandle(key, HANDLE_NAME, filters)
        return record.getLinkedRecordByStorageKey(handleKey)
    }

    /** Mirrors relay-runtime `ConnectionHandler.getConnectionID`. */
    public fun getConnectionID(
        recordID: DataID,
        key: String,
        filters: Map<String, Any?>? = null,
    ): DataID {
        val handleKey = StorageKey.formatHandle(key, HANDLE_NAME, filters)
        return generateClientID(recordID, handleKey)
    }

    public fun createEdge(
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

    public fun insertEdgeAfter(
        connection: RecordProxy,
        newEdge: RecordProxy,
        cursor: String? = null,
    ) {
        val edgeIDs = connection.getLinkedRecordIds(EDGES)
        if (edgeIDs == null) {
            connection.setLinkedRecordIds(listOf(newEdge.dataID), EDGES)
            return
        }
        // Inserting the same edge record twice is never correct
        // (@appendNode re-delivery created duplicate entries, loop8).
        if (newEdge.dataID in edgeIDs) return
        if (cursor == null) {
            connection.setLinkedRecordIds(edgeIDs + newEdge.dataID, EDGES)
            return
        }
        val nextEdgeIDs = mutableListOf<DataID?>()
        var foundCursor = false
        for (edgeID in edgeIDs) {
            nextEdgeIDs.add(edgeID)
            if (edgeID != null && cursor == connection.childScalar(edgeID, CURSOR)) {
                nextEdgeIDs.add(newEdge.dataID)
                foundCursor = true
            }
        }
        if (!foundCursor) {
            nextEdgeIDs.add(newEdge.dataID)
        }
        connection.setLinkedRecordIds(nextEdgeIDs, EDGES)
    }

    public fun insertEdgeBefore(
        connection: RecordProxy,
        newEdge: RecordProxy,
        cursor: String? = null,
    ) {
        val edgeIDs = connection.getLinkedRecordIds(EDGES)
        if (edgeIDs == null) {
            connection.setLinkedRecordIds(listOf(newEdge.dataID), EDGES)
            return
        }
        if (newEdge.dataID in edgeIDs) return
        if (cursor == null) {
            connection.setLinkedRecordIds(listOf(newEdge.dataID) + edgeIDs, EDGES)
            return
        }
        val nextEdgeIDs = mutableListOf<DataID?>()
        var foundCursor = false
        for (edgeID in edgeIDs) {
            if (edgeID != null && cursor == connection.childScalar(edgeID, CURSOR)) {
                nextEdgeIDs.add(newEdge.dataID)
                foundCursor = true
            }
            nextEdgeIDs.add(edgeID)
        }
        if (!foundCursor) {
            nextEdgeIDs.add(0, newEdge.dataID)
        }
        connection.setLinkedRecordIds(nextEdgeIDs, EDGES)
    }

    public fun deleteNode(connection: RecordProxy, nodeID: DataID) {
        val edgeIDs = connection.getLinkedRecordIds(EDGES) ?: return
        // Compare raw linked IDs, not resolved records: @deleteRecord may
        // already have deleted the node record before @deleteEdge runs.
        // (relay-runtime resolves the node record and so cannot delete the
        // edge in that order; this is a deliberate superset, parity item 06.)
        // ID-level (item 26): no per-edge proxy/copy-on-write copies.
        val filtered = edgeIDs.filter { edgeID ->
            edgeID == null || connection.childLinkedRecordId(edgeID, NODE) != nodeID
        }
        if (filtered.size != edgeIDs.size) {
            connection.setLinkedRecordIds(filtered, EDGES)
        }
    }
}
