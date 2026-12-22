package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.store.recycleNodesInto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * Ported from Meta Relay `recycleNodesInto-test.js`.
 */
class RecycleNodesIntoTest {

    @Test
    fun recyclesIdenticalNestedMapsAndListsByReference() {
        val unchangedChild = mapOf("id" to "u1", "name" to "Alice")
        val prev = mapOf(
            "viewer" to unchangedChild,
            "tags" to listOf("kotlin", "compose"),
        )
        val next = mapOf(
            "viewer" to mapOf("id" to "u1", "name" to "Alice"),
            "tags" to listOf("kotlin", "compose"),
        )

        val recycled = recycleNodesInto(prev, next)
        assertSame(prev, recycled, "Completely equal trees must recycle root reference")
    }

    @Test
    fun recyclesUnchangedSubtreeWhileReplacingChangedSibling() {
        val unchangedUser = mapOf("id" to "u1", "name" to "Alice")
        val prev = mapOf(
            "user" to unchangedUser,
            "count" to 1,
        )
        val next = mapOf(
            "user" to mapOf("id" to "u1", "name" to "Alice"),
            "count" to 2,
        )

        @Suppress("UNCHECKED_CAST")
        val recycled = recycleNodesInto(prev, next) as Map<String, Any?>
        assertNotSame(prev, recycled)
        assertSame(unchangedUser, recycled["user"], "Unchanged subtree must preserve exact reference identity (===)")
        assertEquals(2, recycled["count"])
    }
}
