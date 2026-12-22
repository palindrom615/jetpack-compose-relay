package io.github.palindrom615.relay.compose

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Ported from Meta Relay `useLazyLoadQuery-test.js`, `usePaginationFragment-test.js`,
 * `useMutation-test.js`, and `useSubscription-test.js`.
 */
@OptIn(ExperimentalTestApi::class)
class RelayComposeHooksTest {

    private object GreetingQuery : RelayQuery<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("GreetingQuery", OperationKind.QUERY),
            operation = NormalizationOperation("GreetingQuery", selections = listOf(NormalizationSelection.ScalarField("greeting"))),
            fragment = ReaderFragment("GreetingQuery", "Query", selections = listOf(ReaderSelection.ScalarField("greeting"))),
        )
        override fun parseData(raw: Map<String, Any?>): String = (raw["greeting"] as? String).orEmpty()
    }

    @Test
    fun useLazyLoadQueryStoreOnlyReadsCacheWithoutNetwork() = runComposeUiTest {
        var networkCalls = 0
        val store = RelayStore(
            RecordSource(mapOf(ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("greeting" to RecordValue.ScalarValue("Cached"))))),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                networkCalls++
                GraphQLResponse(data = mapOf("greeting" to "Network"))
            }),
            store = store,
        )

        var result: QueryResult<String>? = null
        setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(GreetingQuery, fetchPolicy = FetchPolicy.STORE_ONLY)
            }
        }
        waitForIdle()
        assertEquals(0, networkCalls)
        assertEquals("Cached", assertIs<QueryResult.Success<String>>(result).data)
    }

    @Test
    fun useLazyLoadQueryNetworkOnlyAlwaysFetches() = runComposeUiTest {
        var networkCalls = 0
        val store = RelayStore(
            RecordSource(mapOf(ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("greeting" to RecordValue.ScalarValue("Stale"))))),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                networkCalls++
                GraphQLResponse(data = mapOf("greeting" to "Fresh"))
            }),
            store = store,
        )

        var result: QueryResult<String>? = null
        setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(GreetingQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
            }
        }
        waitUntil(timeoutMillis = 5_000L) { result is QueryResult.Success }
        assertEquals(1, networkCalls)
        assertEquals("Fresh", assertIs<QueryResult.Success<String>>(result).data)
    }

    interface FeedKey : FragmentRef<List<String>>

    @Test
    fun usePaginationFragmentLoadNextMergesEdgesAndUpdatesHasNext() = runComposeUiTest {
        val refetchQuery = object : RelayQuery<Unit> {
            override val request = ConcreteRequest(
                params = RequestParameters("FeedRefetchQuery", OperationKind.QUERY),
                operation = NormalizationOperation(
                    name = "FeedRefetchQuery",
                    selections = listOf(
                        NormalizationSelection.LinkedField(
                            name = "posts",
                            args = listOf(
                                NormalizationArgument.Variable("first", "count"),
                                NormalizationArgument.Variable("after", "cursor"),
                            ),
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
                                    ),
                                ),
                            ),
                        ),
                        NormalizationSelection.LinkedHandle(
                            name = "posts",
                            args = listOf(
                                NormalizationArgument.Variable("first", "count"),
                                NormalizationArgument.Variable("after", "cursor"),
                            ),
                            handle = ConnectionHandler.HANDLE_NAME,
                            key = "Feed_posts",
                        ),
                    ),
                ),
                fragment = ReaderFragment("FeedRefetchQuery", "Query"),
            )
            override fun parseData(raw: Map<String, Any?>) = Unit
        }

        val paginationFragment = object : RelayPaginationFragment<FeedKey, List<String>> {
            override val refetchQuery = refetchQuery
            override val paginationMetadata = PaginationMetadata(
                connectionKey = "Feed_posts",
                connectionPath = listOf("posts"),
            )
            override val fragment = ReaderFragment(
                name = "Feed_posts",
                type = "Query",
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
                            ReaderSelection.LinkedField(
                                name = "pageInfo",
                                selections = listOf(
                                    ReaderSelection.ScalarField("hasNextPage"),
                                    ReaderSelection.ScalarField("endCursor"),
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

        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                if (vars["cursor"] == null) {
                    GraphQLResponse(
                        data = mapOf(
                            "posts" to mapOf(
                                "edges" to listOf(mapOf("cursor" to "c1", "node" to mapOf("id" to "p1", "title" to "Post 1"))),
                                "pageInfo" to mapOf("hasNextPage" to true, "endCursor" to "c1"),
                            ),
                        ),
                    )
                } else {
                    GraphQLResponse(
                        data = mapOf(
                            "posts" to mapOf(
                                "edges" to listOf(mapOf("cursor" to "c2", "node" to mapOf("id" to "p2", "title" to "Post 2"))),
                                "pageInfo" to mapOf("hasNextPage" to false, "endCursor" to "c2"),
                            ),
                        ),
                    )
                }
            }),
        )

        // Seed initial page
        kotlinx.coroutines.runBlocking {
            env.execute(refetchQuery.request, mapOf("count" to 1, "cursor" to null))
        }

        val ref = DefaultFragmentRef<List<String>>(ROOT_ID, mapOf("Feed_posts" to emptyMap()))
        val feedKey = object : FeedKey, FragmentRef<List<String>> by ref {}
        var latestPagination: PaginationResult<List<String>>? = null

        setContent {
            RelayEnvironmentProvider(env) {
                latestPagination = usePaginationFragment(paginationFragment, feedKey)
            }
        }

        waitForIdle()
        assertEquals(listOf("Post 1"), latestPagination!!.data)
        assertTrue(latestPagination!!.hasNext)

        latestPagination!!.loadNext(1)
        waitUntil(timeoutMillis = 3_000) {
            latestPagination?.data == listOf("Post 1", "Post 2") && latestPagination?.hasNext == false
        }
        assertEquals(listOf("Post 1", "Post 2"), latestPagination!!.data)
        assertFalse(latestPagination!!.hasNext)
    }

    @Test
    fun useMutationAndUseSubscriptionWorkInCompose() = runComposeUiTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse(data = mapOf("ok" to true)) },
                subscribeFn = { _, _ -> flowOf(GraphQLResponse(data = mapOf("event" to "hello"))) },
            ),
        )

        val mutation = object : RelayMutation<Boolean> {
            override val request = ConcreteRequest(
                params = RequestParameters("OkMutation", OperationKind.MUTATION),
                operation = NormalizationOperation("OkMutation", selections = listOf(NormalizationSelection.ScalarField("ok"))),
                fragment = ReaderFragment("OkMutation", "Mutation", selections = listOf(ReaderSelection.ScalarField("ok"))),
            )
            override fun parseData(raw: Map<String, Any?>): Boolean = (raw["ok"] as? Boolean) ?: false
        }

        val subscription = object : RelaySubscription<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("EventSub", OperationKind.SUBSCRIPTION),
                operation = NormalizationOperation("EventSub", selections = listOf(NormalizationSelection.ScalarField("event"))),
                fragment = ReaderFragment("EventSub", "Subscription", selections = listOf(ReaderSelection.ScalarField("event"))),
            )
            override fun parseData(raw: Map<String, Any?>): String = (raw["event"] as? String).orEmpty()
        }

        var commitFn: MutationCommit<Boolean>? = null
        var completedValue: Boolean? = null
        val receivedEvents = mutableListOf<String>()

        setContent {
            RelayEnvironmentProvider(env) {
                val (commit, _) = useMutation(mutation)
                commitFn = commit
                useSubscription(subscription, onNext = { receivedEvents.add(it) })
            }
        }

        waitForIdle()
        assertEquals(listOf("hello"), receivedEvents)

        commitFn!!.invoke(MutationConfig(onCompleted = { completedValue = it }))
        waitForIdle()
        assertEquals(true, completedValue)
    }

    @Test
    fun useLazyLoadQueryStoreOnlyMissingReturnsErrorAndStoreAndNetworkPreservesCachedDataOnError() = runComposeUiTest {
        // 1. STORE_ONLY when store is empty -> Error
        val emptyEnv = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse(data = mapOf("greeting" to "Net")) }),
        )
        var emptyResult: QueryResult<String>? = null
        setContent {
            RelayEnvironmentProvider(emptyEnv) {
                emptyResult = useLazyLoadQuery(GreetingQuery, fetchPolicy = FetchPolicy.STORE_ONLY)
            }
        }
        waitForIdle()
        assertIs<QueryResult.Error<String>>(emptyResult)
    }

    @Test
    fun useLazyLoadQueryStoreAndNetworkReturnsCachedDataOnNetworkError() = runComposeUiTest {
        val store = RelayStore(
            RecordSource(mapOf(ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("greeting" to RecordValue.ScalarValue("Cached"))))),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> throw RuntimeException("Offline") }),
            store = store,
        )
        var result: QueryResult<String>? = null
        setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(GreetingQuery, fetchPolicy = FetchPolicy.STORE_AND_NETWORK)
            }
        }
        waitForIdle()
        val err = assertIs<QueryResult.Error<String>>(result)
        assertEquals("Offline", err.throwable.message)
        assertEquals("Cached", err.data, "STORE_AND_NETWORK error must preserve cached data")
    }

    @Test
    fun useMutationErrorCallsOnErrorAndResetsIsInFlight() = runComposeUiTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> throw IllegalStateException("Boom") }),
        )
        val mutation = object : RelayMutation<Boolean> {
            override val request = ConcreteRequest(
                params = RequestParameters("FailMutation", OperationKind.MUTATION),
                operation = NormalizationOperation("FailMutation"),
                fragment = ReaderFragment("FailMutation", "Mutation"),
            )
            override fun parseData(raw: Map<String, Any?>): Boolean = false
        }
        var commitFn: MutationCommit<Boolean>? = null
        var inFlight = false
        var caughtError: Throwable? = null

        setContent {
            RelayEnvironmentProvider(env) {
                val (commit, loading) = useMutation(mutation)
                commitFn = commit
                inFlight = loading
            }
        }
        waitForIdle()
        commitFn!!.invoke(MutationConfig(onError = { caughtError = it }))
        waitForIdle()
        assertEquals("Boom", caughtError?.message)
        assertFalse(inFlight)
    }
}
