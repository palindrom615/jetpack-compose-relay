package io.relaykotlin.runtime

import io.relaykotlin.runtime.network.GraphQLWsSubscriptionClient
import io.relaykotlin.runtime.network.WebSocketConnector
import io.relaykotlin.runtime.network.WebSocketSession
import io.relaykotlin.runtime.query.OperationKind
import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GraphQLWsSubscriptionTest {

    @Test
    fun executesFullGraphQLWsHandshakeSubscribePingPongAndComplete() = runTest {
        val sentFrames = mutableListOf<String>()
        var closed = false

        val fakeSession = object : WebSocketSession {
            override val incoming: Flow<String> = flowOf(
                """{"type":"connection_ack"}""",
                """{"type":"ping"}""",
                """{"id":"1","type":"next","payload":{"data":{"messageAdded":{"id":"m1","text":"Hi"}}}}""",
                """{"id":"1","type":"next","payload":{"data":{"messageAdded":{"id":"m2","text":"Relay!"}}}}""",
                """{"id":"1","type":"complete"}""",
            )
            override suspend fun send(text: String) {
                sentFrames.add(text)
            }
            override suspend fun close() {
                closed = true
            }
        }

        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ -> fakeSession },
        )

        val responses = client.subscribe(
            RequestParameters("MessageSub", OperationKind.SUBSCRIPTION, text = "subscription MessageSub { messageAdded { id text } }"),
            emptyMap(),
        ).toList()

        assertEquals(2, responses.size)
        @Suppress("UNCHECKED_CAST")
        assertEquals("Hi", (responses[0].data?.get("messageAdded") as Map<String, Any?>)["text"])
        @Suppress("UNCHECKED_CAST")
        assertEquals("Relay!", (responses[1].data?.get("messageAdded") as Map<String, Any?>)["text"])

        assertTrue(sentFrames.any { it.contains("connection_init") })
        assertTrue(sentFrames.any { it.contains("\"type\":\"subscribe\"") && it.contains("MessageSub") })
        assertTrue(sentFrames.any { it.contains("\"type\":\"pong\"") })
        assertTrue(closed)
    }
}
