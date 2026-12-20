package io.relaykotlin.runtime

import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.environment.commitMutation
import io.relaykotlin.runtime.environment.commitMutationDisposable
import io.relaykotlin.runtime.network.GraphQLErrorPolicy
import io.relaykotlin.runtime.environment.fetchQuery
import io.relaykotlin.runtime.environment.requestSubscription
import io.relaykotlin.runtime.network.GraphQLError
import io.relaykotlin.runtime.network.GraphQLJsonCodec
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.GraphQLResponseException
import io.relaykotlin.runtime.network.IncrementalPayload
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.ReaderSelection
import io.relaykotlin.runtime.query.RelayMutation
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.store.OperationDescriptor
import io.relaykotlin.runtime.store.SingularReaderSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Parity item 01: GraphQL `errors` are surfaced as [GraphQLResponseException]
 * on every execution path, after any partial data has been published.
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
            io.relaykotlin.runtime.store.SingularReaderSelector("u1", bioFrag),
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
}
