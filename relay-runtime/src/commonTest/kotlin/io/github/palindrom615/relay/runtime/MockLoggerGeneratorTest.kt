package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.RelayLogEvent
import io.github.palindrom615.relay.runtime.environment.RelayLogger
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.testing.MockPayloadGenerator
import io.github.palindrom615.relay.runtime.testing.createMockEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parity item 21: logger events, mock environment gaps, payload generator. */
class MockLoggerGeneratorTest {

    private fun request(name: String, kind: OperationKind) = ConcreteRequest(
        params = RequestParameters(name, kind),
        operation = NormalizationOperation(name, selections = listOf(NormalizationSelection.ScalarField("title"))),
        fragment = ReaderFragment(name, "Query", selections = listOf(ReaderSelection.ScalarField("title"))),
    )

    @Test
    fun loggerEmitsAllFiveEventKinds() = runTest {
        val events = mutableListOf<RelayLogEvent>()
        var failMutation = false
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, _ ->
                if (params.name == "LikeMutation" && failMutation) error("network down")
                GraphQLResponse(data = mapOf("title" to "t-${params.name}"))
            }),
            logger = RelayLogger { events.add(it) },
        )

        env.execute(request("FeedQuery", OperationKind.QUERY))
        env.executeMutation(
            request("LikeMutation", OperationKind.MUTATION),
            optimisticResponse = mapOf("title" to "optimistic"),
        )
        failMutation = true
        assertFailsWith<IllegalStateException> {
            env.executeMutation(
                request("LikeMutation", OperationKind.MUTATION),
                optimisticResponse = mapOf("title" to "optimistic-2"),
            )
        }
        env.store.gc()

        assertTrue(events.any { it is RelayLogEvent.QueryFetch && it.operationName == "FeedQuery" })
        assertTrue(events.any { it is RelayLogEvent.StorePublish && it.recordCount > 0 })
        assertEquals(2, events.count { it is RelayLogEvent.OptimisticApply })
        assertEquals(
            1,
            events.count { it is RelayLogEvent.OptimisticRevert },
            "only the failed mutation reverts; successful replacement is not a revert",
        )
        assertTrue(events.any { it is RelayLogEvent.GcCompleted })
    }

    @Test
    fun throwingLoggerDoesNotBreakExecution() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse(data = mapOf("title" to "ok")) }),
            logger = RelayLogger { error("logger boom") },
        )
        assertEquals("ok", env.execute(request("FeedQuery", OperationKind.QUERY)).data?.get("title"))
        env.store.gc()
    }

    @Test
    fun mockEnvironmentRejectClearAndMostRecentOperation() = runTest {
        val mockEnv = createMockEnvironment()
        val req = request("FeedQuery", OperationKind.QUERY)

        val first = async { runCatching { mockEnv.execute(req) } }
        testScheduler.advanceUntilIdle()
        assertEquals("FeedQuery", mockEnv.mock.getMostRecentOperation().params.name)
        mockEnv.mock.rejectMostRecentOperation(IllegalStateException("rejected"))
        assertTrue(first.await().exceptionOrNull() is IllegalStateException)
        assertTrue(mockEnv.mock.getAllOperations().isEmpty())

        val second = async { runCatching { mockEnv.execute(req, mapOf("n" to 2)) } }
        testScheduler.advanceUntilIdle()
        assertEquals(1, mockEnv.mock.getAllOperations().size)
        mockEnv.mock.clear()
        assertTrue(mockEnv.mock.getAllOperations().isEmpty())
        assertTrue(second.await().exceptionOrNull() is CancellationException)
    }

    @Test
    fun mockEnvironmentDrivesSubscriptionPayloadsErrorAndComplete() = runTest {
        val mockEnv = createMockEnvironment()
        val subReq = request("LiveSub", OperationKind.SUBSCRIPTION)

        val received = async { mockEnv.executeSubscription(subReq).toList() }
        testScheduler.advanceUntilIdle()
        assertEquals("LiveSub", mockEnv.mock.getMostRecentSubscription().params.name)
        mockEnv.mock.nextMostRecentSubscription(GraphQLResponse(data = mapOf("title" to "one")))
        mockEnv.mock.nextMostRecentSubscription(GraphQLResponse(data = mapOf("title" to "two")))
        mockEnv.mock.completeMostRecentSubscription()
        assertEquals(
            listOf("one", "two"),
            received.await().map { it.data?.get("title") },
        )
        assertTrue(mockEnv.mock.getAllSubscriptions().isEmpty())

        val failing = async { runCatching { mockEnv.executeSubscription(subReq).toList() } }
        testScheduler.advanceUntilIdle()
        mockEnv.mock.errorMostRecentSubscription(IllegalStateException("sub failed"))
        assertTrue(failing.await().exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun mockPayloadGeneratorNullMockingPluralCountAndAtomicIds() {
        val operation = NormalizationOperation(
            name = "FeedQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "viewer",
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("nickname"),
                    ),
                ),
                NormalizationSelection.LinkedField(
                    name = "posts",
                    plural = true,
                    concreteType = "Post",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("title"),
                    ),
                ),
                NormalizationSelection.LinkedField(
                    name = "featured",
                    concreteType = "Post",
                    selections = listOf(NormalizationSelection.ScalarField("id")),
                ),
            ),
        )

        MockPayloadGenerator.resetIdCounter()
        val payload = MockPayloadGenerator.generate(
            operation,
            mockResolvers = mapOf(
                "User" to { field -> if (field == "nickname") MockPayloadGenerator.Null else null },
                "Query" to { field -> if (field == "featured") MockPayloadGenerator.Null else null },
            ),
            pluralCount = 3,
        )
        val data = payload.data!!
        @Suppress("UNCHECKED_CAST")
        val viewer = data["viewer"] as Map<String, Any?>
        assertNull(viewer["nickname"], "Null sentinel mocks a scalar as GraphQL null")
        assertNull(data["featured"], "Null sentinel mocks a linked field as GraphQL null")

        @Suppress("UNCHECKED_CAST")
        val posts = data["posts"] as List<Map<String, Any?>>
        assertEquals(3, posts.size, "pluralCount controls plural field size")
        val ids = posts.map { it["id"] } + viewer["id"]
        assertEquals(ids.size, ids.toSet().size, "mock ids are unique")

        // Deterministic after reset.
        MockPayloadGenerator.resetIdCounter()
        val again = MockPayloadGenerator.generate(operation, pluralCount = 1)
        @Suppress("UNCHECKED_CAST")
        val againViewer = again.data!!["viewer"] as Map<String, Any?>
        assertEquals(viewer["id"], againViewer["id"])
    }
}
