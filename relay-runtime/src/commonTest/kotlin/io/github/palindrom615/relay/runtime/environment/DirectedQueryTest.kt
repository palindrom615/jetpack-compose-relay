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
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Loop4 L4-4: directed dispatch, polling initial fetch, lazy resource coalescing. */
class DirectedQueryTest {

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

    private fun countingEnv(fetch: (Int) -> GraphQLResponse): Pair<RelayEnvironment, () -> Int> {
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> fetch(++fetches) }),
            store = RelayStore(),
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        return env to { fetches }
    }

    @Test
    fun clientPollingRejectsNonPositiveInterval() {
        assertFailsWith<IllegalArgumentException> {
            QueryDirective.ClientPolling(0L)
        }
        assertFailsWith<IllegalArgumentException> {
            QueryDirective.ClientPolling(-100L)
        }
    }

    @Test
    fun directedRelayQueryIsDataClassAndRedirects() {
        val polling = counterQuery.withClientPolling(1_000)
        assertEquals(counterQuery.withClientPolling(1_000), polling)
        assertEquals(counterQuery.withClientPolling(1_000).hashCode(), polling.hashCode())
        assertTrue(polling != counterQuery.withClientPolling(2_000))
        assertTrue(polling != counterQuery.withLive())
        // Composition replaces the directive (last wins), keeping the query.
        val live = polling.withLive()
        assertEquals(QueryDirective.Live, live.directive)
        assertSame(counterQuery, live.query)
        assertEquals(
            QueryDirective.ClientPolling(500),
            live.withClientPolling(500).directive,
        )
        assertEquals(polling, polling.copy())
    }

    @Test
    fun directedPollingFetchesInitiallyThenPollsAndStopsOnDispose() = runTest {
        val (env, fetches) = countingEnv { GraphQLResponse(data = mapOf("counter" to it)) }
        val disposable = startDirectedQuery(
            env, backgroundScope, counterQuery.withClientPolling(1_000),
        )
        runCurrent()
        assertEquals(1, fetches(), "initial fetch before first interval")
        assertEquals(1, readCounter(env))

        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fetches())
        assertEquals(2, readCounter(env))

        disposable.dispose()
        advanceTimeBy(5_000); runCurrent()
        assertEquals(2, fetches(), "no polls after dispose")
    }

    @Test
    fun directedPollingHonorsFetchPolicyForInitialFetch() = runTest {
        // STORE_ONLY: no initial fetch, but interval polls still fetch.
        run {
            val (env, fetches) = countingEnv { GraphQLResponse(data = mapOf("counter" to it)) }
            val disposable = startDirectedQuery(
                env, backgroundScope, counterQuery.withClientPolling(1_000),
                fetchPolicy = FetchPolicy.STORE_ONLY,
            )
            runCurrent()
            assertEquals(0, fetches(), "STORE_ONLY skips initial fetch")
            advanceTimeBy(1_000); runCurrent()
            assertEquals(1, fetches(), "poll still fetches")
            disposable.dispose()
        }
        // STORE_OR_NETWORK with cached data: no initial fetch.
        run {
            val (env, fetches) = countingEnv { GraphQLResponse(data = mapOf("counter" to it)) }
            env.execute(counterQuery.request)
            assertEquals(1, fetches())
            val disposable = startDirectedQuery(
                env, backgroundScope, counterQuery.withClientPolling(1_000),
                fetchPolicy = FetchPolicy.STORE_OR_NETWORK,
            )
            runCurrent()
            assertEquals(1, fetches(), "cached data satisfies STORE_OR_NETWORK")
            advanceTimeBy(1_000); runCurrent()
            assertEquals(2, fetches(), "poll refetches regardless")
            disposable.dispose()
        }
        // NETWORK_ONLY / STORE_AND_NETWORK with cached data: initial fetch anyway.
        for (policy in listOf(FetchPolicy.NETWORK_ONLY, FetchPolicy.STORE_AND_NETWORK)) {
            val (env, fetches) = countingEnv { GraphQLResponse(data = mapOf("counter" to it)) }
            env.execute(counterQuery.request)
            val disposable = startDirectedQuery(
                env, backgroundScope, counterQuery.withClientPolling(1_000),
                fetchPolicy = policy,
            )
            runCurrent()
            assertEquals(2, fetches(), "$policy fetches initially despite cache")
            disposable.dispose()
        }
    }

    @Test
    fun directedPollingInitialFailureReportsAndKeepsPolling() = runTest {
        val (env, fetches) = countingEnv {
            if (it == 1) error("initial boom")
            GraphQLResponse(data = mapOf("counter" to it))
        }
        val errors = mutableListOf<Throwable>()
        val disposable = startDirectedQuery(
            env, backgroundScope, counterQuery.withClientPolling(1_000),
        ) { errors.add(it) }
        runCurrent()
        assertEquals(1, fetches())
        assertEquals(1, errors.size)

        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fetches(), "polling continues after initial failure")
        assertEquals(2, readCounter(env))
        disposable.dispose()
    }

    @Test
    fun directedLiveDispatchesToSubscriptionTransport() = runTest {
        val pushes = MutableSharedFlow<GraphQLResponse>(extraBufferCapacity = 4)
        var subscribeParams: String? = null
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    fetches++
                    GraphQLResponse(data = mapOf("counter" to 1))
                },
                subscribeFn = { params, _ ->
                    subscribeParams = params.name
                    pushes
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val disposable = startDirectedQuery(
            env, backgroundScope, counterQuery.withLive(),
        )
        runCurrent()
        assertEquals(1, fetches, "live initial fetch")
        assertEquals("CounterQuery", subscribeParams)
        assertEquals(1, readCounter(env))

        pushes.emit(GraphQLResponse(data = mapOf("counter" to 2)))
        runCurrent()
        assertEquals(2, readCounter(env))

        disposable.dispose()
        pushes.emit(GraphQLResponse(data = mapOf("counter" to 3)))
        runCurrent()
        assertEquals(2, readCounter(env), "no live updates after dispose")
    }

    @Test
    fun lazyEntryPointResourceLoadsOnceAndCaches() = runTest {
        var loads = 0
        val resource = LazyEntryPointResource {
            loads++
            "ScreenComponent"
        }
        assertNull(resource.getIfLoaded())
        assertEquals("ScreenComponent", resource.load())
        assertEquals("ScreenComponent", resource.getIfLoaded())
        assertEquals("ScreenComponent", resource.load())
        assertEquals(1, loads)
    }

    @Test
    fun lazyEntryPointResourceCoalescesConcurrentLoads() = runTest {
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val resource = LazyEntryPointResource {
            loads++
            gate.await()
            "ScreenComponent"
        }
        val first = async { resource.load() }
        val second = async { resource.load() }
        val third = async { resource.load() }
        runCurrent()
        assertEquals(1, loads, "loader invoked once for concurrent callers")
        assertNull(resource.getIfLoaded())

        gate.complete(Unit)
        assertEquals("ScreenComponent", first.await())
        assertEquals("ScreenComponent", second.await())
        assertEquals("ScreenComponent", third.await())
        assertEquals(1, loads)
        assertEquals("ScreenComponent", resource.getIfLoaded())
    }

    @Test
    fun lazyEntryPointResourceFailureIsRetryable() = runTest {
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val resource = LazyEntryPointResource {
            loads++
            gate.await()
            if (loads == 1) error("load boom")
            "ScreenComponent"
        }
        val first = async { runCatching { resource.load() } }
        val second = async { runCatching { resource.load() } }
        runCurrent()
        assertEquals(1, loads)
        gate.complete(Unit)
        assertTrue(first.await().isFailure)
        assertTrue(second.await().isFailure, "all awaiters see the shared failure")
        assertNull(resource.getIfLoaded(), "failure is not cached")

        assertEquals("ScreenComponent", resource.load(), "next load retries")
        assertEquals(2, loads)
        assertEquals("ScreenComponent", resource.getIfLoaded())
    }

    @Test
    fun lazyEntryPointResourceCancellationDoesNotKillSharedLoad() = runTest {
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val resource = LazyEntryPointResource {
            loads++
            gate.await()
            "ScreenComponent"
        }
        val cancelled = async { resource.load() }
        val survivor = async { resource.load() }
        runCurrent()
        assertEquals(1, loads)

        cancelled.cancel()
        assertFailsWith<CancellationException> { cancelled.await() }

        gate.complete(Unit)
        assertEquals("ScreenComponent", survivor.await(), "other awaiter unaffected")
        assertEquals(1, loads)
    }

    @Test
    fun lazyEntryPointResourceLoadCompletesAndCachesAfterSoleCallerCancels() = runTest {
        var loads = 0
        val gate = CompletableDeferred<Unit>()
        val resource = LazyEntryPointResource {
            loads++
            gate.await()
            "ScreenComponent"
        }
        val sole = launch { resource.load() }
        runCurrent()
        assertEquals(1, loads)
        sole.cancel()
        runCurrent()

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(
            "ScreenComponent", resource.getIfLoaded(),
            "detached shared load still completes and caches",
        )
        assertEquals("ScreenComponent", resource.load())
        assertEquals(1, loads)
    }

    @Test
    fun preloadEntryPointStartsRootResourceLoadInParallel() = runTest {
        var rootLoads = 0
        val gate = CompletableDeferred<Unit>()
        val resource = LazyEntryPointResource {
            rootLoads++
            gate.await()
            "RootComponent"
        }
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetches++
                GraphQLResponse(data = mapOf("counter" to 9))
            }),
            store = RelayStore(),
            normalizationDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val entryPoint = RelayEntryPoint<String>(rootResource = resource) { environment, scope, _ ->
            EntryPointPreloadProps(
                queries = mapOf("counter" to loadQuery(environment, scope, counterQuery)),
            )
        }
        val preloaded = preloadEntryPoint(env, backgroundScope, entryPoint, "home")
        runCurrent()
        assertEquals(1, rootLoads, "root load kicked off by preload")
        assertEquals(1, fetches, "queries preload in parallel")
        assertSame(resource, preloaded.rootResource)
        assertNull(resource.getIfLoaded())

        gate.complete(Unit)
        // Awaiting through the resource joins the same coalesced load.
        assertEquals("RootComponent", resource.load())
        assertEquals(1, rootLoads)

        preloaded.dispose()
        assertEquals("RootComponent", resource.getIfLoaded(), "dispose keeps cached root")
    }

    @Test
    fun preloadEntryPointRootFailureSurfacesOnNextLoadAndRetries() = runTest {
        var rootLoads = 0
        val resource = LazyEntryPointResource {
            rootLoads++
            if (rootLoads == 1) error("root boom")
            "RootComponent"
        }
        val (env, _) = countingEnv { GraphQLResponse(data = mapOf("counter" to 9)) }
        val entryPoint = RelayEntryPoint<String>(rootResource = resource) { environment, scope, _ ->
            EntryPointPreloadProps(
                queries = mapOf("counter" to loadQuery(environment, scope, counterQuery)),
            )
        }
        // Kickoff failure must not crash preload (backgroundScope would
        // otherwise surface it as an uncaught exception in runTest).
        val preloaded = preloadEntryPoint(env, backgroundScope, entryPoint, "home")
        runCurrent()
        assertEquals(1, rootLoads)
        assertNull(resource.getIfLoaded())

        assertEquals("RootComponent", resource.load(), "retry after kickoff failure")
        assertEquals(2, rootLoads)
        preloaded.dispose()
    }
}
