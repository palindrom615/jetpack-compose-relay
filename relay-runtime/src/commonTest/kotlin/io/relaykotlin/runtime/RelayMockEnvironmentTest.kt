package io.relaykotlin.runtime

import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.testing.MockPayloadGenerator
import io.relaykotlin.runtime.testing.createMockEnvironment
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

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
}
