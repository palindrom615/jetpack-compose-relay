package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Parity item 06: declarative `@deleteRecord` / `@deleteEdge` end to end.
 * The mutation operation carries ONLY ScalarHandle selections for `id`
 * (no separate ScalarField selection, as relay-compiler emits), so the
 * normalizer itself must deliver the field value to the handlers, and the
 * `connections` directive argument must arrive via `handleArgs`.
 */
class DeclarativeDeleteE2ETest {

    private fun seededStore(): RelayStore = RelayStore(
        RecordSource(
            mapOf(
                "conn1" to Record(
                    "conn1",
                    "PostConnection",
                    mutableMapOf(
                        "edges" to RecordValue.LinkedRecordListRef(listOf("e1", "e2")),
                    ),
                ),
                "e1" to Record(
                    "e1",
                    "PostEdge",
                    mutableMapOf("node" to RecordValue.LinkedRecordRef("p1")),
                ),
                "e2" to Record(
                    "e2",
                    "PostEdge",
                    mutableMapOf("node" to RecordValue.LinkedRecordRef("p2")),
                ),
                "p1" to Record(
                    "p1",
                    "Post",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("p1"),
                        "title" to RecordValue.ScalarValue("First"),
                    ),
                ),
                "p2" to Record(
                    "p2",
                    "Post",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("p2"),
                        "title" to RecordValue.ScalarValue("Second"),
                    ),
                ),
            ),
        ),
    )

    // deletePost { id @deleteRecord @deleteEdge(connections: $connections) }
    // deleteRecord is intentionally first: deleteEdge must still fire even
    // though the payload record (id == deleted post id) is already gone.
    private val deletePostMutation = ConcreteRequest(
        params = RequestParameters("DeletePostMutation", OperationKind.MUTATION),
        operation = NormalizationOperation(
            name = "DeletePostMutation",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "deletePost",
                    concreteType = "DeletePostPayload",
                    selections = listOf(
                        NormalizationSelection.ScalarHandle(
                            name = "id",
                            handle = "deleteRecord",
                            key = "",
                        ),
                        NormalizationSelection.ScalarHandle(
                            name = "id",
                            handle = "deleteEdge",
                            key = "",
                            handleArgs = listOf(
                                NormalizationArgument.Variable("connections", "connections"),
                            ),
                        ),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment("DeletePostMutation", "Mutation"),
    )

    @Test
    fun deleteRecordAndDeleteEdgeFireWithoutSeparateIdSelection() = runTest {
        val store = seededStore()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("deletePost" to mapOf("id" to "p1")))
            }),
            store = store,
        )

        env.executeMutation(
            deletePostMutation,
            variables = mapOf("connections" to listOf("conn1")),
        )

        val snapshot = store.getRecordSourceSnapshot()
        assertTrue(snapshot.isDeleted("p1"), "p1 record must be deleted by @deleteRecord")
        assertEquals("Second", snapshot.get("p2")?.getScalar("title"))

        val connection = snapshot.get("conn1")
        val edgeIds = connection?.getLinkedRecordIds("edges")
        assertEquals(listOf("e2"), edgeIds, "@deleteEdge must remove p1's edge from conn1")

        // Reading the deleted post yields null data, not missing data.
        val postFrag = ReaderFragment(
            name = "PostFrag",
            type = "Post",
            selections = listOf(ReaderSelection.ScalarField("title")),
        )
        val postSnap = store.lookup(SingularReaderSelector("p1", postFrag))
        assertNull(postSnap.data)
        assertTrue(!postSnap.isMissingData)
    }

    @Test
    fun aliasedListValuedDeleteRecordDeletesEveryId() = runTest {
        val store = seededStore()
        val mutation = ConcreteRequest(
            params = RequestParameters("DeletePostsMutation", OperationKind.MUTATION),
            operation = NormalizationOperation(
                name = "DeletePostsMutation",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "deletePosts",
                        concreteType = "DeletePostsPayload",
                        selections = listOf(
                            NormalizationSelection.ScalarHandle(
                                name = "ids",
                                alias = "deletedIds",
                                handle = "deleteRecord",
                                key = "",
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment("DeletePostsMutation", "Mutation"),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(
                    data = mapOf("deletePosts" to mapOf("deletedIds" to listOf("p1", "p2"))),
                )
            }),
            store = store,
        )

        env.executeMutation(mutation)

        val snapshot = store.getRecordSourceSnapshot()
        assertTrue(snapshot.isDeleted("p1"))
        assertTrue(snapshot.isDeleted("p2"))
    }

    @Test
    fun nullHandleValueDeletesNothing() = runTest {
        val store = seededStore()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("deletePost" to mapOf("id" to null)))
            }),
            store = store,
        )

        env.executeMutation(
            deletePostMutation,
            variables = mapOf("connections" to listOf("conn1")),
        )

        val snapshot = store.getRecordSourceSnapshot()
        assertEquals("First", snapshot.get("p1")?.getScalar("title"))
        assertEquals(listOf("e1", "e2"), snapshot.get("conn1")?.getLinkedRecordIds("edges"))
    }

    @Test
    fun normalizerWritesScalarHandleValueAndMergesHandleArgs() {
        val result = RelayResponseNormalizer().normalize(
            deletePostMutation.operation,
            variables = mapOf("connections" to listOf("conn1")),
            data = mapOf("deletePost" to mapOf("id" to "p1")),
        )

        // Value written to the payload record under the field key.
        assertEquals("p1", result.recordSource.get("p1")?.getScalar("id"))

        assertEquals(2, result.handlePayloads.size)
        val deleteEdge = result.handlePayloads.first { it.handle == "deleteEdge" }
        assertEquals("p1", deleteEdge.fieldValue)
        assertEquals(listOf("conn1"), deleteEdge.args["connections"])
    }

    @Test
    fun absentHandleFieldEmitsNoPayloadSoStaleValueCannotFire() {
        // Payload without the handle field at all (partial data): no payload,
        // even though a stale value sits on the record.
        val source = RecordSource(
            mapOf(
                "payload1" to Record(
                    "payload1",
                    "DeletePostPayload",
                    mutableMapOf("id" to RecordValue.ScalarValue("p1")),
                ),
            ),
        )
        val op = NormalizationOperation(
            name = "DeletePostMutation",
            selections = listOf(
                NormalizationSelection.ScalarHandle(name = "id", handle = "deleteRecord", key = ""),
            ),
        )
        val result = RelayResponseNormalizer(source).normalize(
            op,
            variables = emptyMap(),
            data = emptyMap(),
            rootID = "payload1",
            rootType = "DeletePostPayload",
        )
        assertTrue(result.handlePayloads.isEmpty())
    }
}
