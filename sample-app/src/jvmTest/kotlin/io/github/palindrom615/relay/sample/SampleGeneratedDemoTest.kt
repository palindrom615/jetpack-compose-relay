package io.github.palindrom615.relay.sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Loop9: fork-generated SampleViewer Kotlin artifacts compile and run. */
class SampleGeneratedDemoTest {

    @Test
    fun generatedFragmentParsesViewer() {
        val data = parseSampleViewer(
            mapOf(
                "id" to "u1",
                "name" to "Ada",
                "postCount" to 3,
                "joinedAt" to "2026-01-01T00:00:00Z",
            ),
        )
        assertEquals("u1", data.id)
        assertEquals("Ada (3 posts, joined 2026-01-01T00:00:00Z)", sampleViewerSummary(data))
    }

    @Test
    fun generatedQueryParsesReaderSnapshot() {
        val data = parseSampleViewerQuery(
            mapOf(
                "viewer" to mapOf(
                    "id" to "u1",
                    "__id" to "u1",
                    "__fragments" to mapOf(
                        "SampleViewer_user" to emptyMap<String, Any?>(),
                    ),
                ),
            ),
        )
        assertEquals("u1", data.viewer?.id)
        assertEquals("u1", data.viewer?.__id)
        assertNull(parseSampleViewerQuery(mapOf("viewer" to null)).viewer)
    }

    @Test
    fun generatedQueryRequestIsWired() {
        assertEquals("SampleViewerQuery", sampleViewerQueryName)
    }
}
