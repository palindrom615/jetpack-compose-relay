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
`GraphQLErrorPolicy.DELIVER` (since 0.2.0, matching React Relay) they
arrive on `QueryResult.Success(data, errors)` (`errors` is empty
otherwise); mutation completions similarly gain
`MutationConfig.onCompletedWithErrors = { data, errors -> ... }`
alongside the legacy `onCompleted`, and subscription partial payloads
reach `onNext`. Errors with no data still surface as
`QueryResult.Error` / `onError`. Opt into the pre-0.2.0 behavior with
`graphQLErrorPolicy = GraphQLErrorPolicy.THROW` on the environment
(partial data is still published to the store before the throw).
Use `foldWithErrors(onLoading, onError) { data, errors -> ... }` to
handle the delivered errors in the success branch (`fold` drops
them). Delivered errors describe the fetch that produced the data:
the next store update clears them, so they never outlive their fetch.

Client edges (`@waterfall` selections) in `useLazyLoadQuery`: when
only a client edge is missing, just the generated client-edge query
is fetched — no whole-query refetch under `STORE_OR_NETWORK`, and
`STORE_ONLY` fetches the edge (never the query itself) while
rendering `Loading`. In `useFragment`/`usePluralFragment`, partial
data renders while the edge fetch is in flight; a failed edge fetch
retries a bounded number of times before throwing, and the error
clears (with a fresh fetch) when the fragment ref, environment, or
missing-edge set changes, when another fetch satisfies the edges, or
on remount — a transient failure is not a permanent throw.

`usePreloadedQuery` surfaces missing/deleted data as
`QueryResult.Error` (with the last rendered data as cached) once the
preload settles or rendered data is deleted, instead of staying in
`Loading` forever. Loader hooks (`useQueryLoader`,
`useEntryPointLoader`, `useTypedEntryPointLoader`) dispose the old
environment's preload and reset when the provided environment
changes; calling a captured load/dispose lambda after unmount is a
no-op. Exceptions thrown by user callbacks (`useSubscription`
`onNext`/`updater`, mutation `onCompleted` family, pagination/refetch
`onComplete`) are not routed back into the error channel: both
mutation completion callbacks still run, then the exception
propagates as uncaught.

## Typed variables

Generated operations carry a top-level `<Operation>_Variables` class
implementing `RelayVariables<Operation>` (loop6 L6-2; top-level
`<Name>_Data` / `<Name>_Variables` shape since the loop9 fork
compiler), and every hook/imperative API has a typed overload
requiring the variables bound to that exact operation — another
operation's variables type is a compile error:

```kotlin
useLazyLoadQuery(FeedQuery, FeedQuery_Variables(first = 20))
useSubscription(BannerSubscription, BannerSubscription_Variables(channel = "news"))
commitLike(MutationConfig(variables = LikePostMutation_Variables(id = post.id)))
loader.load(FeedQuery_Variables(first = 20))          // useQueryLoader
pagination.refetch(FeedRefetchQuery_Variables(first = 20))
fetchQuery(env, FeedQuery, FeedQuery_Variables(first = 20))   // imperative
loadQuery(env, scope, FeedQuery, FeedQuery_Variables(first = 20))
commitMutation(env, LikePostMutation, LikePostMutation_Variables(id = post.id))
```

Operations without variables generate a `<Operation>_Variables` class
with an empty map (`NoVariables` is the hand-written equivalent), so the typed
overloads work uniformly. The `Map<String, Any?>` forms remain
available everywhere for dynamic variables and are not deprecated.
Two surfaces cannot verify ownership because their result type does not
carry the operation type — `MutationConfig(variables = ...)` and
`QueryLoader.load(...)` / refetch `refetch(...)` check the variable
*fields* at compile time but accept any operation's variables type; pass
the owning operation's own. The runtime `commitMutation`/`loadQuery`/
`fetchQuery` overloads do bind. `startDirectedQuery` has no typed
overload (`DirectedRelayQuery` erases the concrete query type); use
typed `startLiveQuery`/`startPollingQuery` or the Map form.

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
                variables = LikePostMutation_Variables(id = post.id),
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

### Unmount policy

In-flight commits follow `MutationUnmountPolicy` (loop6 L6-9a), chosen
per hook: `useMutation(mutation, unmountPolicy = ...)` /
`useMutationState(mutation, unmountPolicy = ...)`. The policy value in
effect at commit time governs that commit.

- `CONTINUE_ON_UNMOUNT` (default, React Relay parity): a commit is an
  environment-level operation, so unmounting does not cancel it. It
  runs to completion in a detached scope (same dispatcher as the
  composition scope), publishes its result to the store, and still
  invokes `onCompleted`/`onError` after unmount — callbacks must not
  assume the composable is alive. `commitWithDisposable`'s handle
  still cancels that commit at any time.
- `CANCEL_ON_UNMOUNT`: unmounting (or the hook's mutation/environment
  changing) disposes every in-flight commit — request cancelled,
  optimistic layer rolled back, late response not published, neither
  callback fires. This was the implicit pre-L6-9a behavior; choose it
  when the result is only meaningful while the screen is alive.
