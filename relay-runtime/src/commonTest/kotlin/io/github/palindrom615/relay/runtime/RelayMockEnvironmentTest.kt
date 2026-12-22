package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.testing.MockPayloadGenerator
import io.github.palindrom615.relay.runtime.testing.createMockEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RelayMockEnvironmentTest {

    @Test
    fun mockEnvironmentResolvesMostRecentOperationWithMockPayloadGenerator() = runTest {
        val mockEnv = createMockEnvironment()
        val req = ConcreteRequest(
            params = RequestParameters("ProfileQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "ProfileQuery",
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
            fragment = ReaderFragment("ProfileQuery", "Query"),
        )

        val deferred = async { mockEnv.execute(req) }
        testScheduler.advanceUntilIdle()
        assertEquals(1, mockEnv.mock.getAllOperations().size)

        mockEnv.mock.resolveMostRecentOperation {
            MockPayloadGenerator.generate(
                req.operation,
                mockResolvers = mapOf("User" to { field -> if (field == "name") "Preview Alice" else null }),
            )
        }

        val response = deferred.await()
        @Suppress("UNCHECKED_CAST")
        val user = response.data?.get("user") as Map<String, Any?>
        assertNotNull(user["id"])
        assertEquals("Preview Alice", user["name"])
    }

    private fun profileRequest() = ConcreteRequest(
        params = RequestParameters("ProfileQuery", OperationKind.QUERY),
        operation = NormalizationOperation(
            name = "ProfileQuery",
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
        fragment = ReaderFragment("ProfileQuery", "Query"),
    )

    @Test
    fun pendingOperationExposesOperationAstForPayloadGenerator() = runTest {
        // Loop5 L5-10: generate(it.operation) without capturing the request.
        val mockEnv = createMockEnvironment()
        val deferred = async { mockEnv.execute(profileRequest()) }
        testScheduler.advanceUntilIdle()
        val pending = mockEnv.mock.getMostRecentOperation()
        assertEquals("ProfileQuery", pending.operation.name)
        assertEquals(1, pending.operation.selections.size)
        mockEnv.mock.resolveMostRecentOperation {
            MockPayloadGenerator.generate(it.operation)
        }
        val response = deferred.await()
        @Suppress("UNCHECKED_CAST")
        val user = response.data?.get("user") as Map<String, Any?>
        assertNotNull(user["id"])
        assertNotNull(user["name"])
        assertTrue(mockEnv.mock.getAllOperations().isEmpty())
    }

    @Test
    fun cancelledPendingOperationDoesNotLeak() = runTest {
        val mockEnv = createMockEnvironment()
        var cancelled = false
        val job = launch {
            try {
                mockEnv.executeMutation(profileRequest())
            } catch (t: CancellationException) {
                cancelled = true
                throw t
            }
        }
        testScheduler.advanceUntilIdle()
        assertEquals(1, mockEnv.mock.getAllOperations().size)
        job.cancel()
        testScheduler.advanceUntilIdle()
        assertTrue(cancelled)
        assertTrue(
            mockEnv.mock.getAllOperations().isEmpty(),
            "cancelled operation leaked: ${mockEnv.mock.getAllOperations()}",
        )
    }

    @Test
    fun concurrentPendingOperationsResolveIndependently() = runTest {
        // Thread-safety smoke: many concurrent fetches queue and resolve
        // by identity without corrupting the pending list.
        val mockEnv = createMockEnvironment()
        val deferreds = (1..20).map { i ->
            async { mockEnv.executeMutation(profileRequest(), mapOf("i" to i)) }
        }
        testScheduler.advanceUntilIdle()
        val pending = mockEnv.mock.getAllOperations()
        assertEquals(20, pending.size)
        pending.reversed().forEach { op ->
            mockEnv.mock.resolveOperation(
                op,
                GraphQLResponse(data = mapOf("user" to mapOf("id" to "1", "name" to "N"))),
            )
        }
        deferreds.forEach { it.await() }
        assertTrue(mockEnv.mock.getAllOperations().isEmpty())
    }
}
