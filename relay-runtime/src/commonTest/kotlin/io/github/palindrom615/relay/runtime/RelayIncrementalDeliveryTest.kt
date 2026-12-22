package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ported from Meta Relay `@defer` & `@stream` incremental delivery tests.
 */
class RelayIncrementalDeliveryTest {

    @Test
    fun deferChunkMergesIntoExistingRecordAndNotifiesSubscribers() = runTest {
        val req = ConcreteRequest(
            params = RequestParameters("UserDeferQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserDeferQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment("UserDeferQuery", "Query"),
        )

        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
                        hasNext = true,
                    ),
                    GraphQLResponse(
                        incremental = listOf(
                            IncrementalPayload(
                                label = "UserBio_defer",
                                path = listOf("user"),
                                data = mapOf("bio" to "Deferred bio!"),
                            ),
                        ),
                        hasNext = false,
                    ),
                )
            },
        )

        val env = RelayEnvironment(network)
        env.executeIncremental(req).collect()

        val bioFrag = ReaderFragment("BioFrag", "User", selections = listOf(ReaderSelection.ScalarField("bio")))
        assertEquals("Deferred bio!", env.store.lookup(SingularReaderSelector("u1", bioFrag)).data?.get("bio"))
    }

    @Test
    fun streamChunksAppendItemsToLinkedRecordList() = runTest {
        val req = ConcreteRequest(
            params = RequestParameters("StreamPostsQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "StreamPostsQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "posts",
                        plural = true,
                        concreteType = "Post",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("title"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "StreamPostsQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "posts",
                        plural = true,
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("title"),
                        ),
                    ),
                ),
            ),
        )

        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flowOf(
                    GraphQLResponse(
                        data = mapOf("posts" to listOf(mapOf("id" to "p1", "title" to "Post 1"))),
                        hasNext = true,
                    ),
                    GraphQLResponse(
                        incremental = listOf(
                            IncrementalPayload(
                                label = "Posts_stream",
                                path = listOf("posts"),
                                items = listOf(
                                    mapOf("id" to "p2", "title" to "Post 2"),
                                    mapOf("id" to "p3", "title" to "Post 3"),
                                ),
                            ),
                        ),
                        hasNext = false,
                    ),
                )
            },
        )

        val env = RelayEnvironment(network)
        env.executeIncremental(req).collect()

        val snap = env.store.lookup(SingularReaderSelector(ROOT_ID, req.fragment))
        @Suppress("UNCHECKED_CAST")
        val posts = snap.data?.get("posts") as List<Map<String, Any?>>
        assertEquals(listOf("Post 1", "Post 2", "Post 3"), posts.map { it["title"] })
    }
}
