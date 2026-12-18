package io.relaykotlin.sample

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import io.relaykotlin.runtime.environment.RelayEnvironment
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class FeedAppTest {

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
}
