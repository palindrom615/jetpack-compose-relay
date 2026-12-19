package io.relaykotlin.runtime.handlers

import io.relaykotlin.runtime.store.CLIENT_ID_PREFIX
import io.relaykotlin.runtime.store.DataID
import io.relaykotlin.runtime.store.HandleFieldPayload
import io.relaykotlin.runtime.store.Handler
import io.relaykotlin.runtime.store.RecordProxy
import io.relaykotlin.runtime.store.RecordSourceProxy
import io.relaykotlin.runtime.store.StorageKey

/**
 * Relay-compatible `@connection` handler supporting initial loads, forward/backward
 * cursor pagination with deduplication, and imperative edge mutation helpers.
 */
object ConnectionHandler : Handler {
    const val HANDLE_NAME = "connection"

    private const val EDGES = "edges"
    private const val NODE = "node"
    private const val CURSOR = "cursor"
    private const val PAGE_INFO = "pageInfo"
    private const val HAS_NEXT_PAGE = "hasNextPage"
    private const val HAS_PREV_PAGE = "hasPreviousPage"
    private const val END_CURSOR = "endCursor"
    private const val START_CURSOR = "startCursor"

    private var nextClientEdgeId = 0

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val serverConnection = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        val existingConnection = record.getLinkedRecordByStorageKey(payload.handleKey)

        val after = payload.args["after"] as? String
        val before = payload.args["before"] as? String

        if (existingConnection == null || (after == null && before == null)) {
            // Initial load or full refetch: create/replace client connection record
            val connId = "${CLIENT_ID_PREFIX}${payload.dataID}:${payload.handleKey}"
            val clientConnection = store.get(connId) ?: store.create(connId, serverConnection.typename)
            clientConnection.copyFieldsFrom(serverConnection)
            record.setLinkedRecordByStorageKey(clientConnection, payload.handleKey)
            return
        }

        val prevEdges = existingConnection.getLinkedRecords(EDGES).orEmpty().filterNotNull()
        val nextEdges = serverConnection.getLinkedRecords(EDGES).orEmpty().filterNotNull()
        val prevNodeIds = prevEdges.mapNotNull { it.getLinkedRecordId(NODE) }.toSet()

        val dedupedNextEdges = nextEdges.filter { edge ->
            val nodeId = edge.getLinkedRecordId(NODE)
            nodeId == null || nodeId !in prevNodeIds
        }

        val mergedEdges = when {
            after != null -> prevEdges + dedupedNextEdges
            before != null -> dedupedNextEdges + prevEdges
            else -> nextEdges
        }
        existingConnection.setLinkedRecords(mergedEdges, EDGES)

        // Merge pageInfo
        val existingPageInfo = existingConnection.getLinkedRecord(PAGE_INFO)
        val serverPageInfo = serverConnection.getLinkedRecord(PAGE_INFO)
        if (existingPageInfo != null && serverPageInfo != null) {
            // Only overwrite with non-null values: a pageInfo selection that
            // omits a field must not erase previously known pagination state.
            if (after != null) {
                serverPageInfo.getValue(HAS_NEXT_PAGE)?.let { existingPageInfo.setValue(it, HAS_NEXT_PAGE) }
                serverPageInfo.getValue(END_CURSOR)?.let { existingPageInfo.setValue(it, END_CURSOR) }
            } else if (before != null) {
                serverPageInfo.getValue(HAS_PREV_PAGE)?.let { existingPageInfo.setValue(it, HAS_PREV_PAGE) }
                serverPageInfo.getValue(START_CURSOR)?.let { existingPageInfo.setValue(it, START_CURSOR) }
            }
        } else if (serverPageInfo != null) {
            existingConnection.setLinkedRecord(serverPageInfo, PAGE_INFO)
        }
    }

    fun getConnection(
        record: RecordProxy,
        key: String,
        filters: Map<String, Any?>? = null,
    ): RecordProxy? {
        val handleKey = StorageKey.formatHandle(key, filters)
        return record.getLinkedRecordByStorageKey(handleKey)
    }

    fun createEdge(
        store: RecordSourceProxy,
        connection: RecordProxy,
        node: RecordProxy,
        edgeType: String,
    ): RecordProxy {
        val edgeId = "${CLIENT_ID_PREFIX}${connection.dataID}:edge:${node.dataID}:${nextClientEdgeId++}"
        val edge = store.create(edgeId, edgeType)
        edge.setLinkedRecord(node, NODE)
        return edge
    }

    fun insertEdgeAfter(
        connection: RecordProxy,
        newEdge: RecordProxy,
        cursor: String? = null,
    ) {
        val edges = connection.getLinkedRecords(EDGES).orEmpty().toMutableList()
        if (cursor == null) {
            edges.add(newEdge)
        } else {
            val index = edges.indexOfFirst { it?.getValue(CURSOR) == cursor }
            if (index >= 0) {
                edges.add(index + 1, newEdge)
            } else {
                edges.add(newEdge)
            }
        }
        connection.setLinkedRecords(edges, EDGES)
    }

    fun insertEdgeBefore(
        connection: RecordProxy,
        newEdge: RecordProxy,
        cursor: String? = null,
    ) {
        val edges = connection.getLinkedRecords(EDGES).orEmpty().toMutableList()
        if (cursor == null) {
            edges.add(0, newEdge)
        } else {
            val index = edges.indexOfFirst { it?.getValue(CURSOR) == cursor }
            if (index >= 0) {
                edges.add(index, newEdge)
            } else {
                edges.add(0, newEdge)
            }
        }
        connection.setLinkedRecords(edges, EDGES)
    }

    fun deleteNode(connection: RecordProxy, nodeID: DataID) {
        val edges = connection.getLinkedRecords(EDGES).orEmpty()
        // Compare raw linked IDs, not resolved records: @deleteRecord may
        // already have deleted the node record before @deleteEdge runs.
        val filtered = edges.filter { edge ->
            edge?.getLinkedRecordId(NODE) != nodeID
        }
        connection.setLinkedRecords(filtered, EDGES)
    }
}
