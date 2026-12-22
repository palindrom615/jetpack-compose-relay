package io.github.palindrom615.relay.sample

import io.github.palindrom615.relay.runtime.environment.FetchPolicy
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.environment.commitLocalUpdate
import io.github.palindrom615.relay.runtime.environment.commitMutation
import io.github.palindrom615.relay.runtime.environment.fetchQuery
import io.github.palindrom615.relay.runtime.environment.loadQuery
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationArgumentDefinition
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.PaginationMetadata
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayPaginationFragment
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf

/**
 * Non-Compose sample pieces (parity item 21): a fake-network environment,
 * a `@connection` pagination fragment + refetch query, and an imperative
 * demo (fetchQuery / preloaded loadQuery / commitMutation /
 * commitLocalUpdate) runnable from `main()` or a ViewModel. The Compose
 * demos live in SampleDemos.kt.
 */

private val connectionArgs = listOf(
    NormalizationArgument.Variable("first", "count"),
    NormalizationArgument.Variable("after", "cursor"),
)

private fun postsConnectionSelections() = listOf(
    NormalizationSelection.LinkedField(
        name = "edges",
        plural = true,
        concreteType = "PostEdge",
        selections = listOf(
            NormalizationSelection.ScalarField("cursor"),
            NormalizationSelection.LinkedField(
                name = "node",
                concreteType = "Post",
                selections = listOf(
                    NormalizationSelection.ScalarField("id"),
                    NormalizationSelection.ScalarField("title"),
                ),
            ),
        ),
    ),
    NormalizationSelection.LinkedField(
        name = "pageInfo",
        concreteType = "PageInfo",
        selections = listOf(
            NormalizationSelection.ScalarField("hasNextPage"),
            NormalizationSelection.ScalarField("endCursor"),
        ),
    ),
)

/** Refetch/pagination query for [UserPostsFragment] (`@connection(key: "User_posts")`). */
object UserPostsRefetchQuery : RelayQuery<Unit> {
    override val request = ConcreteRequest(
        params = RequestParameters("UserPostsRefetchQuery", OperationKind.QUERY),
        operation = NormalizationOperation(
            name = "UserPostsRefetchQuery",
            argumentDefinitions = listOf(
                NormalizationArgumentDefinition("id"),
                NormalizationArgumentDefinition("count"),
                NormalizationArgumentDefinition("cursor"),
            ),
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "node",
                    args = listOf(NormalizationArgument.Variable("id", "id")),
                    concreteType = "User",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.LinkedField(
                            name = "posts",
                            args = connectionArgs,
                            concreteType = "PostConnection",
                            selections = postsConnectionSelections(),
                        ),
                        NormalizationSelection.LinkedHandle(
                            name = "posts",
                            args = connectionArgs,
                            handle = ConnectionHandler.HANDLE_NAME,
                            key = "User_posts",
                        ),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment(
            name = "UserPostsRefetchQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "node",
                    args = listOf(ReaderArgument.Variable("id", "id")),
                    selections = listOf(ReaderSelection.ScalarField("id")),
                ),
            ),
        ),
    )

    override fun parseData(raw: Map<String, Any?>) = Unit
}

interface UserPostsKey : FragmentRef<List<String>>

/** `@connection` pagination fragment over `User.posts`; data is the post titles. */
object UserPostsFragment : RelayPaginationFragment<UserPostsKey, List<String>> {
    override val refetchQuery: RelayQuery<*> = UserPostsRefetchQuery
    override val paginationMetadata = PaginationMetadata(
        connectionKey = "User_posts",
        countVariable = "count",
        cursorVariable = "cursor",
        connectionPath = listOf("posts"),
    )
    override val fragment = ReaderFragment(
        name = "UserPosts_user",
        type = "User",
        selections = listOf(
            ReaderSelection.LinkedField(
                name = "posts",
                storageKey = "__User_posts_connection",
                selections = listOf(
                    ReaderSelection.LinkedField(
                        name = "edges",
                        plural = true,
                        selections = listOf(
                            ReaderSelection.LinkedField(
                                name = "node",
                                selections = listOf(ReaderSelection.ScalarField("title")),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Suppress("UNCHECKED_CAST")
    override fun parseData(raw: Map<String, Any?>): List<String> {
        val posts = raw["posts"] as? Map<String, Any?> ?: return emptyList()
        val edges = posts["edges"] as? List<Map<String, Any?>> ?: return emptyList()
        return edges.mapNotNull { (it["node"] as? Map<String, Any?>)?.get("title") as? String }
    }
}

fun userPostsRef(userId: String = "u1", count: Int = 2): UserPostsKey {
    val ref = DefaultFragmentRef<List<String>>(
        __id = userId,
        __fragments = mapOf("UserPosts_user" to mapOf("count" to count)),
    )
    return object : UserPostsKey, FragmentRef<List<String>> by ref {}
}

/**
 * Fake-network environment answering every sample operation, so the demo
 * runs anywhere without a server.
 */
fun createSampleEnvironment(): RelayEnvironment {
    var likes = 42
    val allPosts = listOf(
        Triple("c1", "p1", "Hello Relay Compose"),
        Triple("c2", "p2", "Pagination with @connection"),
        Triple("c3", "p3", "Refetch and preloaded queries"),
    )
    return RelayEnvironment(
        network = Network.create(
            fetchFn = { params, variables ->
                when (params.name) {
                    "SampleFeedQuery" -> GraphQLResponse(
                        data = mapOf(
                            "featuredPost" to mapOf(
                                "id" to "p1",
                                "title" to "Hello Relay Compose",
                                "likes" to likes,
                            ),
                        ),
                    )
                    "LikePostMutation" -> {
                        likes++
                        GraphQLResponse(data = mapOf("likePost" to mapOf("id" to "p1", "likes" to likes)))
                    }
                    "UserPostsRefetchQuery" -> {
                        val count = (variables["count"] as? Number)?.toInt() ?: 2
                        val after = variables["cursor"] as? String
                        val start = if (after == null) 0 else allPosts.indexOfFirst { it.first == after } + 1
                        val page = allPosts.drop(start).take(count)
                        GraphQLResponse(
                            data = mapOf(
                                "node" to mapOf(
                                    "id" to (variables["id"] as? String ?: "u1"),
                                    "posts" to mapOf(
                                        "edges" to page.map { (cursor, id, title) ->
                                            mapOf(
                                                "cursor" to cursor,
                                                "node" to mapOf("id" to id, "title" to title),
                                            )
                                        },
                                        "pageInfo" to mapOf(
                                            "hasNextPage" to (start + page.size < allPosts.size),
                                            "endCursor" to page.lastOrNull()?.first,
                                        ),
                                    ),
                                ),
                            ),
                        )
                    }
                    else -> GraphQLResponse(data = emptyMap())
                }
            },
            subscribeFn = { _, _ ->
                flowOf(GraphQLResponse(data = mapOf("banner" to "New post arrived!")))
            },
        ),
    )
}

/**
 * Imperative (non-Compose) demo: preloaded query, fetchQuery, mutation
 * with optimistic update, and a local update. Returns a printable summary.
 */
suspend fun runImperativeDemo(
    environment: RelayEnvironment = createSampleEnvironment(),
    scope: CoroutineScope,
): String {
    val lines = mutableListOf<String>()

    // Render-as-You-Fetch: start loading before anything renders.
    val preloaded = loadQuery(environment, scope, SampleFeedQuery)
    preloaded.awaitFetch()
    lines += "preloaded SampleFeedQuery fetch completed (disposed=${preloaded.isDisposed})"
    preloaded.dispose()

    val postRef = fetchQuery(environment, SampleFeedQuery, fetchPolicy = FetchPolicy.STORE_ONLY)
    lines += "fetchQuery(STORE_ONLY) served featured post ref ${postRef.__id} from the store"

    val likesAfter = commitMutation(
        environment,
        LikePostMutation,
        variables = mapOf("id" to "p1"),
        optimisticResponse = mapOf("likePost" to mapOf("id" to "p1", "likes" to 43)),
    )
    lines += "commitMutation LikePostMutation -> likes=$likesAfter"

    commitLocalUpdate(environment) { proxy ->
        proxy.get("p1")?.setValue("Hello Relay Compose (edited locally)", "title")
    }
    val title = environment.store.getRecordSourceSnapshot().get("p1")?.getScalar("title")
    lines += "commitLocalUpdate -> title=$title"

    // Connection pagination, imperatively through the refetch query.
    environment.execute(
        UserPostsRefetchQuery.request,
        mapOf("id" to "u1", "count" to 2),
    )
    val firstPage = UserPostsFragment.parseData(
        environment.store.lookup(
            io.github.palindrom615.relay.runtime.store.SingularReaderSelector("u1", UserPostsFragment.fragment),
        ).data ?: emptyMap(),
    )
    lines += "connection first page: $firstPage"

    return lines.joinToString("\n")
}
