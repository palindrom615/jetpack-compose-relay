package io.relaykotlin.sample

import kotlin.test.Test
import kotlin.test.assertEquals

/** Loop5 L5-9: plugin-generated SampleViewer code is compiled and used. */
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
    fun generatedQueryRequestIsWired() {
        assertEquals("SampleViewerQuery", sampleViewerQueryName)
    }
}
