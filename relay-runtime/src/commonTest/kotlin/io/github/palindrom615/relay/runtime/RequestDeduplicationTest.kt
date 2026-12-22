package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RequestDeduplicationTest {

    @Test
    fun concurrentIdenticalQueriesCoalesceIntoSingleNetworkFetch() = runTest {
        var fetchCount = 0
        val gate = CompletableDeferred<Unit>()
        val req = ConcreteRequest(
            params = RequestParameters("FeedQuery", OperationKind.QUERY),
            operation = NormalizationOperation("FeedQuery", selections = listOf(NormalizationSelection.ScalarField("title"))),
            fragment = ReaderFragment("FeedQuery", "Query"),
        )

        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetchCount++
                gate.await()
                GraphQLResponse(data = mapOf("title" to "Deduped"))
            }),
        )

        val d1 = async { env.execute(req, mapOf("first" to 10)) }
        val d2 = async { env.execute(req, mapOf("first" to 10)) }
        val d3 = async { env.execute(req, mapOf("first" to 10)) }

        testScheduler.advanceUntilIdle()
        assertEquals(1, fetchCount, "Three concurrent identical queries must trigger only 1 network fetch")

        gate.complete(Unit)
        val results = awaitAll(d1, d2, d3)
        assertEquals(listOf("Deduped", "Deduped", "Deduped"), results.map { it.data?.get("title") })

        // Subsequent call after completion executes a fresh fetch
        env.execute(req, mapOf("first" to 10))
        assertEquals(2, fetchCount)
    }
}
