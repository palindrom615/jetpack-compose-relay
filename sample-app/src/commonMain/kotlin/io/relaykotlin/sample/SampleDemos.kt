package io.relaykotlin.sample

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.ui.tooling.preview.Preview
import io.relaykotlin.compose.QueryResult
import io.relaykotlin.compose.RelayEnvironmentProvider
import io.relaykotlin.compose.usePaginationFragment
import io.relaykotlin.compose.usePreloadedQuery
import io.relaykotlin.compose.useQueryLoader
import io.relaykotlin.runtime.environment.FetchPolicy
import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.testing.MockPayloadGenerator
import io.relaykotlin.runtime.testing.createMockEnvironment

/**
 * Compose demos (parity item 21): `@connection` pagination + refetch,
 * preloaded query via `useQueryLoader`, and a `@Preview` backed by the
 * mock environment. The imperative equivalents live in
 * SampleImperativeDemo.kt and run from `main()`.
 */

@Composable
fun PaginatedFeedDemo(userRef: UserPostsKey = userPostsRef()) {
    val pagination = usePaginationFragment(UserPostsFragment, userRef)
    Column {
        pagination.data.forEach { title -> Text(title) }
        if (pagination.isLoadingNext) Text("Loading more...")
        Button(
            enabled = pagination.hasNext && !pagination.isLoadingNext,
            onClick = { pagination.loadNext(2) },
        ) {
            Text("Load more")
        }
        Button(
            enabled = !pagination.isRefetching,
            onClick = { pagination.refetch(mapOf("count" to 2), FetchPolicy.NETWORK_ONLY) },
        ) {
            Text(if (pagination.isRefetching) "Refetching..." else "Refetch")
        }
    }
}

@Composable
fun PreloadedFeedDemo() {
    val loader = useQueryLoader(SampleFeedQuery)
    Column {
        Button(onClick = { loader.load() }) {
            Text("Load featured post")
        }
        val queryRef = loader.queryRef
        if (queryRef != null) {
            when (val result = usePreloadedQuery(SampleFeedQuery, queryRef)) {
                is QueryResult.Loading -> Text("Loading...")
                is QueryResult.Error -> Text("Error: ${result.throwable.message}")
                is QueryResult.Success -> PostCard(postRef = result.data)
            }
        }
    }
}

/**
 * Pagination + preloaded demos under one environment. [FeedApp] remains
 * the standalone fragment/mutation/subscription entry with its own
 * provider.
 */
@Composable
fun SampleApp() {
    val environment = remember { createSampleEnvironment() }
    RelayEnvironmentProvider(environment) {
        Column {
            PaginatedFeedDemoWithInitialLoad(environment)
            PreloadedFeedDemo()
        }
    }
}

/**
 * [PaginatedFeedDemo] needs the `UserPosts_user` fragment in the store
 * before it composes (usePaginationFragment throws on missing data, like
 * Relay suspending). Fetch the initial page first, then render the demo.
 */
@Composable
private fun PaginatedFeedDemoWithInitialLoad(environment: RelayEnvironment) {
    var ready by remember(environment) { mutableStateOf(false) }
    LaunchedEffect(environment) {
        environment.execute(
            UserPostsRefetchQuery.request,
            mapOf("id" to "u1", "count" to 2),
        )
        ready = true
    }
    if (ready) {
        PaginatedFeedDemo()
    } else {
        Text("Loading...")
    }
}

@Preview
@Composable
fun FeedAppPreview() {
    // Remember the mock environment (loop8): creating it (and queueing
    // the resolver) on every recomposition would restart FeedApp's
    // query with a fresh store each time and queue duplicate resolvers.
    val mockEnv = remember {
        createMockEnvironment().also { env ->
            env.mock.queueOperationResolver { _, _ ->
                MockPayloadGenerator.generate(
                    SampleFeedQuery.request.operation,
                    mockResolvers = mapOf(
                        "Post" to { field -> if (field == "title") "Preview Post" else null },
                    ),
                )
            }
        }
    }
    FeedApp(mockEnv)
}
