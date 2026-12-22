package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Parity 07: fetch-policy semantics, stale/invalidation, cached-first emission. */
class FetchPolicySemanticsTest {

    private val userQuery = object : RelayQuery<String> {
        override val request = ConcreteRequest(
            params = RequestParameters(name = "UserQuery", operationKind = OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            NormalizationSelection.ScalarField(name = "id"),
                            NormalizationSelection.ScalarField(name = "name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "UserQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            ReaderSelection.ScalarField(name = "id"),
                            ReaderSelection.ScalarField(name = "name"),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String =
            (raw["user"] as Map<String, Any?>)["name"] as String
    }

    private inner class Fixture(var name: String = "Alice", var fail: Boolean = false) {
        var networkCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                networkCalls++
                if (fail) error("network down")
                GraphQLResponse(data = mapOf("user" to mapOf("id" to "1", "name" to name)))
            }),
            store = RelayStore(),
        )
        val operation get() = OperationDescriptor(userQuery.request)
    }

    @Test
    fun defaultFetchPolicyIsStoreOrNetwork() = runTest {
        val f = Fixture()
        assertEquals("Alice", fetchQuery(f.env, userQuery))
        assertEquals(1, f.networkCalls)
        f.name = "Bob"
        // Default policy serves fresh cache without touching the network.
        assertEquals("Alice", fetchQuery(f.env, userQuery))
        assertEquals(1, f.networkCalls)
    }

    @Test
    fun storeAndNetworkFlowEmitsCachedFirstThenNetwork() = runTest {
        val f = Fixture()
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        f.name = "Bob"
        val emissions = fetchQueryFlow(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK).toList()
        assertEquals(listOf("Alice", "Bob"), emissions)
        assertEquals(2, f.networkCalls)
    }

    @Test
    fun storeAndNetworkFlowWithoutCacheEmitsOnlyNetwork() = runTest {
        val f = Fixture()
        val emissions = fetchQueryFlow(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK).toList()
        assertEquals(listOf("Alice"), emissions)
    }

    @Test
    fun storeAndNetworkFlowEmitsCachedThenPropagatesNetworkError() = runTest {
        val f = Fixture()
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        f.fail = true
        val emissions = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            fetchQueryFlow(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK)
                .collect { emissions.add(it) }
        }
        assertEquals(listOf("Alice"), emissions)
    }

    @Test
    fun staleDataRefetchedByStoreOrNetworkButServedByStoreOnly() = runTest {
        val f = Fixture()
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        f.env.store.invalidateStore()
        assertEquals(Availability.STALE, f.env.store.check(f.operation))

        // STORE_ONLY serves stale data, no network.
        f.name = "Bob"
        assertEquals("Alice", fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_ONLY))
        assertEquals(1, f.networkCalls)

        // STORE_OR_NETWORK refetches stale data and clears staleness.
        assertEquals("Bob", fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_OR_NETWORK))
        assertEquals(2, f.networkCalls)
        assertEquals(Availability.AVAILABLE, f.env.store.check(f.operation))
    }

    @Test
    fun invalidateRecordMarksOnlyThatOperationStaleAndRepublishClears() = runTest {
        val f = Fixture()
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        f.env.store.invalidateRecord("1")
        assertEquals(Availability.STALE, f.env.store.check(f.operation))
        // Cached-first flow still emits the stale value before refetching.
        f.name = "Bob"
        val emissions = fetchQueryFlow(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK).toList()
        assertEquals(listOf("Alice", "Bob"), emissions)
        assertEquals(Availability.AVAILABLE, f.env.store.check(f.operation))
    }

    @Test
    fun invalidateRecordOnMissingRecordIsNoOpAndStaleBeatsMissing() = runTest {
        val f = Fixture()
        f.env.store.invalidateRecord("nope")
        assertEquals(Availability.MISSING, f.env.store.check(f.operation))
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        f.env.store.invalidateStore()
        // Stale beats missing (golden-trace batch2): relay-runtime
        // RelayModernStore.check returns stale for a global invalidation
        // newer than the operation write before running DataChecker, so
        // an operation selecting a never-fetched field is STALE, not
        // MISSING, once the store has been globally invalidated.
        val widerOp = OperationDescriptor(
            userQuery.request.copy(
                fragment = userQuery.request.fragment.copy(
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "user",
                            selections = listOf(
                                ReaderSelection.ScalarField(name = "name"),
                                ReaderSelection.ScalarField(name = "email"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(Availability.STALE, f.env.store.check(widerOp))
    }

    @Test
    fun commitUpdateInvalidateStoreProxyMarksStale() = runTest {
        val f = Fixture()
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        commitLocalUpdate(f.env) { it.invalidateStore() }
        assertEquals(Availability.STALE, f.env.store.check(f.operation))
    }

    @Test
    fun networkOnlyAlwaysFetchesAndStoreAndNetworkSuspendReturnsFresh() = runTest {
        val f = Fixture()
        fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        f.name = "Bob"
        assertEquals("Bob", fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK))
        assertEquals(2, f.networkCalls)
        f.name = "Carol"
        assertEquals("Carol", fetchQuery(f.env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY))
        assertEquals(3, f.networkCalls)
    }
}
