package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Parity 09: mutation/subscription callbacks, cancellation, optimistic concurrency. */
class MutationSubscriptionTest {

    private val mutation = object : RelayMutation<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("RenameMutation", OperationKind.MUTATION),
            operation = NormalizationOperation(
                name = "RenameMutation",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "renameUser",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                            NormalizationSelection.ScalarField("count"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                "RenameMutation",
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

    private val userSelector = SingularReaderSelector(
        "u1",
        ReaderFragment(
            "User_name",
            "User",
            selections = listOf(
                ReaderSelection.ScalarField("name"),
                ReaderSelection.ScalarField("count"),
            ),
        ),
    )

    private inner class Fixture {
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val responses = mutableMapOf<String, GraphQLResponse>()
        var networkCalls = 0
        var failWith: Throwable? = null
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                networkCalls++
                failWith?.let { throw it }
                val tag = vars["tag"] as? String ?: "default"
                gates[tag]?.await()
                responses[tag] ?: GraphQLResponse(
                    data = mapOf("renameUser" to mapOf("id" to "u1", "name" to "Server", "count" to 0)),
                )
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )

        init {
            commitLocalUpdate(env) { proxy ->
                val user = proxy.create("u1", "User")
                user.setValue("Alice", "name")
                user.setValue(0, "count")
            }
        }

        fun name(): String? = env.store.lookup(userSelector).data?.get("name") as? String
        fun count(): Int? = env.store.lookup(userSelector).data?.get("count") as? Int

        fun recordNames(): MutableList<String?> {
            val names = mutableListOf<String?>()
            env.store.subscribe(env.store.lookup(userSelector)) { snap ->
                names.add(snap.data?.get("name") as? String)
            }
            return names
        }
    }

    private fun response(name: String, count: Int = 0) = GraphQLResponse(
        data = mapOf("renameUser" to mapOf("id" to "u1", "name" to name, "count" to count)),
    )

    @Test
    fun optimisticUpdaterOnlyReplacedAtomicallyWithoutRevert() = runTest {
        val f = Fixture()
        f.gates["default"] = CompletableDeferred()
        f.responses["default"] = response("Bob")
        val names = f.recordNames()
        val deferred = async {
            commitMutation(
                f.env,
                mutation,
                optimisticUpdater = { proxy -> proxy.get("u1")?.setValue("Optimistic", "name") },
            )
        }
        advanceUntilIdle()
        assertEquals("Optimistic", f.name())
        f.gates["default"]!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("Bob", deferred.await())
        assertEquals("Bob", f.name())
        assertEquals(listOf<String?>("Optimistic", "Bob"), names, "no intermediate revert to Alice")
    }

    @Test
    fun optimisticResponseThenUpdaterOrder() = runTest {
        val f = Fixture()
        f.gates["default"] = CompletableDeferred()
        f.responses["default"] = response("Bob")
        var updaterSaw: String? = null
        val deferred = async {
            commitMutation(
                f.env,
                mutation,
                optimisticResponse = mapOf(
                    "renameUser" to mapOf("id" to "u1", "name" to "OptResp", "count" to 0),
                ),
                optimisticUpdater = { proxy ->
                    updaterSaw = proxy.get("u1")?.getValue("name") as? String
                    proxy.get("u1")?.setValue("OptResp-upd", "name")
                },
            )
        }
        advanceUntilIdle()
        assertEquals("OptResp", updaterSaw)
        assertEquals("OptResp-upd", f.name())
        f.gates["default"]!!.complete(Unit)
        advanceUntilIdle()
        deferred.await()
        assertEquals("Bob", f.name())
    }

    @Test
    fun concurrentOptimisticOutOfOrderCompletion() = runTest {
        val f = Fixture()
        f.gates["a"] = CompletableDeferred()
        f.gates["b"] = CompletableDeferred()
        f.responses["a"] = response("A-server")
        f.responses["b"] = response("B-server")
        val names = f.recordNames()
        val a = async {
            commitMutation(
                f.env, mutation, variables = mapOf("tag" to "a"),
                optimisticUpdater = { it.get("u1")?.setValue("A-opt", "name") },
            )
        }
        val b = async {
            commitMutation(
                f.env, mutation, variables = mapOf("tag" to "b"),
                optimisticUpdater = { it.get("u1")?.setValue("B-opt", "name") },
            )
        }
        advanceUntilIdle()
        assertEquals("B-opt", f.name())
        // B completes first: its server value becomes base, A's layer stays visible.
        f.gates["b"]!!.complete(Unit)
        advanceUntilIdle()
        b.await()
        assertEquals("A-opt", f.name())
        f.gates["a"]!!.complete(Unit)
        advanceUntilIdle()
        a.await()
        assertEquals("A-server", f.name())
        assertFalse(names.contains("Alice"), "subscribers never saw a revert: $names")
        assertFalse(names.contains("B-server"), "B server value stayed masked by A layer: $names")
    }

    @Test
    fun nestedOptimisticIncrementsCompose() = runTest {
        val f = Fixture()
        f.gates["a"] = CompletableDeferred()
        f.gates["b"] = CompletableDeferred()
        f.responses["a"] = response("Alice", count = 1)
        f.responses["b"] = response("Alice", count = 2)
        val increment: (io.github.palindrom615.relay.runtime.store.RecordSourceProxy) -> Unit = { proxy ->
            val user = proxy.get("u1")!!
            user.setValue(((user.getValue("count") as? Int) ?: 0) + 1, "count")
        }
        val a = async {
            commitMutation(f.env, mutation, variables = mapOf("tag" to "a"), optimisticUpdater = increment)
        }
        val b = async {
            commitMutation(f.env, mutation, variables = mapOf("tag" to "b"), optimisticUpdater = increment)
        }
        advanceUntilIdle()
        assertEquals(2, f.count())
        f.gates["a"]!!.complete(Unit)
        advanceUntilIdle()
        a.await()
        assertEquals(2, f.count(), "B increment re-applies on A's server base")
        f.gates["b"]!!.complete(Unit)
        advanceUntilIdle()
        b.await()
        assertEquals(2, f.count())
    }

    @Test
    fun mutationCallbacksErrorOnceAndRollback() = runTest {
        val f = Fixture()
        f.failWith = IllegalStateException("network down")
        var completed = false
        var errors = 0
        commitMutationDisposable(
            f.env, this, mutation,
            optimisticUpdater = { it.get("u1")?.setValue("Optimistic", "name") },
            onCompleted = { completed = true },
            onError = { errors++ },
        )
        advanceUntilIdle()
        assertFalse(completed)
        assertEquals(1, errors)
        assertEquals("Alice", f.name())
    }

    @Test
    fun mutationDisposeCancelsRollsBackAndSuppressesCallbacks() = runTest {
        val f = Fixture()
        f.gates["default"] = CompletableDeferred()
        f.responses["default"] = response("Bob")
        var callbacks = 0
        val handle = commitMutationDisposable(
            f.env, this, mutation,
            optimisticUpdater = { it.get("u1")?.setValue("Optimistic", "name") },
            onCompleted = { callbacks++ },
            onError = { callbacks++ },
        )
        advanceUntilIdle()
        assertEquals("Optimistic", f.name())
        handle.dispose()
        advanceUntilIdle()
        assertEquals("Alice", f.name())
        f.gates["default"]!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("Alice", f.name(), "late server response must not publish after dispose")
        assertEquals(0, callbacks)
    }

    @Test
    fun suspendCommitMutationCancellationRollsBack() = runTest {
        val f = Fixture()
        f.gates["default"] = CompletableDeferred()
        val deferred = async {
            commitMutation(
                f.env, mutation,
                optimisticUpdater = { it.get("u1")?.setValue("Optimistic", "name") },
            )
        }
        advanceUntilIdle()
        assertEquals("Optimistic", f.name())
        deferred.cancel()
        advanceUntilIdle()
        assertEquals("Alice", f.name())
    }

    @Test
    fun throwingOptimisticUpdaterDoesNotSendOrPoisonStore() = runTest {
        val f = Fixture()
        assertFailsWith<IllegalStateException> {
            commitMutation(
                f.env, mutation,
                optimisticUpdater = { error("bad updater") },
            )
        }
        assertEquals(0, f.networkCalls)
        assertEquals("Alice", f.name(), "store remains readable")
        // A later mutation still works.
        assertEquals("Server", commitMutation(f.env, mutation))
    }

    @Test
    fun throwingServerUpdaterPublishesNothingAndRollsBack() = runTest {
        val f = Fixture()
        f.responses["default"] = response("Bob")
        assertFailsWith<IllegalStateException> {
            commitMutation(
                f.env, mutation,
                optimisticUpdater = { it.get("u1")?.setValue("Optimistic", "name") },
                updater = { _, _ -> error("bad server updater") },
            )
        }
        assertEquals("Alice", f.name())
    }

    private val subscription = object : RelaySubscription<String> {
        override val request = ConcreteRequest(
            params = RequestParameters("MessageSub", OperationKind.SUBSCRIPTION),
            operation = NormalizationOperation(
                name = "MessageSub",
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

    @Test
    fun subscriptionCallbacksDataLessPayloadAndCompletion() = runTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flow {
                        emit(GraphQLResponse(data = mapOf("text" to "hello")))
                        emit(GraphQLResponse()) // keepalive / data-less
                        emit(GraphQLResponse(data = mapOf("text" to "world")))
                    }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val received = mutableListOf<String?>()
        var completed = false
        var errors = 0
        requestSubscriptionDisposable(
            env, this, subscription,
            onNext = { received.add(it) },
            onError = { errors++ },
            onCompleted = { completed = true },
        )
        advanceUntilIdle()
        assertEquals(listOf<String?>("hello", null, "world"), received)
        assertTrue(completed)
        assertEquals(0, errors)
    }

    @Test
    fun subscriptionErrorPayloadTerminatesViaOnErrorUnderThrowPolicy() = runTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flow {
                        emit(GraphQLResponse(data = mapOf("text" to "partial")))
                        emit(
                            GraphQLResponse(
                                data = mapOf("text" to "bad"),
                                errors = listOf(GraphQLError("boom")),
                            ),
                        )
                    }
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
            // Opt-in THROW; default DELIVER delivers partial data to
            // onNext and continues (loop6 L6-10).
            graphQLErrorPolicy = io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy.THROW,
        )
        val received = mutableListOf<String?>()
        var error: Throwable? = null
        var completed = false
        requestSubscriptionDisposable(
            env, this, subscription,
            onNext = { received.add(it) },
            onError = { error = it },
            onCompleted = { completed = true },
        )
        advanceUntilIdle()
        assertEquals(listOf<String?>("partial"), received)
        assertTrue(error is GraphQLResponseException)
        assertFalse(completed)
    }

    @Test
    fun subscriptionDisposeCancelsSilently() = runTest {
        var cancelled = false
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flow {
                        try {
                            emit(GraphQLResponse(data = mapOf("text" to "hello")))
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
        val received = mutableListOf<String?>()
        var terminalCallbacks = 0
        val handle = requestSubscriptionDisposable(
            env, this, subscription,
            onNext = { received.add(it) },
            onError = { terminalCallbacks++ },
            onCompleted = { terminalCallbacks++ },
        )
        advanceUntilIdle()
        assertEquals(listOf<String?>("hello"), received)
        handle.dispose()
        advanceUntilIdle()
        assertTrue(cancelled)
        assertEquals(0, terminalCallbacks)
    }
}
