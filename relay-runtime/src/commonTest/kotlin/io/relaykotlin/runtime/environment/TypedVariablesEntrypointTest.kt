package io.relaykotlin.runtime.environment

import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NoVariables
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayMutation
import io.relaykotlin.runtime.query.RelayQuery
import io.relaykotlin.runtime.query.RelaySubscription
import io.relaykotlin.runtime.query.RelayVariables
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.store.RelayStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Loop6 L6-2/L6-9b: typed `RelayVariables<TOperation>` overloads and
 * the typed entrypoint bundle. The phantom binding itself is a
 * compile-time property (another operation's Variables does not
 * type-check against these overloads); these tests pin that the typed
 * forms deliver exactly `toVariablesMap()` to the network and that
 * typed entrypoint disposal owns its queries.
 */
class TypedVariablesEntrypointTest {

    private object UserQuery : RelayQuery<String> {
        data class Variables(val id: String) : RelayVariables<UserQuery> {
            override fun toVariablesMap(): Map<String, Any?> = mapOf("id" to id)
        }

        override val request = ConcreteRequest(
            params = RequestParameters("UserQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                "UserQuery",
                selections = listOf(NormalizationSelection.ScalarField("name")),
            ),
            fragment = ReaderFragment(
                "UserQuery", "Query",
                selections = listOf(
                    io.relaykotlin.runtime.query.ReaderSelection.ScalarField("name"),
                ),
            ),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["name"] as String
    }

    private object RenameMutation : RelayMutation<String> {
        data class Variables(val id: String, val name: String) :
            RelayVariables<RenameMutation> {
            override fun toVariablesMap(): Map<String, Any?> =
                mapOf("id" to id, "name" to name)
        }

        override val request = ConcreteRequest(
            params = RequestParameters("RenameMutation", OperationKind.MUTATION),
            operation = NormalizationOperation(
                "RenameMutation",
                selections = listOf(NormalizationSelection.ScalarField("renamed")),
            ),
            fragment = ReaderFragment("RenameMutation", "Mutation"),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["renamed"] as String
    }

    private object BannerSubscription : RelaySubscription<String> {
        data class Variables(val channel: String) : RelayVariables<BannerSubscription> {
            override fun toVariablesMap(): Map<String, Any?> = mapOf("channel" to channel)
        }

        override val request = ConcreteRequest(
            params = RequestParameters("BannerSubscription", OperationKind.SUBSCRIPTION),
            operation = NormalizationOperation(
                "BannerSubscription",
                selections = listOf(NormalizationSelection.ScalarField("banner")),
            ),
            fragment = ReaderFragment("BannerSubscription", "Subscription"),
        )
        override fun parseData(raw: Map<String, Any?>): String = raw["banner"] as String
    }

    @Test
    fun typedFetchLoadMutationSubscriptionDeliverVariablesMap() = runTest {
        val seen = mutableListOf<Pair<String, Map<String, Any?>>>()
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { params, vars ->
                    seen.add(params.name to vars)
                    when (params.name) {
                        "RenameMutation" -> GraphQLResponse(data = mapOf("renamed" to vars["name"]))
                        else -> GraphQLResponse(data = mapOf("name" to "user-${vars["id"]}"))
                    }
                },
                subscribeFn = { params, vars ->
                    seen.add(params.name to vars)
                    flowOf(GraphQLResponse(data = mapOf("banner" to "hi-${vars["channel"]}")))
                },
            ),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )

        assertEquals(
            "user-7",
            fetchQuery(env, UserQuery, UserQuery.Variables(id = "7")),
        )
        // NETWORK_ONLY: the root scalar is already available from the
        // id=7 fetch, so STORE_OR_NETWORK would (correctly) not refetch.
        val preloaded = loadQuery(
            env, backgroundScope, UserQuery, UserQuery.Variables(id = "8"),
            FetchPolicy.NETWORK_ONLY,
        )
        preloaded.awaitFetch()
        assertEquals(mapOf("id" to "8"), preloaded.variables)
        preloaded.dispose()

        assertEquals(
            "Ada",
            commitMutation(
                env, RenameMutation,
                RenameMutation.Variables(id = "7", name = "Ada"),
            ),
        )
        assertEquals(
            "hi-news",
            requestSubscription(
                env, BannerSubscription,
                BannerSubscription.Variables(channel = "news"),
            ).first(),
        )
        // NoVariables is accepted by every typed overload (empty map).
        assertEquals(emptyMap(), NoVariables.toMap())
        assertEquals(
            listOf(
                "UserQuery" to mapOf<String, Any?>("id" to "7"),
                "UserQuery" to mapOf<String, Any?>("id" to "8"),
                "RenameMutation" to mapOf<String, Any?>("id" to "7", "name" to "Ada"),
                "BannerSubscription" to mapOf<String, Any?>("channel" to "news"),
            ),
            seen,
        )
    }

    private data class ProfileProps(val userId: String)
    private data class ProfileQueries(val user: PreloadedQuery<String>)
    private data class ProfileExtra(val title: String)

    @Test
    fun typedEntrypointPreloadsTypedQueriesAndDisposeOwnsThem() = runTest {
        var fetches = 0
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                fetches++
                GraphQLResponse(data = mapOf("name" to "user-${vars["id"]}"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        val entryPoint = TypedRelayEntryPoint<ProfileProps, ProfileQueries, ProfileExtra> {
            environment, scope, props ->
            val user = loadQuery(
                environment, scope, UserQuery, UserQuery.Variables(id = props.userId),
            )
            TypedEntryPointPreloadProps(
                queries = ProfileQueries(user = user),
                extraProps = ProfileExtra(title = "Profile ${props.userId}"),
                disposables = listOf(user),
            )
        }

        val preloaded = preloadTypedEntryPoint(
            env, backgroundScope, entryPoint, ProfileProps(userId = "42"),
        )
        // Typed access: no string keys, no unchecked casts.
        assertEquals("Profile 42", preloaded.extraProps.title)
        assertEquals("42", preloaded.props.userId)
        preloaded.queries.user.awaitFetch()
        runCurrent()
        assertEquals(1, fetches)

        preloaded.dispose()
        assertTrue(preloaded.isDisposed)
        assertTrue(preloaded.queries.user.isDisposed, "dispose owns bundle queries")
        preloaded.dispose() // idempotent
    }
}
