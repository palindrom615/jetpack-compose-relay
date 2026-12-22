package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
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
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RelayReader
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.StorageKey
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayRuntimeSpecTest {

    // S01-1: StorageKey deterministic formatting
    @Test
    fun storageKeyFormatsSortedArgumentsDeterministically() {
        assertEquals("user", StorageKey.format("user", emptyMap()))
        assertEquals(
            "posts(after:\"c1\",first:10)",
            StorageKey.format("posts", mapOf("first" to 10, "after" to "c1", "ignored" to null)),
        )
        assertEquals(
            "__Feed_posts_connection(order:\"NEW\")",
            StorageKey.formatHandle("Feed_posts", "connection", mapOf("order" to "NEW")),
        )
    }

    // S01-2 & S01-3: Normalizer + Reader Data Masking
    @Test
    fun normalizerAndReaderEnforceDataMasking() {
        val normOp = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField(name = "id"),
                        NormalizationSelection.ScalarField(name = "name"),
                        NormalizationSelection.ScalarField(name = "secretBio"),
                    ),
                ),
            ),
        )

        val payload = mapOf(
            "user" to mapOf(
                "__typename" to "User",
                "id" to "user-1",
                "name" to "Alice",
                "secretBio" to "Hidden from parent",
            ),
        )

        val normalized = RelayResponseNormalizer().normalize(normOp, emptyMap(), payload)
        assertNotNull(normalized.recordSource.get("user-1"))

        // Parent fragment selects only `id` and spreads `UserBio_user`
        val parentFragment = ReaderFragment(
            name = "UserQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "user",
                    selections = listOf(
                        ReaderSelection.ScalarField(name = "id"),
                        ReaderSelection.FragmentSpread(name = "UserBio_user"),
                    ),
                ),
            ),
        )

        val parentSnap = RelayReader(normalized.recordSource).read(
            SingularReaderSelector(ROOT_ID, parentFragment),
        )
        assertFalse(parentSnap.isMissingData)
        @Suppress("UNCHECKED_CAST")
        val userMap = parentSnap.data?.get("user") as Map<String, Any?>
        assertEquals("user-1", userMap["id"])
        assertNull(userMap["secretBio"], "Data Masking must hide child fragment fields from parent")
        assertEquals("user-1", userMap["__id"])
        @Suppress("UNCHECKED_CAST")
        val fragments = userMap["__fragments"] as Map<String, Map<String, Any?>>
        assertTrue(fragments.containsKey("UserBio_user"))

        // Child fragment unmasks `secretBio`
        val childFragment = ReaderFragment(
            name = "UserBio_user",
            type = "User",
            selections = listOf(
                ReaderSelection.ScalarField(name = "secretBio"),
            ),
        )
        val childSnap = RelayReader(normalized.recordSource).read(
            SingularReaderSelector("user-1", childFragment),
        )
        assertEquals("Hidden from parent", childSnap.data?.get("secretBio"))
    }

    // S01-4, S01-5, S01-6: Store reactivity, GC, and Optimistic updates
    @Test
    fun storeReactivityGcAndOptimisticUpdatesWorkPerSpec() {
        val store = RelayStore(gcReleaseBufferSize = 0)
        val fragment = ReaderFragment(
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
        )
        val normOp = NormalizationOperation(
            name = "UserQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "user",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField(name = "id"),
                        NormalizationSelection.ScalarField(name = "name"),
                    ),
                ),
            ),
        )
        val request = ConcreteRequest(
            params = RequestParameters(name = "UserQuery", operationKind = OperationKind.QUERY),
            operation = normOp,
            fragment = fragment,
        )
        val opDesc = OperationDescriptor(request)

        assertEquals(Availability.MISSING, store.check(opDesc))

        val initial = RelayResponseNormalizer().normalize(
            normOp,
            emptyMap(),
            mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
        )
        store.publish(initial.recordSource)
        assertEquals(Availability.AVAILABLE, store.check(opDesc))

        val snap = store.lookup(opDesc.root)
        val observedNames = mutableListOf<String?>()
        val sub = store.subscribe(snap) { next ->
            @Suppress("UNCHECKED_CAST")
            observedNames.add((next.data?.get("user") as? Map<String, Any?>)?.get("name") as? String)
        }

        // Optimistic update applies and reverts cleanly
        val opt = store.applyOptimisticUpdate(OptimisticUpdate { proxy ->
            proxy.get("u1")?.setValue("Alice (Optimistic)", "name")
        })
        assertEquals(listOf<String?>("Alice (Optimistic)"), observedNames)

        opt.dispose()
        assertEquals(listOf<String?>("Alice (Optimistic)", "Alice"), observedNames)
        sub.dispose()

        // Retain protects from GC; dispose allows GC to collect
        val retain = store.retain(opDesc)
        store.gc()
        assertNotNull(store.getRecordSourceSnapshot().get("u1"))

        retain.dispose()
        store.gc()
        assertNull(store.getRecordSourceSnapshot().get("u1"))
    }

    // S01-7 & S01-8: ConnectionHandler pagination + RelayEnvironment executeMutation & executeSubscription
    @Test
    fun connectionHandlerMergesPagesAndEnvironmentHandlesMutationAndSubscription() = runTest {
        val normOp = NormalizationOperation(
            name = "FeedQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "posts",
                    args = listOf(
                        NormalizationArgument.Variable("first", "first"),
                        NormalizationArgument.Variable("after", "after"),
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
                        NormalizationArgument.Variable("first", "first"),
                        NormalizationArgument.Variable("after", "after"),
                    ),
                    handle = ConnectionHandler.HANDLE_NAME,
                    key = "Feed_posts",
                ),
            ),
        )
        val readerFragment = ReaderFragment(
            name = "FeedQuery",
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
                                    selections = listOf(
                                        ReaderSelection.ScalarField("id"),
                                        ReaderSelection.ScalarField("title"),
                                    ),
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
        val feedRequest = ConcreteRequest(
            params = RequestParameters(name = "FeedQuery", operationKind = OperationKind.QUERY),
            operation = normOp,
            fragment = readerFragment,
        )

        val network = Network.create(
            fetchFn = { _, vars ->
                if (vars["after"] == null) {
                    GraphQLResponse(
                        data = mapOf(
                            "posts" to mapOf(
                                "edges" to listOf(
                                    mapOf("cursor" to "c1", "node" to mapOf("id" to "p1", "title" to "First")),
                                ),
                                "pageInfo" to mapOf("hasNextPage" to true, "endCursor" to "c1"),
                            ),
                        ),
                    )
                } else {
                    GraphQLResponse(
                        data = mapOf(
                            "posts" to mapOf(
                                "edges" to listOf(
                                    mapOf("cursor" to "c2", "node" to mapOf("id" to "p2", "title" to "Second")),
                                ),
                                "pageInfo" to mapOf("hasNextPage" to false, "endCursor" to "c2"),
                            ),
                        ),
                    )
                }
            },
            subscribeFn = { _, _ ->
                flowOf(GraphQLResponse(data = mapOf("ping" to "pong")))
            },
        )

        val env = RelayEnvironment(network = network)
        env.execute(feedRequest, mapOf("first" to 1, "after" to null))
        env.execute(feedRequest, mapOf("first" to 1, "after" to "c1"))

        val snap = env.store.lookup(SingularReaderSelector(ROOT_ID, readerFragment))
        @Suppress("UNCHECKED_CAST")
        val posts = snap.data?.get("posts") as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val edges = posts["edges"] as List<Map<String, Any?>>
        assertEquals(2, edges.size)
        @Suppress("UNCHECKED_CAST")
        assertEquals("p1", (edges[0]["node"] as Map<String, Any?>)["id"])
        @Suppress("UNCHECKED_CAST")
        assertEquals("p2", (edges[1]["node"] as Map<String, Any?>)["id"])

        // Test deleteNode helper
        env.commitUpdate { proxy ->
            val conn = ConnectionHandler.getConnection(proxy.getRoot(), "Feed_posts")
            assertNotNull(conn)
            ConnectionHandler.deleteNode(conn, "p1")
        }
        val afterDelete = env.store.lookup(SingularReaderSelector(ROOT_ID, readerFragment))
        @Suppress("UNCHECKED_CAST")
        val remainingEdges = ((afterDelete.data?.get("posts") as Map<String, Any?>)["edges"] as List<Map<String, Any?>>)
        assertEquals(1, remainingEdges.size)

        // Test subscription
        val subReq = ConcreteRequest(
            params = RequestParameters(name = "PingSub", operationKind = OperationKind.SUBSCRIPTION),
            operation = NormalizationOperation("PingSub", selections = listOf(NormalizationSelection.ScalarField("ping"))),
            fragment = ReaderFragment("PingSub", "Subscription", selections = listOf(ReaderSelection.ScalarField("ping"))),
        )
        val events = env.executeSubscription(subReq).toList()
        assertEquals(1, events.size)
        assertEquals("pong", events.first().data?.get("ping"))
    }
}
