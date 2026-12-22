package io.github.palindrom615.relay.sample

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.compose.MutationConfig
import io.github.palindrom615.relay.compose.QueryResult
import io.github.palindrom615.relay.compose.RelayEnvironmentProvider
import io.github.palindrom615.relay.compose.useFragment
import io.github.palindrom615.relay.compose.useLazyLoadQuery
import io.github.palindrom615.relay.compose.useMutation
import io.github.palindrom615.relay.compose.useSubscription
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.query.RelayMutation
import io.github.palindrom615.relay.runtime.query.RelayQuery
import io.github.palindrom615.relay.runtime.query.RelaySubscription
import io.github.palindrom615.relay.runtime.query.RelayVariables
import io.github.palindrom615.relay.runtime.query.RequestParameters

data class PostCardData(val id: String, val title: String, val likes: Int)
interface PostCardKey : FragmentRef<PostCardData>

object PostCardFragment : RelayFragment<PostCardKey, PostCardData> {
    override val fragment = ReaderFragment(
        name = "PostCard_post",
        type = "Post",
        selections = listOf(
            ReaderSelection.ScalarField("id"),
            ReaderSelection.ScalarField("title"),
            ReaderSelection.ScalarField("likes"),
        ),
    )

    override fun parseData(raw: Map<String, Any?>) = PostCardData(
        id = (raw["id"] as? String).orEmpty(),
        title = (raw["title"] as? String).orEmpty(),
        likes = (raw["likes"] as? Number)?.toInt() ?: 0,
    )
}

object SampleFeedQuery : RelayQuery<PostCardKey> {
    override val request = ConcreteRequest(
        params = RequestParameters("SampleFeedQuery", OperationKind.QUERY),
        operation = NormalizationOperation(
            name = "SampleFeedQuery",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "featuredPost",
                    concreteType = "Post",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("title"),
                        NormalizationSelection.ScalarField("likes"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment(
            name = "SampleFeedQuery",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "featuredPost",
                    selections = listOf(
                        ReaderSelection.FragmentSpread("PostCard_post"),
                    ),
                ),
            ),
        ),
    )

    @Suppress("UNCHECKED_CAST")
    override fun parseData(raw: Map<String, Any?>): PostCardKey {
        val post = raw["featuredPost"] as Map<String, Any?>
        val ref = DefaultFragmentRef<PostCardData>(
            __id = post["__id"] as String,
            __fragments = post["__fragments"] as Map<String, Map<String, Any?>>,
        )
        return object : PostCardKey, FragmentRef<PostCardData> by ref {}
    }
}

object LikePostMutation : RelayMutation<Int> {
    // Hand-written equivalent of the generated typed Variables
    // (loop6 L6-2): bound to this mutation via RelayVariables<...>.
    data class Variables(val id: String) : RelayVariables<LikePostMutation> {
        override fun toVariablesMap(): Map<String, Any?> = mapOf("id" to id)
    }

    override val request = ConcreteRequest(
        params = RequestParameters("LikePostMutation", OperationKind.MUTATION),
        operation = NormalizationOperation(
            name = "LikePostMutation",
            selections = listOf(
                NormalizationSelection.LinkedField(
                    name = "likePost",
                    concreteType = "Post",
                    selections = listOf(
                        NormalizationSelection.ScalarField("id"),
                        NormalizationSelection.ScalarField("likes"),
                    ),
                ),
            ),
        ),
        fragment = ReaderFragment("LikePostMutation", "Mutation"),
    )

    @Suppress("UNCHECKED_CAST")
    override fun parseData(raw: Map<String, Any?>): Int {
        val likePost = raw["likePost"] as? Map<String, Any?> ?: return 0
        return (likePost["likes"] as? Number)?.toInt() ?: 0
    }
}

object LiveBannerSubscription : RelaySubscription<String> {
    override val request = ConcreteRequest(
        params = RequestParameters("LiveBannerSubscription", OperationKind.SUBSCRIPTION),
        operation = NormalizationOperation("LiveBannerSubscription", selections = listOf(NormalizationSelection.ScalarField("banner"))),
        fragment = ReaderFragment("LiveBannerSubscription", "Subscription", selections = listOf(ReaderSelection.ScalarField("banner"))),
    )
    override fun parseData(raw: Map<String, Any?>): String = (raw["banner"] as? String).orEmpty()
}

@Composable
fun FeedApp(
    environment: RelayEnvironment,
    enableLiveBanner: Boolean = false,
) {
    RelayEnvironmentProvider(environment) {
        Column {
            if (enableLiveBanner) {
                var banner by remember { mutableStateOf<String?>(null) }
                useSubscription(LiveBannerSubscription, onNext = { banner = it })
                banner?.let { Text("Live: $it") }
            }
            when (val result = useLazyLoadQuery(SampleFeedQuery)) {
                is QueryResult.Loading -> Text("Loading...")
                is QueryResult.Error -> Text("Error: ${result.throwable.message}")
                is QueryResult.Success -> PostCard(postRef = result.data)
            }
        }
    }
}

@Composable
fun PostCard(postRef: PostCardKey) {
    val post = useFragment(PostCardFragment, postRef)
    val (commitLike, isInFlight) = useMutation(LikePostMutation)

    Column {
        Text(post.title)
        Text("Likes: ${post.likes}")
        Button(
            enabled = !isInFlight,
            onClick = {
                commitLike(
                    MutationConfig(
                        variables = LikePostMutation.Variables(id = post.id),
                        optimisticResponse = mapOf(
                            "likePost" to mapOf("id" to post.id, "likes" to post.likes + 1),
                        ),
                    ),
                )
            },
        ) {
            Text("Like")
        }
    }
}
