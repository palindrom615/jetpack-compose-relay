package io.relaykotlin.runtime.handlers

import io.relaykotlin.runtime.store.DataID
import io.relaykotlin.runtime.store.HandleFieldPayload
import io.relaykotlin.runtime.store.Handler
import io.relaykotlin.runtime.store.RecordSourceProxy

/**
 * Relay `@deleteRecord` declarative mutation handler.
 */
object DeleteRecordHandler : Handler {
    const val HANDLE_NAME = "deleteRecord"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val idToDelete = (record.getValue(payload.fieldKey) as? DataID)
            ?: record.getLinkedRecordByStorageKey(payload.fieldKey)?.dataID
            ?: return
        store.delete(idToDelete)
    }
}

/**
 * Relay `@appendEdge` declarative mutation handler.
 */
object AppendEdgeHandler : Handler {
    const val HANDLE_NAME = "appendEdge"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val edge = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            ConnectionHandler.insertEdgeAfter(connection, edge)
        }
    }
}

/**
 * Relay `@prependEdge` declarative mutation handler.
 */
object PrependEdgeHandler : Handler {
    const val HANDLE_NAME = "prependEdge"

    override fun update(store: RecordSourceProxy, payload: HandleFieldPayload) {
        val record = store.get(payload.dataID) ?: return
        val edge = record.getLinkedRecordByStorageKey(payload.fieldKey) ?: return
        @Suppress("UNCHECKED_CAST")
        val connectionIDs = payload.args["connections"] as? List<DataID> ?: return
        for (connID in connectionIDs) {
            val connection = store.get(connID) ?: continue
            ConnectionHandler.insertEdgeBefore(connection, edge)
        }
    }
}
