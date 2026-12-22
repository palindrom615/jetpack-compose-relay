package io.github.palindrom615.relay.sample

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.testing.MockPayloadGenerator
import io.github.palindrom615.relay.runtime.testing.createMockEnvironment
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class FeedAppTest {

    @Test
    fun sampleAppLoadsInitialPaginationPageOnLaunch() = runComposeUiTest {
        setContent {
            SampleApp()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Hello Relay Compose").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Hello Relay Compose").assertIsDisplayed()
        onNodeWithText("Pagination with @connection").assertIsDisplayed()
    }

    @Test
    fun rendersMaskedFragmentAndUpdatesLikesOptimisticallyOnClick() = runComposeUiTest {
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { params, _ ->
                when (params.name) {
                    "SampleFeedQuery" -> GraphQLResponse(
                        data = mapOf(
                            "featuredPost" to mapOf(
                                "id" to "p1",
                                "title" to "Hello Relay Compose",
                                "likes" to 42,
                            ),
                        ),
                    )
                    "LikePostMutation" -> GraphQLResponse(
                        data = mapOf(
                            "likePost" to mapOf("id" to "p1", "likes" to 43),
                        ),
                    )
                    else -> GraphQLResponse()
                }
            }),
        )

        setContent {
            FeedApp(env)
        }

        waitForIdle()
        onNodeWithText("Hello Relay Compose").assertIsDisplayed()
        onNodeWithText("Likes: 42").assertIsDisplayed()

        onNodeWithText("Like").performClick()
        waitForIdle()
        onNodeWithText("Likes: 43").assertIsDisplayed()
    }

    @Test
    fun previewsFeedAppInOneLineWithRelayMockEnvironment() = runComposeUiTest {
        val mockEnv = createMockEnvironment()
        mockEnv.mock.queueOperationResolver { _, _ ->
            MockPayloadGenerator.generate(
                SampleFeedQuery.request.operation,
                mockResolvers = mapOf("Post" to { field -> if (field == "title") "Preview Post" else null }),
            )
        }

        setContent {
            FeedApp(mockEnv)
        }
        waitForIdle()
        onNodeWithText("Preview Post").assertIsDisplayed()
        onNodeWithText("Likes: 42").assertIsDisplayed()
    }

    @Test
    fun rendersLiveSubscriptionBannerAlongsideFeed() = runComposeUiTest {
        val env = RelayEnvironment(
            network = Network.create(
                fetchFn = { _, _ ->
                    GraphQLResponse(
                        data = mapOf("featuredPost" to mapOf("id" to "p1", "title" to "Live Feed", "likes" to 1)),
                    )
                },
                subscribeFn = { _, _ ->
                    kotlinx.coroutines.flow.flowOf(GraphQLResponse(data = mapOf("banner" to "New post arrived!")))
                },
            ),
        )
        setContent {
            FeedApp(env, enableLiveBanner = true)
        }
        waitForIdle()
        onNodeWithText("Live: New post arrived!").assertIsDisplayed()
        onNodeWithText("Live Feed").assertIsDisplayed()
    }
}
