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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Parity item 17: polling/live equivalents and entrypoint preload lifecycle. */
class LivePollingEntrypointTest {

    private val counterQuery = object : RelayQuery<Int?> {
        override val request = ConcreteRequest(
            params = RequestParameters("CounterQuery", OperationKind.QUERY, text = "query CounterQuery { counter }"),
            operation = NormalizationOperation(
                "CounterQuery",
                selections = listOf(NormalizationSelection.ScalarField("counter")),
            ),
            fragment = ReaderFragment(
                "CounterQuery", "Query",
                selections = listOf(ReaderSelection.ScalarField("counter")),
            ),
        )
        override fun parseData(raw: Map<String, Any?>): Int? =
            (raw["counter"] as? Number)?.toInt()
    }

    private fun readCounter(env: RelayEnvironment): Int? =
        counterQuery.parseData(
            env.store.lookup(OperationDescriptor(counterQuery.request).root).data ?: emptyMap(),
        )

    @Test
    fun pollingRefetchesOnIntervalSurvivesErrorsAndStopsOnDispose() = runTest {
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetches++
                if (fetches == 2) error("poll boom")
                GraphQLResponse(data = mapOf("counter" to fetches))
            }),
            store = RelayStore(),
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val errors = mutableListOf<Throwable>()
        val disposable = startPollingQuery(
            env, backgroundScope, counterQuery, intervalMs = 1_000,
        ) { errors.add(it) }

        // Initial fetch (STORE_OR_NETWORK, store empty) before any interval.
        runCurrent()
        assertEquals(1, fetches)
        assertEquals(1, readCounter(env))

        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fetches)
        assertEquals(1, errors.size)
        assertEquals(1, readCounter(env), "failed poll keeps last data")

        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, fetches)
        assertEquals(3, readCounter(env))

        disposable.dispose()
        advanceTimeBy(5_000); runCurrent()
        assertEquals(3, fetches, "no polls after dispose")
    }

    @Test
    fun liveQueryFetchesThenAppliesPushedPayloadsToQueryRoot() = runTest {
        val pushes = MutableSharedFlow<GraphQLResponse>(extraBufferCapacity = 4)
        var subscribeParams: String? = null
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse(data = mapOf("counter" to 1)) },
                subscribeFn = { params, _ ->
                    subscribeParams = params.name
                    pushes
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val errors = mutableListOf<Throwable>()
        val disposable = startLiveQuery(env, backgroundScope, counterQuery) {
            errors.add(it)
        }
        runCurrent()
        assertEquals("CounterQuery", subscribeParams)
        assertEquals(1, readCounter(env))

        pushes.emit(GraphQLResponse(data = mapOf("counter" to 2)))
        runCurrent()
        assertEquals(2, readCounter(env))

        disposable.dispose()
        pushes.emit(GraphQLResponse(data = mapOf("counter" to 3)))
        runCurrent()
        assertEquals(2, readCounter(env), "no live updates after dispose")
        assertTrue(errors.isEmpty())
    }

    @Test
    fun entrypointPreloadsRetainsAndDisposeReleases() = runTest {
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetches++
                GraphQLResponse(data = mapOf("counter" to 9))
            }),
            store = RelayStore(),
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val entryPoint = RelayEntryPoint<String> { environment, scope, props ->
            EntryPointPreloadProps(
                queries = mapOf(
                    "counter" to loadQuery(environment, scope, counterQuery),
                ),
                props = mapOf("route" to props),
            )
        }
        val preloaded = preloadEntryPoint(env, backgroundScope, entryPoint, "home")
        runCurrent()
        assertEquals(1, fetches)
        assertEquals("home", preloaded.props)
        assertEquals("home", preloaded.extraProps["route"])
        assertEquals(9, readCounter(env))
        assertEquals(
            Availability.AVAILABLE,
            env.store.check(OperationDescriptor(counterQuery.request)),
        )

        // Retained while the entrypoint is alive: GC keeps the data.
        env.store.gc()
        assertEquals(9, readCounter(env))

        preloaded.dispose()
        assertTrue(preloaded.isDisposed)
        assertTrue(preloaded.query<Int?>("counter").isDisposed)
        preloaded.dispose() // idempotent
        assertFailsWith<IllegalStateException> { preloaded.query<Int?>("missing") }
    }
}
