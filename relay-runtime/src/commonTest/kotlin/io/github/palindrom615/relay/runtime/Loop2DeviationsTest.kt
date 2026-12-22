package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.ScalarCodecRegistry
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Loop2 L2-5: deviations closer to relay-runtime JS. */
class Loop2DeviationsTest {

    private fun request(field: String, concreteType: String? = null) = ConcreteRequest(
        params = RequestParameters(name = "Q", operationKind = OperationKind.QUERY),
        operation = NormalizationOperation(
            name = "Q",
            selections = listOf(
                NormalizationSelection.ScalarField(field, concreteType = concreteType),
            ),
        ),
        fragment = ReaderFragment(
            name = "Q",
            type = "Query",
            selections = listOf(ReaderSelection.ScalarField(field, concreteType = concreteType)),
        ),
    )

    @Test
    fun deliverPolicyReturnsPartialDataWithErrors() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(
                    data = mapOf("greeting" to "hi"),
                    errors = listOf(GraphQLError("boom", path = listOf("greeting"))),
                )
            }),
            graphQLErrorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        val response = env.execute(request("greeting"))
        assertEquals("hi", response.data?.get("greeting"))
        assertEquals(1, response.errors?.size)
        val snapshot = env.store.lookup(
            SingularReaderSelector(ROOT_ID, request("greeting").fragment),
        )
        assertEquals("hi", snapshot.data?.get("greeting"))
    }

    @Test
    fun deliverPolicyStillThrowsWhenNoData() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(errors = listOf(GraphQLError("boom")))
            }),
            graphQLErrorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        assertFailsWith<GraphQLResponseException> { env.execute(request("greeting")) }
    }

    @Test
    fun gcReleaseBufferDefaultsToTen() {
        assertEquals(10, RelayStore().gcReleaseBufferSize)
    }

    @Test
    fun queryCacheExpirationStopsRetainProtection() {
        var now = 0L
        val source = RecordSource()
        source.set(
            "1",
            Record("1", "User", mutableMapOf("__typename" to RecordValue.ScalarValue("User"))),
        )
        val store = RelayStore(
            initialSource = source,
            gcReleaseBufferSize = 0,
            queryCacheExpirationTimeMillis = 1000,
            clock = { now },
        )
        val operation = OperationDescriptor(
            request("greeting"),
            root = SingularReaderSelector("1", request("greeting").fragment),
        )
        store.retain(operation)
        store.gc()
        assertTrue(store.getBaseRecordSourceSnapshot().has("1"))
        now = 2000
        store.gc()
        assertTrue(!store.getBaseRecordSourceSnapshot().has("1"))
    }

    data class EpochMillis(val value: Long)

    @Test
    fun scalarCodecDecodesAndRoundTripsPersistence() = runTest {
        val codecs = ScalarCodecRegistry().register<EpochMillis>(
            typeName = "DateTime",
            decode = { EpochMillis((it as Number).toLong()) },
            encode = { it.value },
        )
        val store = RelayStore(scalarCodecs = codecs)
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("createdAt" to 12345))
            }),
            store = store,
        )
        env.execute(request("createdAt", concreteType = "DateTime"))
        val snapshot = env.store.lookup(
            SingularReaderSelector(ROOT_ID, request("createdAt", "DateTime").fragment),
        )
        assertEquals(EpochMillis(12345), snapshot.data?.get("createdAt"))

        val restored = RelayStore.restoreSnapshot(store.exportSnapshot(), scalarCodecs = codecs)
        val restoredSnapshot = restored.lookup(
            SingularReaderSelector(ROOT_ID, request("createdAt", "DateTime").fragment),
        )
        assertEquals(EpochMillis(12345), restoredSnapshot.data?.get("createdAt"))
    }

    @Test
    fun weakLinkedRecordIsCollectedAndReadsNull() {
        val store = RelayStore(gcReleaseBufferSize = 0)
        store.commitUpdate { proxy ->
            val target = proxy.create("weak-target", "User")
            target.setValue("Ada", "name")
            proxy.getRoot().setWeakLinkedRecord(target, "viewer")
        }
        val fragment = ReaderFragment(
            name = "Q",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "viewer",
                    selections = listOf(ReaderSelection.ScalarField("name")),
                ),
            ),
        )
        // Retain root (empty selections = linked-graph marking; weak
        // fields do not mark their target).
        store.retain(OperationDescriptor(request("greeting")))
        val before = store.lookup(SingularReaderSelector(ROOT_ID, fragment))
        assertEquals("Ada", (before.data?.get("viewer") as Map<*, *>)["name"])

        store.gc()
        assertTrue(!store.getBaseRecordSourceSnapshot().has("weak-target"))
        val after = store.lookup(SingularReaderSelector(ROOT_ID, fragment))
        assertNull(after.data?.get("viewer"))
        assertTrue(!after.isMissingData)
    }
}
