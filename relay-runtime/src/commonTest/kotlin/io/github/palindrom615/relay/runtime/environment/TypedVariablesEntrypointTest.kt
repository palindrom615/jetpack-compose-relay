package io.github.palindrom615.relay.runtime.environment

import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NoVariables
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
                    io.github.palindrom615.relay.runtime.query.ReaderSelection.ScalarField("name"),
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

    private data class TwoQueries(
        val user: PreloadedQuery<String>,
        val other: PreloadedQuery<String>,
    )

    @Test
    fun scopedEntrypointTracksBundleQueriesWithoutExplicitDisposables() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                GraphQLResponse(data = mapOf("name" to "user-${vars["id"]}"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        var trackedDisposals = 0
        val entryPoint = typedRelayEntryPoint<ProfileProps, TwoQueries, ProfileExtra> { props ->
            // No disposables list: scope-started queries (typed and Map
            // variables) plus track()ed handles are owned automatically.
            val user = loadQuery(UserQuery, UserQuery.Variables(id = props.userId))
            val other = loadQuery(UserQuery, mapOf("id" to "other-${props.userId}"))
            track(
                io.github.palindrom615.relay.runtime.store.Disposable { trackedDisposals++ },
            )
            TypedEntryPointPreloadProps(
                queries = TwoQueries(user = user, other = other),
                extraProps = ProfileExtra(title = "Profile ${props.userId}"),
            )
        }

        val preloaded = preloadTypedEntryPoint(
            env, backgroundScope, entryPoint, ProfileProps(userId = "42"),
        )
        preloaded.queries.user.awaitFetch()
        preloaded.queries.other.awaitFetch()
        runCurrent()

        preloaded.dispose()
        assertTrue(preloaded.queries.user.isDisposed, "scope-tracked typed query disposed")
        assertTrue(preloaded.queries.other.isDisposed, "scope-tracked Map query disposed")
        assertEquals(1, trackedDisposals)
        preloaded.dispose() // idempotent, no double disposal
        assertEquals(1, trackedDisposals)
    }

    @Test
    fun scopedEntrypointFailureDisposesTrackedQueries() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                GraphQLResponse(data = mapOf("name" to "user-${vars["id"]}"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        var started: PreloadedQuery<String>? = null
        val entryPoint = typedRelayEntryPoint<ProfileProps, TwoQueries, ProfileExtra> { props ->
            started = loadQuery(UserQuery, UserQuery.Variables(id = props.userId))
            error("preload boom")
        }

        assertFailsWith<IllegalStateException> {
            preloadTypedEntryPoint(env, backgroundScope, entryPoint, ProfileProps(userId = "7"))
        }
        assertTrue(started!!.isDisposed, "failed preload disposes tracked queries")
    }

    @Test
    fun scopedSingleQueryBundleDisposesOnce() = runTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, vars ->
                GraphQLResponse(data = mapOf("name" to "user-${vars["id"]}"))
            }),
            store = RelayStore(),
            normalizationDispatcher = Dispatchers.Unconfined,
        )
        // queries is the PreloadedQuery itself: both scope-tracked and
        // Disposable-as-bundle — identity dedup disposes it once.
        val entryPoint =
            typedRelayEntryPoint<ProfileProps, PreloadedQuery<String>, ProfileExtra> { props ->
                TypedEntryPointPreloadProps(
                    queries = loadQuery(UserQuery, UserQuery.Variables(id = props.userId)),
                    extraProps = ProfileExtra(title = "Profile"),
                )
            }
        val preloaded = preloadTypedEntryPoint(
            env, backgroundScope, entryPoint, ProfileProps(userId = "9"),
        )
        preloaded.queries.awaitFetch()
        preloaded.dispose()
        assertTrue(preloaded.queries.isDisposed)
    }
}
