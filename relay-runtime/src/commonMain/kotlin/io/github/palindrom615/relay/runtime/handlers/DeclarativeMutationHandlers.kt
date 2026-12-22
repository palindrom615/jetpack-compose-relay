package io.github.palindrom615.relay.runtime.handlers

import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.Handler
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy

/**
 * Relay `@deleteRecord` declarative mutation handler.
 */
public object DeleteRecordHandler : Handler {
    public const val HANDLE_NAME: String = "deleteRecord"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        for (idToDelete in handleFieldIds(store, payload)) {
            store.delete(idToDelete)
        }
    }
}

/**
 * IDs carried by a declarative handle field: the payload-delivered
 * [HandleFieldPayload.fieldValue] (single ID or list of IDs) when present,
 * falling back to reading the record for hand-built payloads.
 */
internal fun handleFieldIds(store: RecordSourceProxy, payload: HandleFieldPayload): List<DataID> {
    when (val value = payload.fieldValue) {
        is DataID -> return listOf(value)
        is List<*> -> return value.filterIsInstance<DataID>()
    }
    val record = store.get(payload.dataID) ?: return emptyList()
    return when (val value = record.getValue(payload.fieldKey)) {
        is DataID -> listOf(value)
        is List<*> -> value.filterIsInstance<DataID>()
        else -> listOfNotNull(record.getLinkedRecordByStorageKey(payload.fieldKey)?.dataID)
    }
}

/**
 * Relay `@appendEdge` declarative mutation handler.
 */
public object AppendEdgeHandler : Handler {
    public const val HANDLE_NAME: String = "appendEdge"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val edge = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        val serverNodeID = edge.getLinkedRecordId("node")
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            // relay-runtime clones the server edge into the client
            // connection (edges:<nextIndex>) and skips nodes already present.
            val alreadyPresent = serverNodeID != null &&
                connection.getLinkedRecordIds("edges").orEmpty().any { edgeID ->
                    edgeID != null &&
                        connection.childLinkedRecordId(edgeID, "node") == serverNodeID
                }
            if (alreadyPresent) continue
            val clientEdge = ConnectionHandler.buildConnectionEdge(store, connection, edge)
            ConnectionHandler.insertEdgeAfter(connection, clientEdge)
        }
    }
}

/**
 * Relay `@prependEdge` declarative mutation handler.
 */
public object PrependEdgeHandler : Handler {
    public const val HANDLE_NAME: String = "prependEdge"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val edge = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        val serverNodeID = edge.getLinkedRecordId("node")
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            // relay-runtime clones the server edge into the client
            // connection (edges:<nextIndex>) and skips nodes already present.
            val alreadyPresent = serverNodeID != null &&
                connection.getLinkedRecordIds("edges").orEmpty().any { edgeID ->
                    edgeID != null &&
                        connection.childLinkedRecordId(edgeID, "node") == serverNodeID
                }
            if (alreadyPresent) continue
            val clientEdge = ConnectionHandler.buildConnectionEdge(store, connection, edge)
            ConnectionHandler.insertEdgeBefore(connection, clientEdge)
        }
    }
}

/**
 * Relay `@appendNode` declarative mutation handler: creates an edge from the returned node
 * and appends it to each target connection.
 */
public object AppendNodeHandler : Handler {
    public const val HANDLE_NAME: String = "appendNode"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val node = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        val edgeType = (payload.args["edgeTypeName"] as? String) ?: "${node.typename}Edge"
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            // Skip nodes already in the connection (loop8, matching
            // @appendEdge): re-delivered mutations must not duplicate
            // the edge.
            val alreadyPresent = connection.getLinkedRecordIds("edges").orEmpty()
                .any { edgeID ->
                    edgeID != null &&
                        connection.childLinkedRecordId(edgeID, "node") == node.dataID
                }
            if (alreadyPresent) continue
            val edge = ConnectionHandler.createEdge(store, connection, node, edgeType)
            ConnectionHandler.insertEdgeAfter(connection, edge)
        }
    }
}

/**
 * Relay `@prependNode` declarative mutation handler: creates an edge from the returned node
 * and prepends it to each target connection.
 */
public object PrependNodeHandler : Handler {
    public const val HANDLE_NAME: String = "prependNode"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val node = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        val edgeType = (payload.args["edgeTypeName"] as? String) ?: "${node.typename}Edge"
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            val alreadyPresent = connection.getLinkedRecordIds("edges").orEmpty()
                .any { edgeID ->
                    edgeID != null &&
                        connection.childLinkedRecordId(edgeID, "node") == node.dataID
                }
            if (alreadyPresent) continue
            val edge = ConnectionHandler.createEdge(store, connection, node, edgeType)
            ConnectionHandler.insertEdgeBefore(connection, edge)
        }
    }
}

/**
 * Relay `@deleteEdge` declarative mutation handler: deletes a node ID from each target connection.
 */
public object DeleteEdgeHandler : Handler {
    public const val HANDLE_NAME: String = "deleteEdge"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val nodeIds = handleFieldIds(store, payload)
        if (nodeIds.isEmpty()) return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            for (nodeId in nodeIds) {
                ConnectionHandler.deleteNode(connection, nodeId)
            }
        }
    }
}
