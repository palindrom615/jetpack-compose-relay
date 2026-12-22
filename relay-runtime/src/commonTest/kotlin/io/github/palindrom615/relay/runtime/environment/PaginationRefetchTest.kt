package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationArgumentDefinition
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelayRefetchableFragment
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parity 08: pagination/refetch completeness via [PaginationController]. */
class PaginationRefetchTest {

    private val connectionArgs = listOf(
        NormalizationArgument.Variable("first", "count"),
        NormalizationArgument.Variable("after", "cursor"),
        NormalizationArgument.Variable("last", "lastCount"),
        NormalizationArgument.Variable("before", "beforeCursor"),
    )

    private val refetchQuery = object : RelayQuery<Unit> {
        override val request = ConcreteRequest(
            params = RequestParameters("FeedRefetchQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "FeedRefetchQuery",
                argumentDefinitions = listOf(
                    NormalizationArgumentDefinition("nodeId"),
                    NormalizationArgumentDefinition("count"),
                    NormalizationArgumentDefinition("cursor"),
                    NormalizationArgumentDefinition("lastCount"),
                    NormalizationArgumentDefinition("beforeCursor"),
                ),
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "node",
                        args = listOf(NormalizationArgument.Variable("id", "nodeId")),
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.LinkedField(
                                name = "posts",
                                args = connectionArgs,
                                concreteType = "PostConnection",
                                selections = listOf(
                                    NormalizationSelection.LinkedField(
                                        name = "edges",
                                        plural = true,
                                        concreteType = "PostEdge",
                                        selections = listOf(
                                            NormalizationSelection.ScalarField("cursor"),
                                            NormalizationSelection.LinkedField(
                                                name = "node",
                                                concreteType = "Post",
                                                selections = listOf(
                                                    NormalizationSelection.ScalarField("id"),
                                                    NormalizationSelection.ScalarField("title"),
                                                ),
                                            ),
                                        ),
                                    ),
                                    NormalizationSelection.LinkedField(
                                        name = "pageInfo",
                                        concreteType = "PageInfo",
                                        selections = listOf(
                                            NormalizationSelection.ScalarField("hasNextPage"),
                                            NormalizationSelection.ScalarField("endCursor"),
                                            NormalizationSelection.ScalarField("hasPreviousPage"),
                                            NormalizationSelection.ScalarField("startCursor"),
                                        ),
                                    ),
                                ),
                            ),
                            NormalizationSelection.LinkedHandle(
                                name = "posts",
                                args = connectionArgs,
                                handle = ConnectionHandler.HANDLE_NAME,
                                key = "Feed_posts",
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "FeedRefetchQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "node",
                        args = listOf(ReaderArgument.Variable("id", "nodeId")),
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.LinkedField(
                                name = "posts",
                                storageKey = "__Feed_posts_connection",
                                selections = listOf(
                                    ReaderSelection.LinkedField(
                                        name = "edges",
                                        plural = true,
                                        selections = listOf(
                                            ReaderSelection.LinkedField(
                                                name = "node",
                                                selections = listOf(ReaderSelection.ScalarField("title")),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        override fun parseData(raw: Map<String, Any?>) = Unit
    }

    // Fragment deliberately does NOT select pageInfo.
    private val paginationFragment = object : RelayPaginationFragment<FragmentRef<List<String>>, List<String>> {
        override val refetchQuery = this@PaginationRefetchTest.refetchQuery
        override val paginationMetadata = PaginationMetadata(
            connectionKey = "Feed_posts",
            countVariable = "count",
            cursorVariable = "cursor",
            backwardCountVariable = "lastCount",
            backwardCursorVariable = "beforeCursor",
            connectionPath = listOf("posts"),
        )
        override val fragment = ReaderFragment(
            name = "Feed_posts",
            type = "User",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "posts",
                    storageKey = "__Feed_posts_connection",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "edges",
                            plural = true,
                            selections = listOf(
                                ReaderSelection.LinkedField(
                                    name = "node",
                                    selections = listOf(ReaderSelection.ScalarField("title")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): List<String> {
            val posts = raw["posts"] as? Map<String, Any?> ?: return emptyList()
            val edges = posts["edges"] as? List<Map<String, Any?>> ?: return emptyList()
            return edges.mapNotNull { (it["node"] as? Map<String, Any?>)?.get("title") as? String }
        }
    }

    private val fragmentRef: FragmentRef<List<String>> =
        DefaultFragmentRef("u1", mapOf("Feed_posts" to mapOf("count" to 1)))

    private inner class Fixture(
        var includePageInfo: Boolean = true,
        var failNext: Boolean = false,
        var gate: CompletableDeferred<Unit>? = null,
    ) {
        val calls = mutableListOf<Map<String, Any?>>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                calls.add(vars)
                if (failNext) {
                    failNext = false
                    error("network down")
                }
                if (vars["cursor"] == "c1") gate?.await()
                val (edges, pageInfo) = when {
                    vars["beforeCursor"] != null -> listOf(edge("c0", "p0", "Post 0")) to
                        mapOf("hasNextPage" to true, "endCursor" to "c1", "hasPreviousPage" to false, "startCursor" to "c0")
                    vars["cursor"] == "c1" -> listOf(edge("c2", "p2", "Post 2")) to
                        mapOf("hasNextPage" to false, "endCursor" to "c2", "hasPreviousPage" to true, "startCursor" to "c1")
                    else -> listOf(edge("c1", "p1", "Post 1")) to
                        mapOf("hasNextPage" to true, "endCursor" to "c1", "hasPreviousPage" to true, "startCursor" to "c1")
                }
                val posts = mutableMapOf<String, Any?>("edges" to edges)
                if (includePageInfo) posts["pageInfo"] = pageInfo
                GraphQLResponse(data = mapOf("node" to mapOf("id" to "u1", "posts" to posts)))
            }),
            store = RelayStore(),
            // Keep normalization on the test scheduler; Dispatchers.Default
            // would race advanceUntilIdle().
            normalizationDispatcher = Dispatchers.Unconfined,
        )

        private fun edge(cursor: String, id: String, title: String) =
            mapOf("cursor" to cursor, "node" to mapOf("id" to id, "title" to title))

        suspend fun seed() {
            env.execute(refetchQuery.request, mapOf("nodeId" to "u1", "count" to 1))
            calls.clear()
        }

        fun titles(): List<String> {
            val snap = env.store.lookup(
                SingularReaderSelector("u1", paginationFragment.fragment),
            )
            return paginationFragment.parseData(snap.data ?: emptyMap())
        }
    }

    @Test
    fun loadNextMergesAndDerivesIdVariableName() = runTest {
        val f = Fixture()
        f.seed()
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        // hasNext correct despite fragment not selecting pageInfo.
        assertTrue(controller.state().hasNext)
        assertTrue(controller.state().hasPrevious)
        var completed: Throwable? = IllegalStateException("not called")
        controller.loadNext(1, LoadMoreOptions { completed = it })
        advanceUntilIdle()
        assertNull(completed)
        assertEquals(listOf("Post 1", "Post 2"), f.titles())
        assertFalse(controller.state().hasNext)
        assertFalse(controller.isLoadingNext.value)
        // ID variable derived as "nodeId" from argument definitions, not hardcoded "id".
        assertEquals("u1", f.calls.single()["nodeId"])
        assertFalse(f.calls.single().containsKey("id"))
        assertEquals("c1", f.calls.single()["cursor"])
    }

    @Test
    fun loadPreviousPrependsAndUpdatesHasPrevious() = runTest {
        val f = Fixture()
        f.seed()
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        var completed: Throwable? = IllegalStateException("not called")
        controller.loadPrevious(1, LoadMoreOptions { completed = it })
        advanceUntilIdle()
        assertNull(completed)
        assertEquals(listOf("Post 0", "Post 1"), f.titles())
        assertFalse(controller.state().hasPrevious)
        assertTrue(controller.state().hasNext)
        assertEquals("c1", f.calls.single()["beforeCursor"])
        assertEquals(1, f.calls.single()["lastCount"])
        // No further previous page: no-op, onComplete(null), no network.
        var second: Throwable? = IllegalStateException("not called")
        controller.loadPrevious(1, LoadMoreOptions { second = it })
        advanceUntilIdle()
        assertNull(second)
        assertEquals(1, f.calls.size)
    }

    @Test
    fun hasNextFallsBackToEdgeCursorWhenPageInfoNeverFetched() = runTest {
        val f = Fixture(includePageInfo = false)
        f.seed()
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        assertTrue(controller.state().hasNext)
        assertEquals("c1", controller.state().endCursor)
        controller.loadNext(1)
        advanceUntilIdle()
        assertEquals(listOf("Post 1", "Post 2"), f.titles())
    }

    @Test
    fun loadNextErrorCallbackAndLoadingReset() = runTest {
        val f = Fixture()
        f.seed()
        f.failNext = true
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        var completed: Throwable? = null
        controller.loadNext(1, LoadMoreOptions { completed = it })
        advanceUntilIdle()
        assertNotNull(completed)
        assertFalse(controller.isLoadingNext.value)
        assertTrue(controller.state().hasNext)
        assertEquals(listOf("Post 1"), f.titles())
    }

    @Test
    fun concurrentLoadNextIsNoOpAndDisposeCancelsSilently() = runTest {
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(gate = gate)
        f.seed()
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        var firstCompleted = false
        val handle = controller.loadNext(1, LoadMoreOptions { firstCompleted = true })
        advanceUntilIdle()
        assertTrue(controller.isLoadingNext.value)
        var secondCompleted: Throwable? = IllegalStateException("not called")
        controller.loadNext(1, LoadMoreOptions { secondCompleted = it })
        assertNull(secondCompleted)
        assertEquals(1, f.calls.size)
        handle.dispose()
        advanceUntilIdle()
        assertFalse(firstCompleted, "onComplete must not fire on dispose/cancel")
        assertFalse(controller.isLoadingNext.value)
        assertEquals(listOf("Post 1"), f.titles())
    }

    @Test
    fun refetchHonorsFetchPolicy() = runTest {
        val f = Fixture()
        f.seed()
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        controller.loadNext(1)
        advanceUntilIdle()
        assertEquals(listOf("Post 1", "Post 2"), f.titles())
        f.calls.clear()

        // STORE_OR_NETWORK with available data: no network.
        var completed: Throwable? = IllegalStateException("not called")
        controller.refetch(emptyMap(), RefetchOptions(FetchPolicy.STORE_OR_NETWORK) { completed = it })
        advanceUntilIdle()
        assertNull(completed)
        assertEquals(0, f.calls.size)

        // NETWORK_ONLY fetches and resets the connection.
        controller.refetch(emptyMap(), RefetchOptions(FetchPolicy.NETWORK_ONLY) { completed = it })
        advanceUntilIdle()
        assertNull(completed)
        assertEquals(1, f.calls.size)
        assertEquals(listOf("Post 1"), f.titles())
        assertFalse(controller.isRefetching.value)

        // STORE_ONLY never fetches; stale data still completes successfully.
        f.env.store.invalidateStore()
        f.calls.clear()
        controller.refetch(emptyMap(), RefetchOptions(FetchPolicy.STORE_ONLY) { completed = it })
        advanceUntilIdle()
        assertNull(completed)
        assertEquals(0, f.calls.size)
    }

    @Test
    fun refetchStoreOnlyMissingReportsErrorAndRefetchSupersedesLoad() = runTest {
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(gate = gate)
        // STORE_ONLY before any fetch: error via onComplete, no network.
        val emptyController = PaginationController(f.env, this, paginationFragment, fragmentRef)
        var completed: Throwable? = null
        emptyController.refetch(emptyMap(), RefetchOptions(FetchPolicy.STORE_ONLY) { completed = it })
        advanceUntilIdle()
        assertNotNull(completed)
        assertEquals(0, f.calls.size)

        f.seed()
        val controller = PaginationController(f.env, this, paginationFragment, fragmentRef)
        var loadCompleted = false
        controller.loadNext(1, LoadMoreOptions { loadCompleted = true })
        advanceUntilIdle()
        assertTrue(controller.isLoadingNext.value)
        var refetchCompleted: Throwable? = IllegalStateException("not called")
        controller.refetch(emptyMap(), RefetchOptions(FetchPolicy.NETWORK_ONLY) { refetchCompleted = it })
        advanceUntilIdle()
        assertNull(refetchCompleted)
        assertFalse(loadCompleted, "superseded load's onComplete must not fire")
        assertFalse(controller.isLoadingNext.value)
        assertEquals(listOf("Post 1"), f.titles())
    }

    @Test
    fun rootFragmentRefetchDoesNotInjectIdVariable() = runTest {
        val statusQuery = object : RelayQuery<Unit> {
            override val request = ConcreteRequest(
                params = RequestParameters("StatusRefetchQuery", OperationKind.QUERY),
                operation = NormalizationOperation(
                    name = "StatusRefetchQuery",
                    argumentDefinitions = listOf(NormalizationArgumentDefinition("id")),
                    selections = listOf(NormalizationSelection.ScalarField("status")),
                ),
                fragment = ReaderFragment(
                    "StatusRefetchQuery",
                    "Query",
                    selections = listOf(ReaderSelection.ScalarField("status")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>) = Unit
        }
        val statusFragment = object : RelayRefetchableFragment<FragmentRef<String>, String> {
            override val refetchQuery = statusQuery
            override val fragment = ReaderFragment(
                "Status_status",
                "Query",
                selections = listOf(ReaderSelection.ScalarField("status")),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["status"] as String
        }
        val calls = mutableListOf<Map<String, Any?>>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                calls.add(vars)
                GraphQLResponse(data = mapOf("status" to "ok"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val controller = RefetchController(
            env,
            this,
            statusFragment,
            DefaultFragmentRef(ROOT_ID, mapOf("Status_status" to emptyMap())),
        )
        controller.refetch(emptyMap(), RefetchOptions(FetchPolicy.NETWORK_ONLY))
        advanceUntilIdle()
        assertEquals(1, calls.size)
        assertFalse(calls.single().containsKey("id"))
    }
}
