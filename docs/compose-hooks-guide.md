# Compose Hooks Guide

## `useLazyLoadQuery`

```kotlin
@Composable
fun FeedScreen() {
    useLazyLoadQuery(
        query = FeedQuery,
        variables = mapOf("first" to 20),
        fetchPolicy = FetchPolicy.STORE_AND_NETWORK,
    ).fold(
        onLoading = { cached -> if (cached != null) FeedContent(cached) else CircularProgressIndicator() },
        onError = { err, _ -> Text("Error: ${err.message}") },
        onSuccess = { data -> FeedContent(data) },
    )
}
```

GraphQL field errors accompanying partial data: under the default
`GraphQLErrorPolicy.THROW` they surface as `QueryResult.Error` (partial
data is published to the store first). Under
`GraphQLErrorPolicy.DELIVER` they arrive on
`QueryResult.Success(data, errors)` instead (`errors` is empty
otherwise); mutation completions similarly gain
`MutationConfig.onCompletedWithErrors = { data, errors -> ... }`
alongside the legacy `onCompleted`. See the README "Known deviations"
section for the migration path.

## `useFragment` (Data Masking)

```kotlin
@Composable
fun PostCard(postRef: PostCard_post_Key) {
    val post = useFragment(PostCard_post, postRef)
    Text(post.title)
}
```

## `usePaginationFragment`

```kotlin
@Composable
fun PostList(feedRef: FeedList_query_Key) {
    val pagination = usePaginationFragment(FeedList_query, feedRef)
    LazyColumn {
        items(pagination.data.posts) { post -> PostCard(post) }
        if (pagination.hasNext) {
            item {
                Button(onClick = { pagination.loadNext(10) }) { Text("Load More") }
            }
        }
    }
}
```

## `useMutation` (Optimistic Updates)

```kotlin
val (commitLike, isInFlight) = useMutation(LikePostMutation)
Button(
    enabled = !isInFlight,
    onClick = {
        commitLike(
            MutationConfig(
                variables = mapOf("id" to post.id),
                optimisticResponse = mapOf("likePost" to mapOf("id" to post.id, "likes" to post.likes + 1)),
            ),
        )
    },
) { Text("Like") }
```

## `useSubscription`

```kotlin
useSubscription(
    subscription = LiveBannerSubscription,
    onNext = { banner -> showSnackbar(banner) },
)
```
