package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.LiveQueryMetadata
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestMetadata
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.query.stripLivePollingDirectives
import io.github.palindrom615.relay.runtime.query.textForNetwork
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop5 L5-3: `@live`/`@client_polling` directive support — operation
 * text stripping, codec behavior, and auto-start from request metadata
 * via [loadQuery] / [startMetadataDirectedQuery] (fake network,
 * virtual time).
 */
class LivePollingDirectiveTest {

    private fun counterQuery(metadata: RequestMetadata?, text: String): RelayQuery<Int?> =
        object : RelayQuery<Int?> {
            override val request = ConcreteRequest(
                params = RequestParameters(
                    "CounterQuery", OperationKind.QUERY, text = text, metadata = metadata,
                ),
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

    private val pollingQuery = counterQuery(
        RequestMetadata(live = LiveQueryMetadata(pollingIntervalMs = 1_000)),
        "query CounterQuery @client_polling(interval: 1000) {\n  counter\n}\n",
    )
    private val liveQuery = counterQuery(
        RequestMetadata(live = LiveQueryMetadata()),
        "query CounterQuery @live {\n  counter\n}\n",
    )
    private val plainQuery = counterQuery(null, "query CounterQuery {\n  counter\n}\n")

    private fun readCounter(env: RelayEnvironment, query: RelayQuery<Int?>): Int? =
        query.parseData(
            env.store.lookup(OperationDescriptor(query.request).root).data ?: emptyMap(),
        )

    // --- Operation text stripping ---

    @Test
    fun stripsOperationLevelLiveAndPollingDirectives() {
        assertEquals(
            "query Foo {\n  viewer { id }\n}\n",
            stripLivePollingDirectives("query Foo @live {\n  viewer { id }\n}\n"),
        )
        assertEquals(
            "query Foo {\n  viewer { id }\n}\n",
            stripLivePollingDirectives(
                "query Foo @client_polling(interval: 5000) {\n  viewer { id }\n}\n",
            ),
        )
        assertEquals(
            "query Foo {\n  viewer { id }\n}\n",
            stripLivePollingDirectives(
                "query Foo @live @client_polling(interval: 2000) {\n  viewer { id }\n}\n",
            ),
        )
        // Other operation directives stay.
        assertEquals(
            "query Foo @foo {\n  viewer { id }\n}\n",
            stripLivePollingDirectives("query Foo @live @foo {\n  viewer { id }\n}\n"),
        )
        // No directive: unchanged.
        val plain = "query Foo {\n  viewer { id }\n}\n"
        assertEquals(plain, stripLivePollingDirectives(plain))
    }

    @Test
    fun strippingIgnoresStringsCommentsVariableAndFieldDirectives() {
        // "@live" inside a string default (with doubled spaces that must
        // survive), a comment, a variable directive, and a field
        // directive inside the selection set are all untouched; only the
        // operation-level @client_polling is removed.
        val text = "# @live in a comment\n" +
            "query Foo(\n" +
            "  \$term: String = \"a  @live  b\"\n" +
            "  \$n: Int @live\n" +
            ") @client_polling(interval: 1000) {\n" +
            "  viewer @live { id }\n" +
            "}\n"
        assertEquals(
            "# @live in a comment\n" +
                "query Foo(\n" +
                "  \$term: String = \"a  @live  b\"\n" +
                "  \$n: Int @live\n" +
                ") {\n" +
                "  viewer @live { id }\n" +
                "}\n",
            stripLivePollingDirectives(text),
        )
        // @live_query is a different directive name: not stripped.
        val liveQueryText = "query Foo @live_query {\n  viewer { id }\n}\n"
        assertEquals(liveQueryText, stripLivePollingDirectives(liveQueryText))
    }

    @Test
    fun textForNetworkStripsOnlyWithLiveMetadata() {
        assertEquals(
            "query CounterQuery {\n  counter\n}\n",
            pollingQuery.request.params.textForNetwork(),
        )
        assertEquals(
            "query CounterQuery {\n  counter\n}\n",
            liveQuery.request.params.textForNetwork(),
        )
        // No metadata: text is sent as-is (hand-built @live for a
        // live-query-capable server keeps working).
        val handBuilt = RequestParameters(
            "Q", OperationKind.QUERY, text = "query Q @live { counter }",
        )
        assertEquals("query Q @live { counter }", handBuilt.textForNetwork())
        assertNull(
            RequestParameters("Q", OperationKind.QUERY).textForNetwork(),
        )
    }

    @Test
    fun codecSendsStrippedTextForDirectiveQueries() {
        val pollingBody = GraphQLJsonCodec.encodeRequest(
            pollingQuery.request.params, emptyMap(),
        )
        assertTrue(!pollingBody.contains("client_polling"), pollingBody)
        assertTrue(pollingBody.contains("query CounterQuery {"), pollingBody)

        val liveGet = GraphQLJsonCodec.encodeGetQueryString(
            liveQuery.request.params, emptyMap(),
        )
        assertTrue(!liveGet.contains("%40live"), liveGet)

        // Plain query text passes through untouched.
        val plainBody = GraphQLJsonCodec.encodeRequest(
            plainQuery.request.params, emptyMap(),
        )
        assertTrue(plainBody.contains("query CounterQuery {"), plainBody)
    }

    @Test
    fun liveQueryMetadataRejectsNonPositiveInterval() {
        assertFailsWith<IllegalArgumentException> { LiveQueryMetadata(0) }
        assertFailsWith<IllegalArgumentException> { LiveQueryMetadata(-5) }
        assertEquals(1L, LiveQueryMetadata(1).pollingIntervalMs)
        assertNull(LiveQueryMetadata().pollingIntervalMs)
    }

    // --- Auto-start via loadQuery ---

    @Test
    fun loadQueryAutoStartsPollingWithoutDoubleFetchAndDisposeStops() = runTest {
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to ++fetches))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val preloaded = loadQuery(env, backgroundScope, pollingQuery)
        runCurrent()
        assertEquals(1, fetches, "initial preload fetch only, no double fetch")
        assertEquals(1, readCounter(env, pollingQuery))

        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fetches, "first interval poll")
        assertEquals(2, readCounter(env, pollingQuery))

        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, fetches)

        preloaded.dispose()
        advanceTimeBy(5_000); runCurrent()
        assertEquals(3, fetches, "no polls after dispose")
    }

    @Test
    fun loadQueryOptOutDoesNotPoll() = runTest {
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to ++fetches))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val preloaded = loadQuery(
            env, backgroundScope, pollingQuery, enableDirectiveLivePolling = false,
        )
        runCurrent()
        assertEquals(1, fetches)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(1, fetches, "opted out: no interval polls")
        preloaded.dispose()
    }

    @Test
    fun loadQueryAutoStartsLiveStreamAndDisposeCancels() = runTest {
        var fetches = 0
        var subscribeCalls = 0
        var streamCancelled = false
        val pushes = MutableSharedFlow<GraphQLResponse>(extraBufferCapacity = 8)
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse(data = mapOf("counter" to ++fetches)) },
                subscribeFn = { _, _ ->
                    subscribeCalls++
                    pushes.onCompletion { streamCancelled = true }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val preloaded = loadQuery(env, backgroundScope, liveQuery)
        runCurrent()
        assertEquals(1, fetches, "initial preload fetch only")
        assertEquals(1, subscribeCalls, "live stream opened")
        assertEquals(1, readCounter(env, liveQuery))

        pushes.emit(GraphQLResponse(data = mapOf("counter" to 42)))
        runCurrent()
        assertEquals(42, readCounter(env, liveQuery), "pushed payload published")

        preloaded.dispose()
        runCurrent()
        assertTrue(streamCancelled, "dispose cancels the live stream")
    }

    @Test
    fun pollErrorsReportAndPollingContinues() = runTest {
        var fetches = 0
        val errors = mutableListOf<Throwable>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                fetches++
                if (fetches == 2) error("poll boom")
                GraphQLResponse(data = mapOf("counter" to fetches))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val preloaded = loadQuery(
            env, backgroundScope, pollingQuery,
            onDirectiveError = { errors.add(it) },
        )
        runCurrent()
        assertEquals(1, fetches)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fetches)
        assertEquals(1, errors.size)
        assertEquals("poll boom", errors.single().message)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, fetches, "polling continues after an error")
        assertEquals(3, readCounter(env, pollingQuery))
        preloaded.dispose()
    }

    @Test
    fun startMetadataDirectedQueryIsNullWithoutMetadata() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to 1))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        assertNull(startMetadataDirectedQuery(env, backgroundScope, plainQuery))
        // With an explicit fetch policy the handle owns the initial fetch.
        var fetches = 0
        val env2 = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to ++fetches))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val disposable = startMetadataDirectedQuery(
            env2, backgroundScope, pollingQuery,
            fetchPolicy = FetchPolicy.STORE_OR_NETWORK,
        )
        runCurrent()
        assertEquals(1, fetches, "initial fetch under STORE_OR_NETWORK")
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fetches)
        disposable!!.dispose()
        advanceTimeBy(3_000); runCurrent()
        assertEquals(2, fetches)
    }
}
