package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.TypedEntryPointPreloadProps
import io.github.palindrom615.relay.runtime.environment.TypedRelayEntryPoint
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.LiveQueryMetadata
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.query.RequestMetadata
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.MissingFragmentDataException
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Parity 10: Compose hook lifecycle, run headlessly on the Compose runtime
 * (no ui-test/desktop UI needed): null fragment refs, missing data,
 * variables/fetchKey changes, dispose on unmount, stale closures,
 * useQueryLoader defaults.
 */
class ComposeLifecycleTest {

    private class Headless(
        private val scope: TestScope,
        onError: ((Throwable) -> Unit)? = null,
    ) {
        private val frameClock = BroadcastFrameClock()
        private val recomposer = Recomposer(
            scope.coroutineContext + frameClock +
                kotlinx.coroutines.CoroutineExceptionHandler { _, t -> onError?.invoke(t) },
        )
        private val composition = Composition(NoOpApplier(), recomposer)

        init {
            scope.launch(frameClock) { recomposer.runRecomposeAndApplyChanges() }
        }

        fun setContent(content: @Composable () -> Unit) {
            composition.setContent(content)
            pump()
        }

        fun pump() {
            repeat(5) {
                Snapshot.sendApplyNotifications()
                frameClock.sendFrame(System.nanoTime())
                scope.advanceUntilIdle()
            }
        }

        /**
         * Bounded variant for polling content (loop5 L5-3): a polling
         * query reschedules its delay forever, so [pump]'s
         * advanceUntilIdle would never go idle. Runs only work due at
         * the current virtual time.
         */
        fun setContentBounded(content: @Composable () -> Unit) {
            composition.setContent(content)
            pumpCurrent()
        }

        fun pumpCurrent() {
            repeat(5) {
                Snapshot.sendApplyNotifications()
                frameClock.sendFrame(System.nanoTime())
                scope.testScheduler.runCurrent()
            }
        }

        fun dispose() {
            composition.dispose()
            recomposer.cancel()
            scope.advanceUntilIdle()
        }
    }

    private class NoOpApplier : AbstractApplier<Unit>(Unit) {
        override fun insertBottomUp(index: Int, instance: Unit) {}
        override fun insertTopDown(index: Int, instance: Unit) {}
        override fun move(from: Int, to: Int, count: Int) {}
        override fun remove(index: Int, count: Int) {}
        override fun onClear() {}
    }

    private val userQuery = object : RelayQuery<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("UserQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        args = listOf(NormalizationArgument.Variable("id", "id")),
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                "UserQuery",
                "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        args = listOf(ReaderArgument.Variable("id", "id")),
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String =
            (raw["user"] as Map<String, Any?>)["name"] as String
    }

    // Loop6 L6-2: hand-written equivalents of generated operations
    // with phantom-bound typed Variables.
    private object TypedUserQuery : RelayQuery<String> {
        data class Variables(val id: String) : RelayVariables<TypedUserQuery> {
            override fun toVariablesMap(): Map<String, Any?> = mapOf("id" to id)
        }

        override val request = ConcreteRequest(
            params = RequestParameters("TypedUserQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "TypedUserQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        args = listOf(NormalizationArgument.Variable("id", "id")),
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                "TypedUserQuery",
                "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        args = listOf(ReaderArgument.Variable("id", "id")),
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String =
            (raw["user"] as Map<String, Any?>)["name"] as String
    }

    private object TypedRenameMutation : RelayMutation<String> {
        data class Variables(val name: String) : RelayVariables<TypedRenameMutation> {
            override fun toVariablesMap(): Map<String, Any?> = mapOf("name" to name)
        }

        override val request = ConcreteRequest(
            params = RequestParameters("TypedRenameMutation", OperationKind.MUTATION),
            operation = NormalizationOperation(
                "TypedRenameMutation",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "renameUser",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                "TypedRenameMutation",
                "Mutation",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "renameUser",
                        selections = listOf(ReaderSelection.ScalarField("name")),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String =
            ((raw["renameUser"] as? Map<String, Any?>)?.get("name") as? String) ?: ""
    }

    private interface UserNameKey : FragmentRef<String>

    private interface UserPostsKey : FragmentRef<List<String>>

    private val userNameFragment = object : RelayFragment<UserNameKey, String> {
        override val fragment = ReaderFragment(
            "User_name",
            "User",
            selections = listOf(ReaderSelection.ScalarField("name")),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["name"] as String
    }

    private fun userRef(id: String): UserNameKey = object : UserNameKey {
        override val __id = id
        override val __fragments = mapOf("User_name" to emptyMap<String, Any?>())
    }

    private inner class Fixture {
        var networkCalls = 0
        var nameForId: (String) -> String = { id -> if (id == "2") "Bob" else "Alice" }
        var gate: CompletableDeferred<Unit>? = null
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                networkCalls++
                gate?.await()
                val id = vars["id"] as? String ?: "1"
                GraphQLResponse(data = mapOf("user" to mapOf("id" to id, "name" to nameForId(id))))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun nullFragmentRefAndMissingData() = runTest {
        val f = Fixture()
        val headless = Headless(this)
        var orNull: String? = "unset"
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                orNull = useFragmentOrNull(userNameFragment, null)
            }
        }
        assertNull(orNull)
        headless.dispose()

        // Missing data throws instead of silently parsing defaults.
        val errors = mutableListOf<Throwable>()
        val failing = Headless(this) { errors.add(it) }
        runCatching {
            failing.setContent {
                RelayEnvironmentProvider(f.env) {
                    useFragment(userNameFragment, userRef("u99"))
                }
            }
        }.exceptionOrNull()?.let { errors.add(it) }
        assertTrue(
            errors.any { it is MissingFragmentDataException },
            "expected MissingFragmentDataException, got $errors",
        )
        failing.dispose()
    }

    @Test
    fun variablesChangeRefetchesAndFetchKeyForcesRefetch() = runTest {
        val f = Fixture()
        val headless = Headless(this)
        var variables by mutableStateOf<Map<String, Any?>>(mapOf("id" to "1"))
        var fetchKey by mutableStateOf(1)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(userQuery, variables, FetchPolicy.STORE_OR_NETWORK, fetchKey)
            }
        }
        assertEquals(QueryResult.Success("Alice"), result)
        assertEquals(1, f.networkCalls)

        // Variables change: new operation, fetched.
        variables = mapOf("id" to "2")
        headless.pump()
        assertEquals(QueryResult.Success("Bob"), result)
        assertEquals(2, f.networkCalls)

        // Same variables + fresh data, but fetchKey change forces refetch.
        f.nameForId = { "Bobby" }
        fetchKey = 2
        headless.pump()
        assertEquals(QueryResult.Success("Bobby"), result)
        assertEquals(3, f.networkCalls)
        headless.dispose()
    }

    @Test
    fun storeAndNetworkEmitsCachedFirst() = runTest {
        val f = Fixture()
        f.env.execute(userQuery.request, mapOf("id" to "1"))
        f.nameForId = { "Alicia" }
        f.gate = CompletableDeferred()
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(userQuery, mapOf("id" to "1"), FetchPolicy.STORE_AND_NETWORK)
            }
        }
        assertEquals(QueryResult.Loading("Alice"), result)
        f.gate!!.complete(Unit)
        headless.pump()
        assertEquals(QueryResult.Success("Alicia"), result)
        headless.dispose()
    }

    @Test
    fun subscriptionUsesLatestCallbackAndDisposesOnUnmount() = runTest {
        val shared = MutableSharedFlow<GraphQLResponse>(extraBufferCapacity = 8)
        var subscribeCalls = 0
        var cancelled = false
        val subscription = object : RelaySubscription<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("MessageSub", OperationKind.SUBSCRIPTION),
                operation = NormalizationOperation(
                    "MessageSub",
                    selections = listOf(NormalizationSelection.ScalarField("text")),
                ),
                fragment = ReaderFragment(
                    "MessageSub",
                    "Subscription",
                    selections = listOf(ReaderSelection.ScalarField("text")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["text"] as String
        }
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    subscribeCalls++
                    flow {
                        try {
                            emitAll(shared)
                            awaitCancellation()
                        } finally {
                            cancelled = true
                        }
                    }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var version by mutableStateOf(1)
        val received = mutableListOf<Pair<Int, String>>()
        headless.setContent {
            RelayEnvironmentProvider(env) {
                val capturedVersion = version
                useSubscription(subscription, onNext = { received.add(capturedVersion to it) })
            }
        }
        shared.tryEmit(GraphQLResponse(data = mapOf("text" to "one")))
        headless.pump()
        // Callback identity changes; subscription must not restart, and the
        // latest callback must receive the next event (no stale closure).
        version = 2
        headless.pump()
        shared.tryEmit(GraphQLResponse(data = mapOf("text" to "two")))
        headless.pump()
        assertEquals(listOf(1 to "one", 2 to "two"), received)
        assertEquals(1, subscribeCalls)
        headless.dispose()
        assertTrue(cancelled)
    }

    @Test
    fun queryLoaderDefaultsAndDisposeOnUnmount() = runTest {
        val f = Fixture()
        val headless = Headless(this)
        var loader: QueryLoader<String>? = null
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                val current = useQueryLoader(userQuery)
                loader = current
                current.queryRef?.let { ref ->
                    result = usePreloadedQuery(userQuery, ref)
                }
            }
        }
        // Default fetch policy (store-or-network) via load(variables).
        loader!!.load(mapOf("id" to "1"))
        headless.pump()
        assertEquals(QueryResult.Success("Alice"), result)
        val preloaded = loader!!.queryRef!!
        assertFalse(preloaded.isDisposed)
        headless.dispose()
        assertTrue(preloaded.isDisposed, "queryRef disposed on unmount")
    }

    @Test
    fun paginationNullRefIsInert() = runTest {
        val f = Fixture()
        val paginationFragment = object : RelayPaginationFragment<UserNameKey, String> {
            override val refetchQuery = userQuery
            override val paginationMetadata = PaginationMetadata(
                connectionKey = "User_posts",
                connectionPath = listOf("posts"),
            )
            override val fragment = userNameFragment.fragment
            override fun parseData(raw: Map<String, Any?>): String = raw["name"] as String
        }
        val headless = Headless(this)
        var result: PaginationResult<String?>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = usePaginationFragmentOrNull(paginationFragment, null)
            }
        }
        assertNull(result!!.data)
        assertFalse(result!!.hasNext)
        var completed: Throwable? = IllegalStateException("not called")
        result!!.loadNextWithCallback(1) { completed = it }
        assertNull(completed)
        assertEquals(0, f.networkCalls)
        headless.dispose()
    }

    @Test
    fun mutationIsInFlightCountsConcurrentCommits() = runTest {
        val gates = mapOf("a" to CompletableDeferred<Unit>(), "b" to CompletableDeferred<Unit>())
        val mutation = object : RelayMutation<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("RenameMutation", OperationKind.MUTATION),
                operation = NormalizationOperation(
                    "RenameMutation",
                    selections = listOf(NormalizationSelection.ScalarField("renamed")),
                ),
                fragment = ReaderFragment(
                    "RenameMutation",
                    "Mutation",
                    selections = listOf(ReaderSelection.ScalarField("renamed")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["renamed"] as String
        }
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                gates[vars["tag"] as String]?.await()
                GraphQLResponse(data = mapOf("renamed" to "done"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var mutationResult: MutationResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                mutationResult = useMutationState(mutation)
            }
        }
        assertFalse(mutationResult!!.isInFlight)
        mutationResult!!.commit(MutationConfig(variables = mapOf("tag" to "a")))
        mutationResult!!.commit(MutationConfig(variables = mapOf("tag" to "b")))
        headless.pump()
        assertTrue(mutationResult!!.isInFlight)
        gates["a"]!!.complete(Unit)
        headless.pump()
        assertTrue(mutationResult!!.isInFlight, "second commit still in flight")
        gates["b"]!!.complete(Unit)
        headless.pump()
        assertFalse(mutationResult!!.isInFlight)
        headless.dispose()
    }

    @Test
    fun useClientQueryReadsClientFieldsAndReactsToLocalUpdate() = runTest {
        val query = object : RelayQuery<Int?> {
            override val request = ConcreteRequest(
                params = RequestParameters("ClientCounterQuery", OperationKind.QUERY),
                operation = NormalizationOperation("ClientCounterQuery"),
                fragment = ReaderFragment(
                    "ClientCounterQuery",
                    "Query",
                    selections = listOf(
                        ReaderSelection.ClientExtension(
                            listOf(ReaderSelection.ScalarField("localCounter")),
                        ),
                    ),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): Int? =
                (raw["localCounter"] as? Number)?.toInt()
        }
        var networkCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                networkCalls++
                GraphQLResponse(data = emptyMap())
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var observed: Int? = -1
        headless.setContent {
            RelayEnvironmentProvider(env) {
                observed = useClientQuery(query)
            }
        }
        assertNull(observed)
        env.store.commitUpdate { proxy ->
            proxy.get(io.github.palindrom615.relay.runtime.store.ROOT_ID)?.setValue(42, "localCounter")
        }
        headless.pump()
        assertEquals(42, observed)
        assertEquals(0, networkCalls)
        headless.dispose()
    }

    @Test
    fun entryPointLoaderPreloadsAndDisposesOnUnmount() = runTest {
        val query = object : RelayQuery<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("EntryQuery", OperationKind.QUERY),
                operation = NormalizationOperation(
                    "EntryQuery",
                    selections = listOf(NormalizationSelection.ScalarField("title")),
                ),
                fragment = ReaderFragment(
                    "EntryQuery", "Query",
                    selections = listOf(ReaderSelection.ScalarField("title")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["title"] as String
        }
        val entryPoint = io.github.palindrom615.relay.runtime.environment.RelayEntryPoint<String> { env, scope, _ ->
            io.github.palindrom615.relay.runtime.environment.EntryPointPreloadProps(
                queries = mapOf("entry" to loadQuery(env, scope, query)),
            )
        }
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("title" to "Hello"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var loader: EntryPointLoader<String>? = null
        var rendered: String? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                loader = useEntryPointLoader(entryPoint)
                loader!!.preloadedEntryPoint?.let { preloaded ->
                    EntryPointContainer(preloaded) { queries, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val result = usePreloadedQuery(
                            query,
                            queries.getValue("entry") as PreloadedQuery<String>,
                        )
                        rendered = (result as? QueryResult.Success)?.data
                    }
                }
            }
        }
        loader!!.loadEntryPoint("home")
        headless.pump()
        assertEquals("Hello", rendered)
        val preloaded = loader!!.preloadedEntryPoint!!
        headless.dispose()
        assertTrue(preloaded.isDisposed)
    }

    @Test
    fun pluralFragmentParsesOnlyChangedItems() = runTest {
        // Parity item 26: one changed item re-parses only that item.
        var parseCalls = 0
        val countingFragment = object : RelayFragment<UserNameKey, String> {
            override val fragment = ReaderFragment(
                "User_name", "User",
                selections = listOf(ReaderSelection.ScalarField("name")),
            )
            override fun parseData(raw: Map<String, Any?>): String {
                parseCalls++
                return raw["name"] as String
            }
        }
        val f = Fixture()
        f.env.store.commitUpdate { proxy ->
            for ((id, name) in listOf("u1" to "One", "u2" to "Two", "u3" to "Three")) {
                proxy.create(id, "User").setValue(name, "name")
            }
        }
        val headless = Headless(this)
        var names: List<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                names = usePluralFragment(
                    countingFragment,
                    listOf(userRef("u1"), userRef("u2"), userRef("u3")),
                )
            }
        }
        assertEquals(listOf("One", "Two", "Three"), names)
        assertEquals(3, parseCalls)

        f.env.store.commitUpdate { proxy ->
            proxy.get("u2")?.setValue("Two (updated)", "name")
        }
        headless.pump()
        assertEquals(listOf("One", "Two (updated)", "Three"), names)
        assertEquals(4, parseCalls, "only the changed item is re-parsed")
        headless.dispose()
    }

    @Test
    fun lazyLoadQueryParsesFetchedDataOnce() = runTest {
        // Parity item 26: subscription callback + post-fetch lookup used
        // to parseData the same payload twice.
        var parseCalls = 0
        val countingQuery = object : RelayQuery<String> {
            override val request = userQuery.request
            override fun parseData(raw: Map<String, Any?>): String {
                parseCalls++
                return userQuery.parseData(raw)
            }
        }
        val f = Fixture()
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(countingQuery, mapOf("id" to "1"))
            }
        }
        headless.pump()
        assertEquals(QueryResult.Success("Alice"), result)
        assertEquals(1, parseCalls, "fetched data parsed exactly once")
        headless.dispose()
    }

    // Loop5 L5-1 regression tests.
    private fun textSubscription() = object : RelaySubscription<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("TextSub", OperationKind.SUBSCRIPTION),
            operation = NormalizationOperation(
                "TextSub",
                selections = listOf(NormalizationSelection.ScalarField("text")),
            ),
            fragment = ReaderFragment(
                "TextSub",
                "Subscription",
                selections = listOf(ReaderSelection.ScalarField("text")),
            ),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["text"] as String
    }

    @Test
    fun subscriptionErrorDoesNotAlsoComplete() = runTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flow {
                        emit(GraphQLResponse(data = mapOf("text" to "one")))
                        throw IllegalStateException("socket died")
                    }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        val sub = textSubscription()
        val received = mutableListOf<String>()
        var errors = 0
        var completions = 0
        headless.setContent {
            RelayEnvironmentProvider(env) {
                useSubscription(
                    sub,
                    onNext = { received.add(it) },
                    onError = { errors++ },
                    onCompleted = { completions++ },
                )
            }
        }
        headless.pump()
        assertEquals(listOf("one"), received)
        assertEquals(1, errors)
        assertEquals(0, completions, "onCompleted must not fire after onError")
        headless.dispose()
    }

    @Test
    fun subscriptionDeliverPolicyDeliversPartialDataWithErrors() = runTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flow {
                        emit(
                            GraphQLResponse(
                                data = mapOf("text" to "partial"),
                                errors = listOf(GraphQLError("field blew up")),
                            ),
                        )
                        emit(GraphQLResponse(data = mapOf("text" to "next")))
                    }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            graphQLErrorPolicy = GraphQLErrorPolicy.DELIVER,
        )
        val headless = Headless(this)
        val sub = textSubscription()
        val received = mutableListOf<String>()
        var errors = 0
        var completions = 0
        headless.setContent {
            RelayEnvironmentProvider(env) {
                useSubscription(
                    sub,
                    onNext = { received.add(it) },
                    onError = { errors++ },
                    onCompleted = { completions++ },
                )
            }
        }
        headless.pump()
        assertEquals(listOf("partial", "next"), received)
        assertEquals(0, errors)
        assertEquals(1, completions)
        headless.dispose()
    }

    @Test
    fun lazyLoadQueryLoadingNotFlippedByStoreUpdateAndRootDeletionSurfaces() = runTest {
        val f = Fixture()
        f.env.execute(userQuery.request, mapOf("id" to "1"))
        f.nameForId = { "Alicia" }
        f.gate = CompletableDeferred()
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(
                    userQuery, mapOf("id" to "1"), FetchPolicy.STORE_AND_NETWORK,
                )
            }
        }
        assertEquals(QueryResult.Loading("Alice"), result)
        // An unrelated store write while the fetch is in flight refreshes
        // the cached data but must not flip Loading -> Success.
        f.env.store.commitUpdate { proxy ->
            proxy.get("1")?.setValue("Alicia (local)", "name")
        }
        headless.pump()
        assertEquals(QueryResult.Loading("Alicia (local)"), result)
        f.gate!!.complete(Unit)
        headless.pump()
        assertEquals(QueryResult.Success("Alicia"), result)
        // Deleting the root record must surface Error, not stale Success.
        f.env.store.commitUpdate { proxy ->
            proxy.delete(io.github.palindrom615.relay.runtime.store.ROOT_ID)
        }
        headless.pump()
        val error = result as? QueryResult.Error
        assertTrue(error != null, "expected Error after root deletion, got $result")
        assertEquals("Alicia", error!!.data)
        headless.dispose()
    }

    @Test
    fun lazyLoadQueryFetchPolicyChangeResubscribes() = runTest {
        val f = Fixture()
        val headless = Headless(this)
        var policy by mutableStateOf(FetchPolicy.STORE_OR_NETWORK)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(userQuery, mapOf("id" to "1"), policy)
            }
        }
        assertEquals(QueryResult.Success("Alice"), result)
        // Policy change: NETWORK_ONLY refetches (gated) and shows Loading.
        f.nameForId = { "Alicia" }
        f.gate = CompletableDeferred()
        policy = FetchPolicy.NETWORK_ONLY
        headless.pump()
        assertEquals(QueryResult.Loading<String>(), result)
        // Store updates during the gated fetch must reach the NEW policy's
        // state (previously the stale subscription wrote to the old one)
        // without flipping to Success or leaking cached data.
        f.env.store.commitUpdate { proxy ->
            proxy.get("1")?.setValue("Local", "name")
        }
        headless.pump()
        assertEquals(QueryResult.Loading<String>(), result)
        f.gate!!.complete(Unit)
        headless.pump()
        assertEquals(QueryResult.Success("Alicia"), result)
        // And back: STORE_ONLY serves the store without fetching.
        val callsBefore = f.networkCalls
        policy = FetchPolicy.STORE_ONLY
        headless.pump()
        assertEquals(QueryResult.Success("Alicia"), result)
        assertEquals(callsBefore, f.networkCalls)
        headless.dispose()
    }

    @Test
    fun deliverPolicySuccessCarriesErrorsAndMutationOnCompletedWithErrors() = runTest {
        // Loop5 L5-8 surface, loop6 L6-10 default policy.
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, _ ->
                if (params.operationKind == OperationKind.MUTATION) {
                    GraphQLResponse(
                        data = mapOf("renamed" to "partial"),
                        errors = listOf(GraphQLError("email failed")),
                    )
                } else {
                    GraphQLResponse(
                        data = mapOf("user" to mapOf("id" to "1", "name" to "Alice")),
                        errors = listOf(GraphQLError("avatar failed")),
                    )
                }
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            // No graphQLErrorPolicy: DELIVER is the default (loop6 L6-10).
        )
        val mutation = object : RelayMutation<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("RenameMutation", OperationKind.MUTATION),
                operation = NormalizationOperation(
                    "RenameMutation",
                    selections = listOf(NormalizationSelection.ScalarField("renamed")),
                ),
                fragment = ReaderFragment(
                    "RenameMutation",
                    "Mutation",
                    selections = listOf(ReaderSelection.ScalarField("renamed")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["renamed"] as String
        }
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        var mutationResult: MutationResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(userQuery, mapOf("id" to "1"))
                mutationResult = useMutationState(mutation)
            }
        }
        headless.pump()
        val success = result as? QueryResult.Success
        assertTrue(success != null, "expected Success, got $result")
        assertEquals("Alice", success!!.data)
        assertEquals(listOf("avatar failed"), success.errors.map { it.message })

        var completed: String? = null
        var completedWithErrors: Pair<String?, List<String>>? = null
        var errored: Throwable? = null
        mutationResult!!.commit(
            MutationConfig(
                onCompleted = { completed = it },
                onError = { errored = it },
                onCompletedWithErrors = { data, errors ->
                    completedWithErrors = data to errors.map { it.message }
                },
            ),
        )
        headless.pump()
        assertEquals("partial", completed)
        assertEquals("partial" to listOf("email failed"), completedWithErrors)
        assertEquals(null, errored)
        assertFalse(mutationResult!!.isInFlight)
        headless.dispose()
    }

    @Test
    fun useLazyLoadQueryRendersDeferredChunksProgressively() = runTest {
        // Loop5 L5-6: a @defer query on the standard useLazyLoadQuery
        // path consumes the network stream; the first chunk renders as
        // Loading(partial), the deferred chunk completes to Success.
        val gate = CompletableDeferred<Unit>()
        val deferQuery = object : RelayQuery<String> {
            override val request = ConcreteRequest(
                params = RequestParameters(
                    "UserDeferQuery", OperationKind.QUERY,
                    text = "query UserDeferQuery { user { id name ...Bio @defer } }",
                ),
                operation = NormalizationOperation(
                    name = "UserDeferQuery",
                    selections = listOf(
                        NormalizationSelection.LinkedField(
                            name = "user",
                            concreteType = "User",
                            selections = listOf(
                                NormalizationSelection.ScalarField("id"),
                                NormalizationSelection.ScalarField("name"),
                                NormalizationSelection.Defer(
                                    label = "Bio_defer",
                                    selections = listOf(
                                        NormalizationSelection.ScalarField("bio"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                fragment = ReaderFragment(
                    "UserDeferQuery",
                    "Query",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "user",
                            selections = listOf(
                                ReaderSelection.ScalarField("id"),
                                ReaderSelection.ScalarField("name"),
                                ReaderSelection.ScalarField("bio"),
                            ),
                        ),
                    ),
                ),
            )

            @Suppress("UNCHECKED_CAST")
            override fun parseData(raw: Map<String, Any?>): String {
                val user = raw["user"] as Map<String, Any?>
                return "${user["name"]}/${user["bio"]}"
            }
        }
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                streamFetchFn = { _, _ ->
                    flow {
                        emit(
                            GraphQLResponse(
                                data = mapOf(
                                    "user" to mapOf("id" to "u1", "name" to "Alice"),
                                ),
                                hasNext = true,
                            ),
                        )
                        gate.await()
                        emit(
                            GraphQLResponse(
                                incremental = listOf(
                                    IncrementalPayload(
                                        label = "Bio_defer",
                                        path = listOf("user"),
                                        data = mapOf("bio" to "Deferred"),
                                    ),
                                ),
                                hasNext = false,
                            ),
                        )
                    }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(deferQuery, fetchPolicy = FetchPolicy.STORE_OR_NETWORK)
            }
        }
        // First chunk published progressively: partial data renders
        // under Loading while the deferred chunk is still in flight.
        assertEquals(QueryResult.Loading("Alice/null"), result)
        gate.complete(Unit)
        headless.pump()
        assertEquals(QueryResult.Success("Alice/Deferred"), result)
        headless.dispose()
    }

    // --- Loop5 L5-3: @live/@client_polling directive auto-start ---

    private fun counterQuery(metadata: RequestMetadata?): RelayQuery<Int?> =
        object : RelayQuery<Int?> {
            override val request = ConcreteRequest(
                params = RequestParameters(
                    "CounterQuery", OperationKind.QUERY,
                    text = "query CounterQuery { counter }", metadata = metadata,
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

    private val pollingCounterQuery = counterQuery(
        RequestMetadata(live = LiveQueryMetadata(pollingIntervalMs = 1_000)),
    )
    private val liveCounterQuery = counterQuery(
        RequestMetadata(live = LiveQueryMetadata()),
    )

    @Test
    fun lazyLoadQueryAutoStartsClientPollingWithoutDoubleFetch() = runTest {
        var networkCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to ++networkCalls))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<Int?>? = null
        headless.setContentBounded {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(pollingCounterQuery)
            }
        }
        assertEquals(QueryResult.Success(1), result)
        assertEquals(1, networkCalls, "initial fetch only, no double fetch")

        advanceTimeBy(1_000)
        headless.pumpCurrent()
        assertEquals(2, networkCalls, "first interval poll")
        assertEquals(QueryResult.Success(2), result)

        advanceTimeBy(1_000)
        headless.pumpCurrent()
        assertEquals(3, networkCalls)
        assertEquals(QueryResult.Success(3), result)

        headless.dispose()
        advanceTimeBy(5_000)
        assertEquals(3, networkCalls, "polling stops on unmount")
    }

    @Test
    fun lazyLoadQueryDirectiveOptOutDoesNotPoll() = runTest {
        var networkCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to ++networkCalls))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<Int?>? = null
        headless.setContentBounded {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(
                    pollingCounterQuery, enableDirectiveLivePolling = false,
                )
            }
        }
        assertEquals(QueryResult.Success(1), result)
        advanceTimeBy(5_000)
        headless.pumpCurrent()
        assertEquals(1, networkCalls, "opted out: no interval polls")
        headless.dispose()
    }

    @Test
    fun usePollingQueryDoesNotDoubleStartDirectivePolling() = runTest {
        var networkCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("counter" to ++networkCalls))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<Int?>? = null
        headless.setContentBounded {
            RelayEnvironmentProvider(env) {
                // Explicit 3s interval over a @client_polling(1000) query:
                // only the explicit hook may poll.
                result = usePollingQuery(pollingCounterQuery, intervalMs = 3_000)
            }
        }
        assertEquals(QueryResult.Success(1), result)
        assertEquals(1, networkCalls)
        advanceTimeBy(1_000)
        headless.pumpCurrent()
        assertEquals(1, networkCalls, "directive auto-start must not also poll")
        advanceTimeBy(2_000)
        headless.pumpCurrent()
        assertEquals(2, networkCalls, "explicit interval poll")
        assertEquals(QueryResult.Success(2), result)
        headless.dispose()
    }

    @Test
    fun lazyLoadQueryAutoStartsLiveStream() = runTest {
        var networkCalls = 0
        var subscribeCalls = 0
        var streamCancelled = false
        val pushes = MutableSharedFlow<GraphQLResponse>(extraBufferCapacity = 8)
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(data = mapOf("counter" to ++networkCalls))
                },
                subscribeFn = { _, _ ->
                    subscribeCalls++
                    pushes.onCompletion { streamCancelled = true }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<Int?>? = null
        headless.setContentBounded {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(liveCounterQuery)
            }
        }
        assertEquals(QueryResult.Success(1), result)
        assertEquals(1, networkCalls, "initial fetch only, no double fetch")
        assertEquals(1, subscribeCalls, "live stream opened")

        pushes.emit(GraphQLResponse(data = mapOf("counter" to 42)))
        headless.pumpCurrent()
        assertEquals(QueryResult.Success(42), result, "pushed payload recomposes")

        headless.dispose()
        assertTrue(streamCancelled, "live stream stops on unmount")
    }

    @Test
    fun typedVariablesHooksAndMutationConfig() = runTest {
        // Loop6 L6-2: typed useLazyLoadQuery + MutationConfig typed
        // constructor + QueryLoader.load(typed).
        val f = Fixture()
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        var mutationResult: MutationResult<String>? = null
        var loader: QueryLoader<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(TypedUserQuery, TypedUserQuery.Variables(id = "2"))
                mutationResult = useMutationState(TypedRenameMutation)
                loader = useQueryLoader(TypedUserQuery)
            }
        }
        headless.pump()
        assertEquals(QueryResult.Success("Bob"), result)

        var completed: String? = null
        mutationResult!!.commit(
            MutationConfig(
                variables = TypedRenameMutation.Variables(name = "Carol"),
                onCompleted = { completed = it },
            ),
        )
        headless.pump()
        // Fixture network answers every fetch with a user payload; the
        // mutation parse yields "" for it, but completion must fire and
        // variables must have reached the network (name var unused by
        // fixture, id defaults to "1" -> Alice payload).
        assertEquals("", completed)
        assertFalse(mutationResult!!.isInFlight)

        loader!!.load(TypedUserQuery.Variables(id = "1"))
        headless.pump()
        assertEquals("1", loader!!.queryRef!!.variables["id"])
        headless.dispose()
    }

    @Test
    fun mutationContinuesOnUnmountByDefault() = runTest {
        // Loop6 L6-9a default CONTINUE_ON_UNMOUNT (React Relay parity).
        val gate = CompletableDeferred<Unit>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                gate.await()
                GraphQLResponse(
                    data = mapOf(
                        "renameUser" to mapOf("id" to "u1", "name" to vars["name"]),
                    ),
                )
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        env.store.commitUpdate { proxy ->
            proxy.create("u1", "User").setValue("Alice", "name")
        }
        val headless = Headless(this)
        var mutationResult: MutationResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                mutationResult = useMutationState(TypedRenameMutation)
            }
        }
        var completed: String? = null
        var errored: Throwable? = null
        mutationResult!!.commit(
            MutationConfig(
                variables = TypedRenameMutation.Variables(name = "Server"),
                optimisticUpdater = { it.get("u1")?.setValue("Optimistic", "name") },
                onCompleted = { completed = it },
                onError = { errored = it },
            ),
        )
        headless.pump()
        assertTrue(mutationResult!!.isInFlight)

        // Unmount while in flight: default policy must not cancel.
        headless.dispose()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("Server", completed, "callback fires after unmount under CONTINUE")
        assertEquals(null, errored)
        val selector = io.github.palindrom615.relay.runtime.store.SingularReaderSelector(
            "u1",
            ReaderFragment(
                "User_name", "User",
                selections = listOf(ReaderSelection.ScalarField("name")),
            ),
        )
        assertEquals(
            "Server",
            env.store.lookup(selector).data?.get("name"),
            "server result published after unmount, optimistic replaced",
        )
    }

    @Test
    fun mutationCancelsOnUnmountWithCancelPolicy() = runTest {
        // Loop6 L6-9a opt-in CANCEL_ON_UNMOUNT.
        val gate = CompletableDeferred<Unit>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                gate.await()
                GraphQLResponse(
                    data = mapOf(
                        "renameUser" to mapOf("id" to "u1", "name" to vars["name"]),
                    ),
                )
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        env.store.commitUpdate { proxy ->
            proxy.create("u1", "User").setValue("Alice", "name")
        }
        val selector = io.github.palindrom615.relay.runtime.store.SingularReaderSelector(
            "u1",
            ReaderFragment(
                "User_name", "User",
                selections = listOf(ReaderSelection.ScalarField("name")),
            ),
        )
        val headless = Headless(this)
        var mutationResult: MutationResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                mutationResult = useMutationState(
                    TypedRenameMutation,
                    MutationUnmountPolicy.CANCEL_ON_UNMOUNT,
                )
            }
        }
        var completed: String? = null
        var errored: Throwable? = null
        mutationResult!!.commit(
            MutationConfig(
                variables = TypedRenameMutation.Variables(name = "Server"),
                optimisticUpdater = { it.get("u1")?.setValue("Optimistic", "name") },
                onCompleted = { completed = it },
                onError = { errored = it },
            ),
        )
        headless.pump()
        assertEquals("Optimistic", env.store.lookup(selector).data?.get("name"))

        headless.dispose()
        advanceUntilIdle()
        assertEquals(
            "Alice",
            env.store.lookup(selector).data?.get("name"),
            "optimistic layer rolled back on unmount under CANCEL",
        )
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(null, completed, "no completion callback after cancel")
        assertEquals(null, errored, "no error callback after cancel")
        assertEquals(
            "Alice",
            env.store.lookup(selector).data?.get("name"),
            "late server response not published",
        )
    }

    @Test
    fun typedEntryPointLoaderAndContainer() = runTest {
        // Loop6 L6-9b: typed queries/extraProps, no string keys/casts.
        val f = Fixture()
        data class Queries(val user: PreloadedQuery<String>)
        data class Extra(val title: String)
        val entryPoint = TypedRelayEntryPoint<String, Queries, Extra> { environment, scope, userId ->
            val user = loadQuery(
                environment, scope, TypedUserQuery, TypedUserQuery.Variables(id = userId),
            )
            TypedEntryPointPreloadProps(
                queries = Queries(user = user),
                extraProps = Extra(title = "User $userId"),
                disposables = listOf(user),
            )
        }
        val headless = Headless(this)
        var loader: TypedEntryPointLoader<String, Queries, Extra>? = null
        var rendered: String? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                loader = useTypedEntryPointLoader(entryPoint)
                loader!!.preloadedEntryPoint?.let { preloaded ->
                    TypedEntryPointContainer(preloaded) { queries, extra, props ->
                        rendered = "${extra.title}:$props:${queries.user.variables["id"]}"
                    }
                }
            }
        }
        loader!!.loadEntryPoint("2")
        headless.pump()
        assertEquals("User 2:2:2", rendered)
        val preloaded = loader!!.preloadedEntryPoint!!
        headless.dispose()
        assertTrue(preloaded.isDisposed, "loader disposes typed preload on unmount")
        assertTrue(preloaded.queries.user.isDisposed)
    }

    // ---- Loop8 regression tests ----

    @Test
    fun lazyLoadStoreOnlyPublishBetweenCompositionAndEffectIsNotLost() = runTest {
        // Registration race (loop8 HIGH-6): the sibling publishes during
        // the first composition, after useLazyLoadQuery's initial read
        // (STORE_ONLY Error on the empty store) but before its
        // DisposableEffect registers the subscription. The publish must
        // reconcile the result to Success, not be lost forever.
        val f = Fixture()
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        var published = false
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = useLazyLoadQuery(
                    userQuery, mapOf("id" to "1"), FetchPolicy.STORE_ONLY,
                )
                if (!published) {
                    published = true
                    f.env.store.commitUpdate { proxy ->
                        val user = proxy.create("1", "User")
                        user.setValue("1", "id")
                        user.setValue("Alice", "name")
                        proxy.get(io.github.palindrom615.relay.runtime.store.ROOT_ID)
                            ?.setLinkedRecord(user, "user", mapOf("id" to "1"))
                    }
                }
            }
        }
        headless.pump()
        assertEquals(QueryResult.Success("Alice"), result)
        assertEquals(0, f.networkCalls)
        headless.dispose()
    }

    @Test
    fun preloadedQueryDeletionBetweenCompositionAndEffectSurfacesError() = runTest {
        // Registration race + missing/deleted (loop8): root deleted
        // after the initial render read but before subscription
        // registration must surface Error, not stale Success.
        val f = Fixture()
        f.env.execute(userQuery.request, mapOf("id" to "1"))
        val preloaded = loadQuery(
            f.env, this, userQuery, mapOf("id" to "1"), FetchPolicy.STORE_ONLY,
        )
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        var deleted = false
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = usePreloadedQuery(userQuery, preloaded)
                if (!deleted) {
                    deleted = true
                    f.env.store.commitUpdate { proxy ->
                        proxy.delete(io.github.palindrom615.relay.runtime.store.ROOT_ID)
                    }
                }
            }
        }
        headless.pump()
        val error = result as? QueryResult.Error
        assertTrue(error != null, "expected Error after deletion, got $result")
        assertEquals("Alice", error!!.data)
        headless.dispose()
    }

    @Test
    fun preloadedQuerySettledMissingIsErrorNotPermanentLoading() = runTest {
        val f = Fixture()
        val preloaded = loadQuery(
            f.env, this, userQuery, mapOf("id" to "1"), FetchPolicy.STORE_ONLY,
        )
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = usePreloadedQuery(userQuery, preloaded)
            }
        }
        headless.pump()
        val error = result as? QueryResult.Error
        assertTrue(
            error?.throwable is MissingFragmentDataException,
            "expected MissingFragmentDataException Error, got $result",
        )
        headless.dispose()
    }

    @Test
    fun preloadedQueryExternalDeletionAfterSuccessSurfacesError() = runTest {
        val f = Fixture()
        val preloaded = loadQuery(f.env, this, userQuery, mapOf("id" to "1"))
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(f.env) {
                result = usePreloadedQuery(userQuery, preloaded)
            }
        }
        headless.pump()
        assertEquals(QueryResult.Success("Alice"), result)
        f.env.store.commitUpdate { proxy ->
            proxy.delete(io.github.palindrom615.relay.runtime.store.ROOT_ID)
        }
        headless.pump()
        val error = result as? QueryResult.Error
        assertTrue(error != null, "expected Error after deletion, got $result")
        assertEquals("Alice", error!!.data)
        headless.dispose()
    }

    // Client-edge fixture (loop8): viewer -> u1 (Ada), whose
    // bestFriend client edge targets u2 (Bob, not in store).
    private fun clientEdgeRequest(): ConcreteRequest = ConcreteRequest(
        params = RequestParameters(
            name = "ClientEdgeQuery_User_user_bestFriend",
            operationKind = OperationKind.QUERY,
            text = "query ClientEdgeQuery_User_user_bestFriend(\$id: ID!) " +
                "{ node(id: \$id) { __typename id ... on User { name } } }",
        ),
        operation = NormalizationOperation(
            name = "ClientEdgeQuery_User_user_bestFriend",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "node",
                    args = listOf(NormalizationArgument.Variable("id", "id")),
                    selections = listOf(
                        NormalizationSelection.ScalarField("__typename"),
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.InlineFragment(
                            type = "User",
                            selections = listOf(
                                NormalizationSelection.ScalarField("name"),
                            ),
                        ),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment(
            name = "ClientEdgeQuery_User_user_bestFriend",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "node",
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("name"),
                    ),
                ),
            ),
        ),
    )

    private fun bestFriendEdge() = ReaderSelection.ClientEdgeToServerObject(
        backingField = ReaderSelection.RelayResolver(
            name = "bestFriend",
            fragment = ReaderFragment(
                name = "UserBestFriend_user",
                type = "User",
                selections = listOf(ReaderSelection.ScalarField("id")),
            ),
            fragmentName = "UserBestFriend_user",
            resolverModule = "Edges.bestFriend",
        ),
        linkedField = ReaderSelection.LinkedField(
            name = "bestFriend",
            concreteType = "User",
            selections = listOf(
                ReaderSelection.ScalarField("id"),
                ReaderSelection.ScalarField("name"),
            ),
        ),
        operation = clientEdgeRequest(),
        operationName = "ClientEdgeQuery_User_user_bestFriend",
    )

    private fun clientEdgeStore(): RelayStore {
        val registry = io.github.palindrom615.relay.runtime.store.RelayResolverRegistry()
            .register("User", "bestFriend") { _, _ -> mapOf("id" to "u2") }
        return RelayStore(
            io.github.palindrom615.relay.runtime.store.RecordSource(
                mapOf(
                    io.github.palindrom615.relay.runtime.store.ROOT_ID to
                        io.github.palindrom615.relay.runtime.store.Record(
                            io.github.palindrom615.relay.runtime.store.ROOT_ID, "__Root",
                            mutableMapOf(
                                "viewer" to
                                    io.github.palindrom615.relay.runtime.store.RecordValue
                                        .LinkedRecordRef("u1"),
                            ),
                        ),
                    "u1" to io.github.palindrom615.relay.runtime.store.Record(
                        "u1", "User",
                        mutableMapOf(
                            "id" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .ScalarValue("u1"),
                            "name" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .ScalarValue("Ada"),
                        ),
                    ),
                ),
            ),
            relayResolvers = registry,
        )
    }

    private val bestFriendFragment = object : RelayFragment<UserNameKey, String> {
        override val fragment = ReaderFragment(
            "User_user",
            "User",
            selections = listOf(
                ReaderSelection.ScalarField("name"),
                bestFriendEdge(),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String =
            ((raw["bestFriend"] as? Map<String, Any?>)?.get("name") as? String)
                ?: "none:${raw["name"]}"
    }

    private fun bestFriendRef(): UserNameKey = object : UserNameKey {
        override val __id = "u1"
        override val __fragments = mapOf("User_user" to emptyMap<String, Any?>())
    }

    private val viewerEdgeQuery = object : RelayQuery<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("ViewerEdgeQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "ViewerEdgeQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "viewer",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                            NormalizationSelection.RelayResolver(
                                name = "bestFriend",
                                fragment = NormalizationSelection.InlineFragment(
                                    type = "User",
                                    selections = listOf(
                                        NormalizationSelection.ScalarField("id"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                "ViewerEdgeQuery",
                "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "viewer",
                        selections = listOf(
                            ReaderSelection.ScalarField("name"),
                            bestFriendEdge(),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String {
            val viewer = raw["viewer"] as Map<String, Any?>
            return ((viewer["bestFriend"] as? Map<String, Any?>)
                ?.get("name") as? String) ?: "none:${viewer["name"]}"
        }
    }

    @Test
    fun fragmentClientEdgeTransientFailureRetriesAndRecovers() = runTest {
        // Loop8 HIGH-7: first edge fetch fails after the target lands
        // via another path; the retry observes the satisfied edge and
        // renders instead of throwing permanently.
        val store = clientEdgeStore()
        var edgeCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, _ ->
                edgeCalls++
                check(params.name == "ClientEdgeQuery_User_user_bestFriend")
                store.commitUpdate { proxy ->
                    val bob = proxy.create("u2", "User")
                    bob.setValue("u2", "id")
                    bob.setValue("Bob", "name")
                }
                throw IllegalStateException("transient network failure")
            }),
            store = store,
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val errors = mutableListOf<Throwable>()
        val headless = Headless(this) { errors.add(it) }
        var rendered: String? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                rendered = useFragment(bestFriendFragment, bestFriendRef())
            }
        }
        headless.pump()
        assertEquals("Bob", rendered)
        assertEquals(1, edgeCalls, "retry re-reads the store, no second fetch")
        assertTrue(errors.isEmpty(), "no composition throw expected, got $errors")
        headless.dispose()
    }

    @Test
    fun pluralFragmentClientEdgeTransientFailureRetriesAndRecovers() = runTest {
        val store = clientEdgeStore()
        var edgeCalls = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, variables ->
                edgeCalls++
                if (edgeCalls == 1) throw IllegalStateException("transient")
                GraphQLResponse(
                    data = mapOf(
                        "node" to mapOf(
                            "__typename" to "User",
                            "id" to variables["id"],
                            "name" to "Bob",
                        ),
                    ),
                )
            }),
            store = store,
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val errors = mutableListOf<Throwable>()
        val headless = Headless(this) { errors.add(it) }
        var rendered: List<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                rendered = usePluralFragment(
                    bestFriendFragment, listOf(bestFriendRef()),
                )
            }
        }
        headless.pump()
        assertEquals(listOf("Bob"), rendered)
        assertEquals(2, edgeCalls, "one failure + one successful retry")
        assertTrue(errors.isEmpty(), "no composition throw expected, got $errors")
        headless.dispose()
    }

    @Test
    fun lazyLoadClientEdgeOnlyMissingFetchesEdgeNotWholeQuery() = runTest {
        val store = clientEdgeStore()
        val calls = mutableListOf<String>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, variables ->
                calls.add(params.name)
                if (params.name == "ClientEdgeQuery_User_user_bestFriend") {
                    GraphQLResponse(
                        data = mapOf(
                            "node" to mapOf(
                                "__typename" to "User",
                                "id" to variables["id"],
                                "name" to "Bob",
                            ),
                        ),
                    )
                } else {
                    GraphQLResponse(
                        data = mapOf(
                            "viewer" to mapOf("id" to "u1", "name" to "Ada"),
                        ),
                    )
                }
            }),
            store = store,
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(
                    viewerEdgeQuery, emptyMap(), FetchPolicy.STORE_OR_NETWORK,
                )
            }
        }
        headless.pump()
        assertEquals(QueryResult.Success("Bob"), result)
        assertEquals(
            listOf("ClientEdgeQuery_User_user_bestFriend"), calls,
            "only the client-edge query is fetched, not the whole query",
        )
        headless.dispose()
    }

    @Test
    fun lazyLoadStoreOnlyFetchesMissingClientEdge() = runTest {
        val store = clientEdgeStore()
        val calls = mutableListOf<String>()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, variables ->
                calls.add(params.name)
                GraphQLResponse(
                    data = mapOf(
                        "node" to mapOf(
                            "__typename" to "User",
                            "id" to variables["id"],
                            "name" to "Bob",
                        ),
                    ),
                )
            }),
            store = store,
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(
                    viewerEdgeQuery, emptyMap(), FetchPolicy.STORE_ONLY,
                )
            }
        }
        headless.pump()
        assertEquals(QueryResult.Success("Bob"), result)
        assertEquals(listOf("ClientEdgeQuery_User_user_bestFriend"), calls)
        headless.dispose()
    }

    @Test
    fun deliverErrorsClearOnStoreUpdate() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(
                    data = mapOf(
                        "user" to mapOf("id" to "1", "name" to "Alice"),
                    ),
                    errors = listOf(GraphQLError("avatar failed")),
                )
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val headless = Headless(this)
        var result: QueryResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                result = useLazyLoadQuery(userQuery, mapOf("id" to "1"))
            }
        }
        headless.pump()
        val first = result as? QueryResult.Success
        assertEquals(listOf("avatar failed"), first!!.errors.map { it.message })
        env.store.commitUpdate { proxy ->
            proxy.get("1")?.setValue("Alicia", "name")
        }
        headless.pump()
        val second = result as? QueryResult.Success
        assertEquals("Alicia", second!!.data)
        assertEquals(
            emptyList(), second.errors,
            "DELIVER errors must not persist after a store update",
        )
        headless.dispose()
    }

    @Test
    fun paginationHasNextReactsToExternalPageInfoUpdate() = runTest {
        // Fragment does not select pageInfo; an external publish that
        // only flips hasNextPage must still update hasNext (loop8).
        val store = RelayStore(
            io.github.palindrom615.relay.runtime.store.RecordSource(
                mapOf(
                    "u1" to io.github.palindrom615.relay.runtime.store.Record(
                        "u1", "User",
                        mutableMapOf(
                            "__User_posts_connection" to
                                io.github.palindrom615.relay.runtime.store.RecordValue
                                    .LinkedRecordRef("conn1"),
                        ),
                    ),
                    "conn1" to io.github.palindrom615.relay.runtime.store.Record(
                        "conn1", "PostConnection",
                        mutableMapOf(
                            "edges" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .LinkedRecordListRef(listOf("e1")),
                            "pageInfo" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .LinkedRecordRef("pi1"),
                        ),
                    ),
                    "e1" to io.github.palindrom615.relay.runtime.store.Record(
                        "e1", "PostEdge",
                        mutableMapOf(
                            "cursor" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .ScalarValue("c1"),
                            "node" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .LinkedRecordRef("p1"),
                        ),
                    ),
                    "p1" to io.github.palindrom615.relay.runtime.store.Record(
                        "p1", "Post",
                        mutableMapOf(
                            "title" to io.github.palindrom615.relay.runtime.store.RecordValue
                                .ScalarValue("T1"),
                        ),
                    ),
                    "pi1" to io.github.palindrom615.relay.runtime.store.Record(
                        "pi1", "PageInfo",
                        mutableMapOf(
                            "hasNextPage" to io.github.palindrom615.relay.runtime.store
                                .RecordValue.ScalarValue(true),
                            "hasPreviousPage" to io.github.palindrom615.relay.runtime.store
                                .RecordValue.ScalarValue(false),
                            "startCursor" to io.github.palindrom615.relay.runtime.store
                                .RecordValue.ScalarValue("c1"),
                            "endCursor" to io.github.palindrom615.relay.runtime.store
                                .RecordValue.ScalarValue("c1"),
                        ),
                    ),
                ),
            ),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse() }),
            store = store,
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val paginationFragment =
            object : RelayPaginationFragment<UserPostsKey, List<String>> {
                override val refetchQuery = userQuery
                override val paginationMetadata = PaginationMetadata(
                    connectionKey = "User_posts",
                    connectionPath = listOf("posts"),
                )
                override val fragment = ReaderFragment(
                    "User_posts",
                    "User",
                    selections = listOf(
                        ReaderSelection.LinkedField(
                            name = "__User_posts_connection",
                            selections = listOf(
                                ReaderSelection.LinkedField(
                                    name = "edges",
                                    plural = true,
                                    selections = listOf(
                                        ReaderSelection.LinkedField(
                                            name = "node",
                                            selections = listOf(
                                                ReaderSelection.ScalarField("title"),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )

                @Suppress("UNCHECKED_CAST")
                override fun parseData(raw: Map<String, Any?>): List<String> {
                    val connection =
                        raw["__User_posts_connection"] as Map<String, Any?>
                    val edges = connection["edges"] as List<Map<String, Any?>>
                    return edges.map {
                        (it["node"] as Map<String, Any?>)["title"] as String
                    }
                }
            }
        val ref = object : UserPostsKey {
            override val __id = "u1"
            override val __fragments =
                mapOf("User_posts" to emptyMap<String, Any?>())
        }
        val uncaught = mutableListOf<Throwable>()
        val headless = Headless(this) { uncaught.add(it) }
        var result: PaginationResult<List<String>>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                result = usePaginationFragment(paginationFragment, ref)
            }
        }
        headless.pump()
        assertEquals(listOf("T1"), result!!.data)
        assertTrue(result!!.hasNext)
        // Loop8: an onComplete that throws must not be called back
        // with its own exception as the operation error.
        var onCompleteCalls = 0
        result!!.loadNextWithCallback(1) {
            onCompleteCalls++
            throw IllegalStateException("onComplete boom")
        }
        headless.pump()
        assertEquals(1, onCompleteCalls)
        assertTrue(
            uncaught.any { it.message == "onComplete boom" },
            "onComplete exception should surface uncaught, got $uncaught",
        )
        store.commitUpdate { proxy ->
            proxy.get("pi1")?.setValue(false, "hasNextPage")
        }
        headless.pump()
        assertFalse(
            result!!.hasNext,
            "hasNext must react to an external pageInfo-only update",
        )
        headless.dispose()
    }

    @Test
    fun queryLoaderEnvironmentSwapDisposesOldPreloadAndStaleLambdaNoOps() = runTest {
        val f1 = Fixture()
        val f2 = Fixture()
        var env by mutableStateOf<RelayEnvironment>(f1.env)
        val headless = Headless(this)
        var loader: QueryLoader<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                loader = useQueryLoader(userQuery)
            }
        }
        loader!!.load(mapOf("id" to "1"))
        headless.pump()
        val oldPreload = loader!!.queryRef!!
        assertFalse(oldPreload.isDisposed)
        env = f2.env
        headless.pump()
        assertTrue(oldPreload.isDisposed, "old environment preload disposed on swap")
        assertNull(loader!!.queryRef, "loader resets on environment swap")
        loader!!.load(mapOf("id" to "2"))
        headless.pump()
        assertEquals(1, f2.networkCalls)
        val staleLoader = loader!!
        headless.dispose()
        val retainedBefore =
            f2.env.store.retainedOperationsSnapshot().size
        staleLoader.load(mapOf("id" to "1"))
        headless.pump()
        assertEquals(
            retainedBefore, f2.env.store.retainedOperationsSnapshot().size,
            "stale load lambda after unmount must not retain a preload",
        )
        assertEquals(1, f2.networkCalls)
    }

    @Test
    fun entryPointLoaderEnvironmentSwapDisposesOldPreload() = runTest {
        val query = object : RelayQuery<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("EntrySwapQuery", OperationKind.QUERY),
                operation = NormalizationOperation(
                    "EntrySwapQuery",
                    selections = listOf(NormalizationSelection.ScalarField("title")),
                ),
                fragment = ReaderFragment(
                    "EntrySwapQuery", "Query",
                    selections = listOf(ReaderSelection.ScalarField("title")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String =
                raw["title"] as String
        }
        val entryPoint =
            io.github.palindrom615.relay.runtime.environment.RelayEntryPoint<String> { env, scope, _ ->
                io.github.palindrom615.relay.runtime.environment.EntryPointPreloadProps(
                    queries = mapOf("entry" to loadQuery(env, scope, query)),
                )
            }
        fun makeEnv() = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("title" to "Hello"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val env1 = makeEnv()
        val env2 = makeEnv()
        var env by mutableStateOf(env1)
        val headless = Headless(this)
        var loader: EntryPointLoader<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                loader = useEntryPointLoader(entryPoint)
            }
        }
        loader!!.loadEntryPoint("home")
        headless.pump()
        val oldPreloaded = loader!!.preloadedEntryPoint!!
        env = env2
        headless.pump()
        assertTrue(oldPreloaded.isDisposed, "old preload disposed on env swap")
        assertNull(loader!!.preloadedEntryPoint)
        val staleLoader = loader!!
        headless.dispose()
        staleLoader.loadEntryPoint("again")
        headless.pump()
        assertTrue(
            env2.store.retainedOperationsSnapshot().isEmpty(),
            "stale load lambda after unmount must not retain a preload",
        )
    }

    @Test
    fun subscriptionOnNextExceptionIsNotRoutedToOnError() = runTest {
        val shared = MutableSharedFlow<GraphQLResponse>(extraBufferCapacity = 4)
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ -> shared },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val uncaught = mutableListOf<Throwable>()
        val headless = Headless(this) { uncaught.add(it) }
        val onErrorCalls = mutableListOf<Throwable>()
        var completedCalls = 0
        headless.setContent {
            RelayEnvironmentProvider(env) {
                useSubscription(
                    textSubscription(),
                    onNext = { throw IllegalStateException("onNext boom") },
                    onError = { onErrorCalls.add(it) },
                    onCompleted = { completedCalls++ },
                )
            }
        }
        shared.tryEmit(GraphQLResponse(data = mapOf("text" to "one")))
        headless.pump()
        assertTrue(
            onErrorCalls.isEmpty(),
            "onNext exception must not pollute onError, got $onErrorCalls",
        )
        assertEquals(0, completedCalls)
        assertTrue(
            uncaught.any { it.message == "onNext boom" },
            "onNext exception should surface uncaught, got $uncaught",
        )
        headless.dispose()
    }

    @Test
    fun mutationOnCompletedExceptionIsNotRoutedToOnError() = runTest {
        val mutation = object : RelayMutation<String> {
            override val request = ConcreteRequest(
                params = RequestParameters("RenameMutation", OperationKind.MUTATION),
                operation = NormalizationOperation(
                    "RenameMutation",
                    selections = listOf(
                        NormalizationSelection.ScalarField("renamed"),
                    ),
                ),
                fragment = ReaderFragment(
                    "RenameMutation",
                    "Mutation",
                    selections = listOf(ReaderSelection.ScalarField("renamed")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String =
                raw["renamed"] as String
        }
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ ->
                GraphQLResponse(data = mapOf("renamed" to "done"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val uncaught = mutableListOf<Throwable>()
        val headless = Headless(this) { uncaught.add(it) }
        var mutationResult: MutationResult<String>? = null
        headless.setContent {
            RelayEnvironmentProvider(env) {
                mutationResult = useMutationState(mutation)
            }
        }
        val onErrorCalls = mutableListOf<Throwable>()
        var withErrorsCalls = 0
        mutationResult!!.commit(
            MutationConfig(
                onCompleted = { throw IllegalStateException("onCompleted boom") },
                onError = { onErrorCalls.add(it) },
                onCompletedWithErrors = { _, _ -> withErrorsCalls++ },
            ),
        )
        headless.pump()
        assertEquals(1, withErrorsCalls, "onCompletedWithErrors still runs")
        assertTrue(
            onErrorCalls.isEmpty(),
            "onCompleted exception must not pollute onError, got $onErrorCalls",
        )
        assertFalse(mutationResult!!.isInFlight)
        assertTrue(
            uncaught.any { it.message == "onCompleted boom" },
            "onCompleted exception should surface uncaught, got $uncaught",
        )
        headless.dispose()
    }
}
