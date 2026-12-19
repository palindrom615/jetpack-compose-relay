package io.relaykotlin.runtime.environment

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DirectedQueryTest {

    @Test
    fun clientPollingRejectsNonPositiveInterval() {
        assertFailsWith<IllegalArgumentException> {
            QueryDirective.ClientPolling(0L)
        }
        assertFailsWith<IllegalArgumentException> {
            QueryDirective.ClientPolling(-100L)
        }
    }

    @Test
    fun lazyEntryPointResourceLoadsOnceAndCaches() = runTest {
        var loads = 0
        val resource = LazyEntryPointResource {
            loads++
            "ScreenComponent"
        }
        assertNull(resource.getIfLoaded())
        assertEquals("ScreenComponent", resource.load())
        assertEquals("ScreenComponent", resource.getIfLoaded())
        assertEquals("ScreenComponent", resource.load())
        assertEquals(1, loads)
    }
}
