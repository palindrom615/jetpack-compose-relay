package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayLogEvent
import io.github.palindrom615.relay.runtime.environment.RelayLogger
import io.github.palindrom615.relay.runtime.environment.relayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayResult
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.query.getOrElse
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
