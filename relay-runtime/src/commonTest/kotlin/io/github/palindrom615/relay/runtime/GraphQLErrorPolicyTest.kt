package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.relayEnvironment
import io.github.palindrom615.relay.runtime.environment.requestSubscriptionDisposable
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.commitMutation
import io.github.palindrom615.relay.runtime.environment.commitMutationDisposable
import io.github.palindrom615.relay.runtime.network.GraphQLErrorPolicy
import io.github.palindrom615.relay.runtime.environment.fetchQuery
import io.github.palindrom615.relay.runtime.environment.requestSubscription
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * GraphQL `errors` policy (parity item 01; default flipped to
 * [GraphQLErrorPolicy.DELIVER] in loop6 L6-10): partial-data errors are
 * delivered by default and thrown only under opt-in
 * [GraphQLErrorPolicy.THROW] (pinned explicitly in the throw tests
 * below, assertions unchanged); errors without data always throw.
 * Partial data is published before either outcome.
 */
class GraphQLErrorPolicyTest {

    private fun scalarRequest(name: String, kind: OperationKind, field: String) = ConcreteRequest(
        params = RequestParameters(name = name, operationKind = kind),
        operation = NormalizationOperation(
            name = name,
            selections = listOf(NormalizationSelection.ScalarField(field)),
        ),
        fragment = ReaderFragment(
            name = name,
            type = "Query",
            selections = listOf(ReaderSelection.ScalarField(field)),
        ),
    )

    /** Mutation/subscription payloads normalize under a fresh client:local root. */
    private fun localRootSnapshot(env: RelayEnvironment, request: ConcreteRequest) =
        env.store.getRecordSourceSnapshot().getRecordIDs()
            .filter { it.matches(Regex("""client:local:\d+""")) }
            .maxByOrNull { it.removePrefix("client:local:").toInt() }
            ?.let { env.store.lookup(SingularReaderSelector(it, request.fragment)) }

    private val greetingQuery = object : RelayQuery<String?> {
        override val request = scalarRequest("GreetingQuery", OperationKind.QUERY, "greeting")
        override fun parseData(raw: Map<String, Any?>): String? = raw["greeting"] as? String
    }

    @Test
    fun queryPartialDataWithErrorsPublishesThenThrows() = runTest {
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf("greeting" to "partial"),
                        errors = listOf(GraphQLError("email failed", path = listOf("viewer", "email"))),
                    )
                },
            ),
            // Opt-in THROW (default is DELIVER since loop6 L6-10).
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        )
        val ex = assertFailsWith<GraphQLResponseException> {
            env.execute(greetingQuery.request)
        }
        assertEquals(listOf("email failed"), ex.errors.map { it.message })
        assertEquals(listOf("viewer", "email"), ex.errors.single().path)
        assertEquals(mapOf("greeting" to "partial"), ex.data)
        // Partial data was published before the throw.
        val snapshot = env.store.lookup(OperationDescriptor(greetingQuery.request).root)
        assertEquals("partial", snapshot.data?.get("greeting"))
    }

    @Test
    fun queryErrorsWithoutDataThrowsInsteadOfEmptyData() = runTest {
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(errors = listOf(GraphQLError("boom")))
                },
            ),
        )
        val ex = assertFailsWith<GraphQLResponseException> {
            fetchQuery(env, greetingQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        }
        assertEquals("boom", ex.errors.single().message)
        assertEquals(null, ex.data)
    }

    @Test
    fun emptyErrorsListIsSuccess() = runTest {
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(data = mapOf("greeting" to "hi"), errors = emptyList())
                },
            ),
        )
        assertEquals("hi", fetchQuery(env, greetingQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY))
    }

    @Test
    fun mutationErrorsWithoutDataThrowsAndRollsBackOptimistic() = runTest {
        val mutation = object : RelayMutation<String?> {
            override val request = scalarRequest("RenameMutation", OperationKind.MUTATION, "renamed")
            override fun parseData(raw: Map<String, Any?>): String? = raw["renamed"] as? String
        }
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(errors = listOf(GraphQLError("not allowed")))
                },
            ),
        )
        var updaterData: String? = "unset"
        val ex = assertFailsWith<GraphQLResponseException> {
            commitMutation(
                env,
                mutation,
                optimisticResponse = mapOf("renamed" to "optimistic"),
                updater = { _, data -> updaterData = data },
            )
        }
        assertEquals("not allowed", ex.errors.single().message)
        // Updater ran (with null data) before the throw, optimistic value is gone.
        assertEquals(null, updaterData)
        val snapshot = env.store.lookup(OperationDescriptor(mutation.request).root)
        assertEquals(null, snapshot.data?.get("renamed"))
    }

    @Test
    fun mutationPartialDataWithErrorsPublishesThenThrows() = runTest {
        val mutation = object : RelayMutation<String?> {
            override val request = scalarRequest("RenameMutation", OperationKind.MUTATION, "renamed")
            override fun parseData(raw: Map<String, Any?>): String? = raw["renamed"] as? String
        }
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf("renamed" to "Bob"),
                        errors = listOf(GraphQLError("audit log failed")),
                    )
                },
            ),
            // Opt-in THROW (default is DELIVER since loop6 L6-10).
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        )
        var updaterData: String? = null
        assertFailsWith<GraphQLResponseException> {
            commitMutation(env, mutation, updater = { _, data -> updaterData = data })
        }
        assertEquals("Bob", updaterData)
        val snapshot = localRootSnapshot(env, mutation.request)
        assertEquals("Bob", snapshot?.data?.get("renamed"))
    }

    @Test
    fun subscriptionEmitsPartialDataThenTerminatesWithErrors() = runTest {
        val subscription = object : RelaySubscription<String?> {
            override val request = scalarRequest("TickSubscription", OperationKind.SUBSCRIPTION, "tick")
            override fun parseData(raw: Map<String, Any?>): String? = raw["tick"] as? String
        }
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flowOf(
                        GraphQLResponse(data = mapOf("tick" to "one")),
                        GraphQLResponse(
                            data = mapOf("tick" to "two"),
                            errors = listOf(GraphQLError("stream broke")),
                        ),
                        GraphQLResponse(data = mapOf("tick" to "three")),
                    )
                },
            ),
            // Opt-in THROW (default is DELIVER since loop6 L6-10).
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        )
        val received = mutableListOf<String?>()
        val ex = assertFailsWith<GraphQLResponseException> {
            requestSubscription(env, subscription).collect { received.add(it) }
        }
        assertEquals<List<String?>>(listOf("one", "two"), received)
        assertEquals("stream broke", ex.errors.single().message)
        val snapshot = localRootSnapshot(env, subscription.request)
        assertEquals("two", snapshot?.data?.get("tick"))
    }

    @Test
    fun subscriptionErrorsWithoutDataAreNotSilentlyDropped() = runTest {
        val subscription = object : RelaySubscription<String?> {
            override val request = scalarRequest("TickSubscription", OperationKind.SUBSCRIPTION, "tick")
            override fun parseData(raw: Map<String, Any?>): String? = raw["tick"] as? String
        }
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ ->
                    flowOf(GraphQLResponse(errors = listOf(GraphQLError("unauthorized"))))
                },
            ),
        )
        val received = mutableListOf<String?>()
        assertFailsWith<GraphQLResponseException> {
            requestSubscription(env, subscription).collect { received.add(it) }
        }
        assertTrue(received.isEmpty())
    }

    @Test
    fun incrementalChunkErrorsSurfaceAfterApplyingChunk() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters("UserDeferQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserDeferQuery",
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
            fragment = ReaderFragment("UserDeferQuery", "Query"),
        )
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                streamFetchFn = { _, _ ->
                    flowOf(
                        GraphQLResponse(
                            data = mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
                            hasNext = true,
                        ),
                        GraphQLResponse(
                            incremental = listOf(
                                IncrementalPayload(
                                    label = "UserBio_defer",
                                    path = listOf("user"),
                                    data = mapOf("bio" to "Deferred bio!"),
                                    errors = listOf(GraphQLError("bio service down", path = listOf("user", "bio"))),
                                ),
                            ),
                            hasNext = false,
                        ),
                    )
                },
            ),
            // Opt-in THROW (default is DELIVER since loop6 L6-10).
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW,
        )
        val chunks = mutableListOf<GraphQLResponse>()
        val ex = assertFailsWith<GraphQLResponseException> {
            env.executeIncremental(request).collect { chunks.add(it) }
        }
        assertEquals(2, chunks.size)
        assertEquals(listOf("bio service down"), ex.errors.map { it.message })
        // The deferred chunk was applied before the error surfaced.
        val bioFrag = ReaderFragment(
            "BioFrag",
            "User",
            selections = listOf(ReaderSelection.ScalarField("bio")),
        )
        val snapshot = env.store.lookup(
            io.github.palindrom615.relay.runtime.store.SingularReaderSelector("u1", bioFrag),
        )
        assertEquals("Deferred bio!", snapshot.data?.get("bio"))
    }

    @Test
    fun codecDecodesTopLevelAndIncrementalErrors() {
        val decoded = GraphQLJsonCodec.decodeResponse(
            """
            {
              "data": { "viewer": { "id": "1" } },
              "errors": [{ "message": "Partial failure", "path": ["viewer", "email"] }],
              "incremental": [
                {
                  "label": "Bio_defer",
                  "path": ["viewer"],
                  "data": { "bio": null },
                  "errors": [{ "message": "bio failed", "path": ["viewer", "bio"] }]
                }
              ],
              "hasNext": false
            }
            """.trimIndent(),
        )
        assertEquals("Partial failure", decoded.errors?.single()?.message)
        assertEquals("bio failed", decoded.incremental?.single()?.errors?.single()?.message)
        assertEquals(listOf("viewer", "bio"), decoded.incremental?.single()?.errors?.single()?.path)
    }

    @Test
    fun mutationOnCompletedWithErrorsUnderDeliverAndThrow() = runTest {
        // Loop5 L5-8: onCompleted(data, errors) surface; old onCompleted
        // keeps firing; THROW still routes errors to onError only.
        val mutation = object : RelayMutation<String?> {
            override val request = scalarRequest("RenameMutation", OperationKind.MUTATION, "renamed")
            override fun parseData(raw: Map<String, Any?>): String? = raw["renamed"] as? String
        }
        fun envWith(policy: GraphQLErrorPolicy) = RelayEnvironment(
            Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf("renamed" to "partial"),
                        errors = listOf(GraphQLError("email failed")),
                    )
                },
            ),
            graphQLErrorPolicy = policy,
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        var completed: String? = null
        var completedWithErrors: Pair<String?, List<String>>? = null
        var errored: Throwable? = null
        commitMutationDisposable(
            envWith(GraphQLErrorPolicy.DELIVER), this, mutation,
            onCompleted = { completed = it },
            onError = { errored = it },
            onCompletedWithErrors = { data, errors ->
                completedWithErrors = data to errors.map { it.message }
            },
        )
        advanceUntilIdle()
        assertEquals("partial", completed)
        assertEquals("partial" to listOf("email failed"), completedWithErrors)
        assertEquals(null, errored)

        completed = null; completedWithErrors = null; errored = null
        commitMutationDisposable(
            envWith(GraphQLErrorPolicy.THROW), this, mutation,
            onCompleted = { completed = it },
            onError = { errored = it },
            onCompletedWithErrors = { data, errors ->
                completedWithErrors = data to errors.map { it.message }
            },
        )
        advanceUntilIdle()
        assertEquals(null, completed)
        assertEquals(null, completedWithErrors)
        assertTrue(errored is GraphQLResponseException)
    }

    @Test
    fun defaultPolicyDeliversPartialDataWithErrors() = runTest {
        // Loop6 L6-10: no graphQLErrorPolicy configured anywhere.
        val mutation = object : RelayMutation<String?> {
            override val request = scalarRequest("RenameMutation", OperationKind.MUTATION, "renamed")
            override fun parseData(raw: Map<String, Any?>): String? = raw["renamed"] as? String
        }
        val subscription = object : RelaySubscription<String?> {
            override val request = scalarRequest("TickSubscription", OperationKind.SUBSCRIPTION, "tick")
            override fun parseData(raw: Map<String, Any?>): String? = raw["tick"] as? String
        }
        val env = RelayEnvironment(
            Network.create(
                fetchFn = { params, _ ->
                    when (params.operationKind) {
                        OperationKind.MUTATION -> GraphQLResponse(
                            data = mapOf("renamed" to "Bob"),
                            errors = listOf(GraphQLError("audit log failed")),
                        )
                        else -> GraphQLResponse(
                            data = mapOf("greeting" to "partial"),
                            errors = listOf(GraphQLError("email failed")),
                        )
                    }
                },
                subscribeFn = { _, _ ->
                    flowOf(
                        GraphQLResponse(
                            data = mapOf("tick" to "one"),
                            errors = listOf(GraphQLError("stream broke")),
                        ),
                        GraphQLResponse(data = mapOf("tick" to "two")),
                    )
                },
            ),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(GraphQLErrorPolicy.DELIVER, env.graphQLErrorPolicy)

        // Query: delivered, errors intact on the response.
        val queryResponse = env.execute(greetingQuery.request)
        assertEquals("partial", queryResponse.data?.get("greeting"))
        assertEquals(listOf("email failed"), queryResponse.errors?.map { it.message })

        // Mutation: onCompleted AND onCompletedWithErrors fire, no onError.
        var completed: String? = null
        var completedWithErrors: Pair<String?, List<String>>? = null
        var errored: Throwable? = null
        commitMutationDisposable(
            env, this, mutation,
            onCompleted = { completed = it },
            onError = { errored = it },
            onCompletedWithErrors = { data, errors ->
                completedWithErrors = data to errors.map { it.message }
            },
        )
        advanceUntilIdle()
        assertEquals("Bob", completed)
        assertEquals("Bob" to listOf("audit log failed"), completedWithErrors)
        assertEquals(null, errored)

        // Subscription: partial payload reaches onNext, flow continues
        // and completes normally.
        val received = mutableListOf<String?>()
        var subError: Throwable? = null
        var subCompleted = false
        requestSubscriptionDisposable(
            env, this, subscription,
            onNext = { received.add(it) },
            onError = { subError = it },
            onCompleted = { subCompleted = true },
        )
        advanceUntilIdle()
        assertEquals(listOf<String?>("one", "two"), received)
        assertEquals(null, subError)
        assertTrue(subCompleted)
    }

    @Test
    fun builderDefaultsToDeliverAndAcceptsThrowOptIn() {
        val network = Network.create(fetchFn = { _, _ -> GraphQLResponse() })
        val defaultEnv = relayEnvironment { network(network) }
        assertEquals(GraphQLErrorPolicy.DELIVER, defaultEnv.graphQLErrorPolicy)
        val throwEnv = relayEnvironment {
            network(network)
            graphQLErrorPolicy = GraphQLErrorPolicy.THROW
        }
        assertEquals(GraphQLErrorPolicy.THROW, throwEnv.graphQLErrorPolicy)
    }

    @Test
    fun republishingFieldWithoutErrorsClearsStoredFieldErrors() = runTest {
        val request = ConcreteRequest(
            params = RequestParameters(name = "PostAuthorQuery", operationKind = OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "PostAuthorQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "post",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("bio"),
                            NormalizationSelection.LinkedField(
                                name = "author",
                                selections = listOf(
                                    NormalizationSelection.ScalarField("id"),
                                    NormalizationSelection.ScalarField("name"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "PostAuthorQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "post",
                        selections = listOf(
                            ReaderSelection.ScalarField("id"),
                            ReaderSelection.CatchField(
                                field = ReaderSelection.ScalarField("bio"),
                                to = io.github.palindrom615.relay.runtime.query.CatchTo.RESULT,
                            ),
                            ReaderSelection.CatchField(
                                field = ReaderSelection.LinkedField(
                                    name = "author",
                                    selections = listOf(
                                        ReaderSelection.ScalarField("id"),
                                        ReaderSelection.ScalarField("name"),
                                    ),
                                ),
                                to = io.github.palindrom615.relay.runtime.query.CatchTo.RESULT,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val responses = ArrayDeque(
            listOf(
                // 1. Both author and bio error
                GraphQLResponse(
                    data = mapOf("post" to mapOf("id" to "p1", "__typename" to "Post", "bio" to null, "author" to null)),
                    errors = listOf(
                        GraphQLError("author forbidden", path = listOf("post", "author")),
                        GraphQLError("bio failed", path = listOf("post", "bio")),
                    ),
                ),
                // 2. Republish author non-null and bio clean null with NO errors
                GraphQLResponse(
                    data = mapOf(
                        "post" to mapOf(
                            "id" to "p1",
                            "__typename" to "Post",
                            "bio" to null,
                            "author" to mapOf("id" to "u1", "__typename" to "User", "name" to "Alice"),
                        ),
                    ),
                ),
            ),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> responses.removeFirst() }),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val selector = io.github.palindrom615.relay.runtime.store.SingularReaderSelector(
            io.github.palindrom615.relay.runtime.store.ROOT_ID,
            request.fragment,
        )

        env.execute(request)
        val snap1 = env.store.lookup(selector)
        val post1 = snap1.data?.get("post") as Map<*, *>
        assertTrue(post1["author"] is io.github.palindrom615.relay.runtime.query.RelayResult.Err)
        assertTrue(post1["bio"] is io.github.palindrom615.relay.runtime.query.RelayResult.Err)

        env.execute(request)
        val snap2 = env.store.lookup(selector)
        val post2 = snap2.data?.get("post") as Map<*, *>
        assertTrue(
            post2["author"] is io.github.palindrom615.relay.runtime.query.RelayResult.Ok<*>,
            "non-null republish should clear __errors, got ${post2["author"]}",
        )
        assertTrue(
            post2["bio"] is io.github.palindrom615.relay.runtime.query.RelayResult.Ok<*>,
            "clean null republish should clear __errors, got ${post2["bio"]}",
        )
        assertEquals(null, env.store.getRecordSourceSnapshot().get("p1")?.getScalar("__errors"))
    }
}
