package io.github.palindrom615.relay.compose

import io.github.palindrom615.relay.runtime.network.GraphQLError
import kotlin.test.Test
import kotlin.test.assertEquals

/** Loop8: `foldWithErrors` exposes DELIVER errors in the success branch. */
class QueryResultFoldTest {

    @Test
    fun foldWithErrorsPassesDeliveredErrorsToSuccessBranch() {
        val success = QueryResult.Success(
            "Alice",
            listOf(GraphQLError("avatar failed")),
        )
        val rendered = success.foldWithErrors(
            onLoading = { "loading:$it" },
            onError = { t, cached -> "error:${t.message}:$cached" },
        ) { data, errors -> "success:$data:${errors.map { it.message }}" }
        assertEquals("success:Alice:[avatar failed]", rendered)
    }

    @Test
    fun foldWithErrorsLoadingAndErrorBranchesMatchFold() {
        assertEquals(
            "loading:cached",
            QueryResult.Loading("cached").foldWithErrors(
                onLoading = { "loading:$it" },
                onError = { _, _ -> "error" },
            ) { data, _ -> "success:$data" },
        )
        assertEquals(
            "error:boom:cached",
            QueryResult.Error<String>(IllegalStateException("boom"), "cached")
                .foldWithErrors(
                    onLoading = { "loading" },
                    onError = { t, cached -> "error:${t.message}:$cached" },
                ) { data, _ -> "success:$data" },
        )
    }
}
