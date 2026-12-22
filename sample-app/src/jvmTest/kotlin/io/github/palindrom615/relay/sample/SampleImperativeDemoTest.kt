package io.github.palindrom615.relay.sample

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Parity item 21: executable imperative demo + LikePostMutation.parseData. */
class SampleImperativeDemoTest {

    @Test
    fun likePostMutationParseDataReadsLikes() {
        assertEquals(43, LikePostMutation.parseData(mapOf("likePost" to mapOf("id" to "p1", "likes" to 43))))
        assertEquals(0, LikePostMutation.parseData(emptyMap()))
    }

    @Test
    fun imperativeDemoRunsPreloadedFetchMutationLocalUpdateAndConnection() = runBlocking {
        val summary = runImperativeDemo(scope = this)
        assertTrue(summary.contains("preloaded SampleFeedQuery"), summary)
        assertTrue(summary.contains("likes=43"), summary)
        assertTrue(summary.contains("edited locally"), summary)
        assertTrue(summary.contains("Pagination with @connection"), summary)
    }
}
