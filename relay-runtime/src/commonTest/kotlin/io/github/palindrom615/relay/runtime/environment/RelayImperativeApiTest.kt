package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.network.GraphQLResponse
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
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RelayImperativeApiTest {

    private val userQuery = object : RelayQuery<String> {
        override val request = ConcreteRequest(
            params = RequestParameters(name = "UserQuery", operationKind = OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            NormalizationSelection.ScalarField(name = "id"),
                            NormalizationSelection.ScalarField(name = "name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment(
                name = "UserQuery",
                type = "Query",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "user",
                        selections = listOf(
                            ReaderSelection.ScalarField(name = "id"),
                            ReaderSelection.ScalarField(name = "name"),
                        ),
                    ),
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        override fun parseData(raw: Map<String, Any?>): String {
            val user = raw["user"] as Map<String, Any?>
            return user["name"] as String
        }
    }

    @Test
    fun fetchQueryRespectsFetchPolicyAndReturnsParsedData() = runTest {
        var networkCalls = 0
        val network = Network.create(
            fetchFn = { _, _ ->
                networkCalls++
                GraphQLResponse(data = mapOf("user" to mapOf("id" to "1", "name" to "Alice")))
            },
        )
        val env = RelayEnvironment(network = network, store = RelayStore())

        // STORE_ONLY before fetch throws
        assertFailsWith<IllegalStateException> {
            fetchQuery(env, userQuery, fetchPolicy = FetchPolicy.STORE_ONLY)
        }

        // NETWORK_ONLY fetches and populates store
        val name1 = fetchQuery(env, userQuery, fetchPolicy = FetchPolicy.NETWORK_ONLY)
        assertEquals("Alice", name1)
        assertEquals(1, networkCalls)

        // STORE_OR_NETWORK hits cache without network call
        val name2 = fetchQuery(env, userQuery, fetchPolicy = FetchPolicy.STORE_OR_NETWORK)
        assertEquals("Alice", name2)
        assertEquals(1, networkCalls)
    }

    @Test
    fun commitLocalUpdateMutatesStoreDirectly() {
        val source = RecordSource()
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse() }),
            store = RelayStore(source),
        )
        commitLocalUpdate(env) { proxy ->
            val rec = proxy.create("local:1", "LocalConfig")
            rec.setValue("dark", "theme")
        }
        assertEquals(
            RecordValue.ScalarValue("dark"),
            env.store.getRecordSourceSnapshot().get("local:1")?.fields?.get("theme"),
        )
        assertEquals(null, source.get("local:1"), "initialSource passed to RelayStore must stay isolated")
    }

    @Test
    fun commitMutationExecutesAndInvokesTypedUpdater() = runTest {
        val mutation = object : RelayMutation<String> {
            override val request = ConcreteRequest(
                params = RequestParameters(name = "RenameMutation", operationKind = OperationKind.MUTATION),
                operation = NormalizationOperation(
                    name = "RenameMutation",
                    selections = listOf(NormalizationSelection.ScalarField(name = "renamed")),
                ),
                fragment = ReaderFragment(
                    name = "RenameMutation",
                    type = "Mutation",
                    selections = listOf(ReaderSelection.ScalarField(name = "renamed")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["renamed"] as String
        }
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse(data = mapOf("renamed" to "Bob")) }),
            store = RelayStore(),
        )
        var updaterReceived: String? = null
        val result = commitMutation(
            environment = env,
            mutation = mutation,
            updater = { _, data -> updaterReceived = data },
        )
        assertEquals("Bob", result)
        assertEquals("Bob", updaterReceived)
    }

    @Test
    fun requestSubscriptionEmitsParsedEvents() = runTest {
        val subscription = object : RelaySubscription<String> {
            override val request = ConcreteRequest(
                params = RequestParameters(name = "MessageSub", operationKind = OperationKind.SUBSCRIPTION),
                operation = NormalizationOperation(
                    name = "MessageSub",
                    selections = listOf(NormalizationSelection.ScalarField(name = "text")),
                ),
                fragment = ReaderFragment(
                    name = "MessageSub",
                    type = "Subscription",
                    selections = listOf(ReaderSelection.ScalarField(name = "text")),
                ),
            )
            override fun parseData(raw: Map<String, Any?>): String = raw["text"] as String
        }
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ -> GraphQLResponse() },
                subscribeFn = { _, _ -> flowOf(GraphQLResponse(data = mapOf("text" to "hello"))) },
            ),
            store = RelayStore(),
        )
        val firstEvent = requestSubscription(env, subscription).first()
        assertEquals("hello", firstEvent)
    }
}
