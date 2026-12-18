package io.relaykotlin.runtime

import io.relaykotlin.runtime.handlers.AppendNodeHandler
import io.relaykotlin.runtime.handlers.DeleteEdgeHandler
import io.relaykotlin.runtime.handlers.PrependNodeHandler
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.store.HandleFieldPayload
import io.relaykotlin.runtime.store.ROOT_ID
import io.relaykotlin.runtime.store.ROOT_TYPE
import io.relaykotlin.runtime.store.Record
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RecordSourceProxy
import io.relaykotlin.runtime.store.RecordValue
import io.relaykotlin.runtime.store.RelayPublishQueue
import io.relaykotlin.runtime.store.RelayStore
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ported from Meta Relay `RelayPublishQueue-test.js` & `@appendNode`/`@prependNode`/`@deleteEdge` tests.
 */
class RelayPublishQueueAndDeclarativeHandlersTest {

    @Test
    fun publishQueueBatchesUpdatesAndHandlesReentrantCallbackSafely() {
        val store = RelayStore(
            RecordSource(mapOf("u1" to Record("u1", "User", mutableMapOf("step" to RecordValue.ScalarValue(0))))),
        )
        val queue = RelayPublishQueue(store)
        val frag = ReaderFragment("U", "User", selections = listOf(ReaderSelection.ScalarField("step")))
        val snap = store.lookup(SingularReaderSelector("u1", frag))

        val observed = mutableListOf<Int>()
        val sub = store.subscribe(snap) { next ->
            val v = next.data?.get("step") as Int
            observed.add(v)
            if (v == 2) {
                // Re-entrant commit inside subscriber callback
                queue.commitUpdate { proxy -> proxy.get("u1")?.setValue(3, "step") }
                queue.run()
            }
        }

        // Batch two updates into 1 notification (step=2), which re-entrantly queues step=3
        queue.commitUpdate { proxy -> proxy.get("u1")?.setValue(1, "step") }
        queue.commitUpdate { proxy -> proxy.get("u1")?.setValue(2, "step") }
        queue.run()

        assertEquals(listOf(2, 3), observed)
        sub.dispose()
    }

    @Test
    fun appendNodePrependNodeAndDeleteEdgeHandlersWork() {
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(
                    ROOT_ID,
                    ROOT_TYPE,
                    mutableMapOf(
                        "createdTail" to RecordValue.LinkedRecordRef("pTail"),
                        "createdHead" to RecordValue.LinkedRecordRef("pHead"),
                        "removedId" to RecordValue.ScalarValue("p1"),
                    ),
                ),
                "conn1" to Record("conn1", "PostConnection", mutableMapOf("edges" to RecordValue.LinkedRecordListRef(listOf("e1")))),
                "e1" to Record("e1", "PostEdge", mutableMapOf("node" to RecordValue.LinkedRecordRef("p1"))),
                "p1" to Record("p1", "Post"),
                "pTail" to Record("pTail", "Post"),
                "pHead" to Record("pHead", "Post"),
            ),
        )
        val proxy = RecordSourceProxy(source)

        AppendNodeHandler.update(
            proxy,
            HandleFieldPayload(ROOT_ID, "createdTail", "__tail", AppendNodeHandler.HANDLE_NAME, mapOf("connections" to listOf("conn1"), "edgeTypeName" to "PostEdge"), null),
        )
        PrependNodeHandler.update(
            proxy,
            HandleFieldPayload(ROOT_ID, "createdHead", "__head", PrependNodeHandler.HANDLE_NAME, mapOf("connections" to listOf("conn1"), "edgeTypeName" to "PostEdge"), null),
        )
        DeleteEdgeHandler.update(
            proxy,
            HandleFieldPayload(ROOT_ID, "removedId", "__del", DeleteEdgeHandler.HANDLE_NAME, mapOf("connections" to listOf("conn1")), null),
        )

        val conn = proxy.get("conn1")!!
        val nodeIds = conn.getLinkedRecords("edges")!!.map { it?.getLinkedRecord("node")?.dataID }
        assertEquals(listOf("pHead", "pTail"), nodeIds)
    }
}
