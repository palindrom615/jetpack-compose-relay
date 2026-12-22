package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.MultipartIncrementalParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MultipartIncrementalParserTest {

    @Test
    fun parsesStandardGraphQLMultipartMixedDeferAndStreamChunks() {
        val multipartBody = buildString {
            append("\r\n---\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n\r\n")
            append("""{"data":{"user":{"id":"u1","name":"Alice"}},"hasNext":true}""")
            append("\r\n---\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n\r\n")
            append("""{"incremental":[{"label":"UserBio","path":["user"],"data":{"bio":"Hi"}}],"hasNext":false}""")
            append("\r\n-----\r\n")
        }

        val chunks = MultipartIncrementalParser.parse(multipartBody, boundary = "-")
        assertEquals(2, chunks.size)
        assertTrue(chunks[0].hasNext)
        @Suppress("UNCHECKED_CAST")
        assertEquals("Alice", (chunks[0].data?.get("user") as Map<String, Any?>)["name"])

        assertFalse(chunks[1].hasNext)
        assertEquals("UserBio", chunks[1].incremental?.first()?.label)
        assertEquals("Hi", chunks[1].incremental?.first()?.data?.get("bio"))
    }
}
