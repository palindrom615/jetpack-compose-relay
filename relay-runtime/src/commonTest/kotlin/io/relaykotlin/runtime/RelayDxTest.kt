package io.relaykotlin.runtime

import io.relaykotlin.runtime.environment.RelayLogEvent
import io.relaykotlin.runtime.environment.RelayLogger
import io.relaykotlin.runtime.environment.relayEnvironment
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.query.ConcreteRequest
import io.relaykotlin.runtime.query.NormalizationOperation
import io.relaykotlin.runtime.query.NormalizationSelection
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.ReaderFragment
import io.relaykotlin.runtime.query.RelayResult
import io.relaykotlin.runtime.query.RequestParameters
import io.relaykotlin.runtime.query.getOrElse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayDxTest {

    @Test
    fun relayEnvironmentDslLoggerAndDumpDebugStringWorkTogether() = runTest {
        val events = mutableListOf<RelayLogEvent>()
        val env = relayEnvironment {
            network(Network.create(fetchFn = { _, _ -> GraphQLResponse(data = mapOf("greeting" to "Hello DX")) }))
            gcReleaseBufferSize = 5
            logger = RelayLogger { event -> events.add(event) }
        }

        val req = ConcreteRequest(
            params = RequestParameters("DxQuery", OperationKind.QUERY),
            operation = NormalizationOperation("DxQuery", selections = listOf(NormalizationSelection.ScalarField("greeting"))),
            fragment = ReaderFragment("DxQuery", "Query"),
        )
        env.execute(req)

        assertTrue(events.any { it is RelayLogEvent.QueryFetch && it.operationName == "DxQuery" })
        val dump = env.store.dumpDebugString()
        assertTrue(dump.contains("client:root"))
        assertTrue(dump.contains("Hello DX"))

        val ok: RelayResult<String> = RelayResult.Ok("value")
        val err: RelayResult<String> = RelayResult.Err(listOf(IllegalStateException("fail")))
        assertEquals("value", ok.getOrNull())
        assertNull(err.getOrNull())
        assertEquals("fallback", err.getOrElse { "fallback" })
    }
}
