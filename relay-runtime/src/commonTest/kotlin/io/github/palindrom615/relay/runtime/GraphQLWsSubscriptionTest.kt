package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLWsConnectionException
import io.github.palindrom615.relay.runtime.network.GraphQLWsSubscriptionClient
import io.github.palindrom615.relay.runtime.network.WebSocketClosedException
import io.github.palindrom615.relay.runtime.network.WebSocketConnector
import io.github.palindrom615.relay.runtime.network.WebSocketSession
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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

/** Controllable fake socket for multiplex/reconnect tests (parity item 15). */
private class FakeWsSession : WebSocketSession {
    val incomingChannel = kotlinx.coroutines.channels.Channel<String>(
        kotlinx.coroutines.channels.Channel.UNLIMITED,
    )
    override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
    val sent = mutableListOf<String>()
    var closed = false
    override suspend fun send(text: String) { sent.add(text) }
    override suspend fun close() { closed = true; incomingChannel.close() }
    fun push(frame: String) { incomingChannel.trySend(frame) }
    fun drop() { incomingChannel.close() }
    fun closeWith(code: Int, reason: String = "bye") {
        incomingChannel.close(WebSocketClosedException(code, reason))
    }
}

private fun subParams(name: String) = RequestParameters(
    name, OperationKind.SUBSCRIPTION, text = "subscription $name { tick }",
)

class GraphQLWsMultiplexReconnectTest {

    @Test
    fun multiplexesTwoSubscriptionsOverOneSocketWithConnectionParams() =
        kotlinx.coroutines.test.runTest {
            val session = FakeWsSession()
            var connects = 0
            val client = GraphQLWsSubscriptionClient(
                url = "wss://api.example.com/graphql",
                connector = WebSocketConnector { _, _ -> connects++; session },
                connectionParams = mapOf("authToken" to "tok-1", "tenant" to 7),
                scope = backgroundScope,
            )
            val a = mutableListOf<String?>()
            val b = mutableListOf<String?>()
            val jobA = launch {
                client.subscribe(subParams("SubA"), emptyMap()).collect {
                    @Suppress("UNCHECKED_CAST")
                    a.add((it.data?.get("tick") as Map<String, Any?>)["v"] as String?)
                }
            }
            val jobB = launch {
                client.subscribe(subParams("SubB"), emptyMap()).collect {
                    @Suppress("UNCHECKED_CAST")
                    b.add((it.data?.get("tick") as Map<String, Any?>)["v"] as String?)
                }
            }
            testScheduler.runCurrent()
            assertEquals(1, connects)
            assertTrue(session.sent[0].contains("\"connection_init\""))
            assertTrue(session.sent[0].contains("\"authToken\":\"tok-1\""))
            assertTrue(session.sent[0].contains("\"tenant\":7"))

            session.push("""{"type":"connection_ack"}""")
            testScheduler.runCurrent()
            // Both operations subscribed on the one socket, ids 1 and 2.
            assertTrue(session.sent.any { it.contains("\"id\":\"1\"") && it.contains("SubA") })
            assertTrue(session.sent.any { it.contains("\"id\":\"2\"") && it.contains("SubB") })

            session.push("""{"id":"2","type":"next","payload":{"data":{"tick":{"v":"b1"}}}}""")
            session.push("""{"id":"1","type":"next","payload":{"data":{"tick":{"v":"a1"}}}}""")
            testScheduler.runCurrent()
            assertEquals(listOf<String?>("a1"), a)
            assertEquals(listOf<String?>("b1"), b)

            // Cancelling A sends complete for id 1 only; socket stays open for B.
            jobA.cancel()
            testScheduler.runCurrent()
            assertTrue(session.sent.any { it == """{"id":"1","type":"complete"}""" })
            assertTrue(!session.closed)

            session.push("""{"id":"2","type":"next","payload":{"data":{"tick":{"v":"b2"}}}}""")
            session.push("""{"id":"2","type":"complete"}""")
            testScheduler.runCurrent()
            jobB.join()
            assertEquals(listOf<String?>("b1", "b2"), b)
            // Last subscription ended: socket closed, still only one connect.
            assertTrue(session.closed)
            assertEquals(1, connects)
        }

    @Test
    fun reconnectsWithFreshConnectionParamsAndResubscribes() =
        kotlinx.coroutines.test.runTest {
            val sessions = mutableListOf<FakeWsSession>()
            var token = 0
            val client = GraphQLWsSubscriptionClient(
                url = "wss://api.example.com/graphql",
                connector = WebSocketConnector { _, _ ->
                    FakeWsSession().also { sessions.add(it) }
                },
                connectionParamsProvider = { mapOf("authToken" to "tok-${++token}") },
                initialReconnectDelayMs = 100,
                reconnectJitterRatio = 0.0,
                scope = backgroundScope,
            )
            val received = mutableListOf<String?>()
            val job = launch {
                client.subscribe(subParams("SubA"), emptyMap()).collect {
                    @Suppress("UNCHECKED_CAST")
                    received.add((it.data?.get("tick") as Map<String, Any?>)["v"] as String?)
                }
            }
            testScheduler.runCurrent()
            assertEquals(1, sessions.size)
            assertTrue(sessions[0].sent[0].contains("tok-1"))
            sessions[0].push("""{"type":"connection_ack"}""")
            testScheduler.runCurrent()
            sessions[0].push("""{"id":"1","type":"next","payload":{"data":{"tick":{"v":"a1"}}}}""")
            testScheduler.runCurrent()
            assertEquals(listOf<String?>("a1"), received)

            // Socket drops: after backoff a new socket connects, re-inits with a
            // fresh token, and resubscribes the same operation id.
            sessions[0].drop()
            testScheduler.advanceTimeBy(100)
            testScheduler.runCurrent()
            assertEquals(2, sessions.size)
            assertTrue(sessions[1].sent[0].contains("tok-2"))
            sessions[1].push("""{"type":"connection_ack"}""")
            testScheduler.runCurrent()
            assertTrue(
                sessions[1].sent.any { it.contains("\"id\":\"1\"") && it.contains("subscribe") },
            )
            sessions[1].push("""{"id":"1","type":"next","payload":{"data":{"tick":{"v":"a2"}}}}""")
            sessions[1].push("""{"id":"1","type":"complete"}""")
            testScheduler.runCurrent()
            job.join()
            assertEquals(listOf<String?>("a1", "a2"), received)
        }

    @Test
    fun ackTimeoutReconnectsThenExhaustsAttempts() = kotlinx.coroutines.test.runTest {
        var connects = 0
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ -> connects++; FakeWsSession() },
            connectionAckTimeoutMs = 100,
            maxReconnectAttempts = 1,
            initialReconnectDelayMs = 50,
            scope = backgroundScope,
        )
        var failure: Throwable? = null
        val job = launch {
            try {
                client.subscribe(subParams("SubA"), emptyMap()).collect { }
            } catch (e: Throwable) {
                failure = e
            }
        }
        testScheduler.advanceUntilIdle()
        job.join()
        assertEquals(2, connects) // initial + 1 reconnect, both ack-timed-out
        assertTrue(failure is io.github.palindrom615.relay.runtime.network.GraphQLWsConnectionException)
        assertTrue(failure!!.message!!.contains("exhausted"))
    }

    @Test
    fun reconnectBackoffIsExponentialAndCapped() = kotlinx.coroutines.test.runTest {
        val connectTimes = mutableListOf<Long>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ ->
                connectTimes.add(testScheduler.currentTime)
                FakeWsSession().also { it.drop() }
            },
            connectionAckTimeoutMs = 0,
            maxReconnectAttempts = 3,
            initialReconnectDelayMs = 100,
            maxReconnectDelayMs = 250,
            reconnectBackoffMultiplier = 2.0,
            reconnectJitterRatio = 0.0,
            scope = backgroundScope,
        )
        var failure: Throwable? = null
        val job = launch {
            try {
                client.subscribe(subParams("SubA"), emptyMap()).collect { }
            } catch (e: Throwable) {
                failure = e
            }
        }
        testScheduler.advanceUntilIdle()
        job.join()
        // Delays 100, 200, 250 (capped from 400): connects at 0/100/300/550.
        assertEquals(listOf(0L, 100L, 300L, 550L), connectTimes)
        assertTrue(failure is io.github.palindrom615.relay.runtime.network.GraphQLWsConnectionException)
    }

    @Test
    fun operationErrorFrameIsTerminalWithoutReconnect() = kotlinx.coroutines.test.runTest {
        val session = FakeWsSession()
        var connects = 0
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ -> connects++; session },
            scope = backgroundScope,
        )
        var failure: Throwable? = null
        val job = launch {
            try {
                client.subscribe(subParams("SubA"), emptyMap()).collect { }
            } catch (e: Throwable) {
                failure = e
            }
        }
        testScheduler.runCurrent()
        session.push("""{"type":"connection_ack"}""")
        testScheduler.runCurrent()
        session.push(
            """{"id":"1","type":"error","payload":[{"message":"boom"}]}""",
        )
        testScheduler.runCurrent()
        job.join()
        assertTrue(failure is io.github.palindrom615.relay.runtime.network.GraphQLWsException)
        assertTrue(failure!!.message!!.contains("boom"))
        assertEquals(1, connects)
        assertTrue(session.closed)
    }
}

/** Loop5 L5-12: fatal close codes, keep-alive ping/pong, jitter, ack-drop cap. */
class GraphQLWsStabilityTest {

    @Test
    fun fatalCloseCodesDoNotReconnect() = kotlinx.coroutines.test.runTest {
        for (code in listOf(4401, 4403)) {
            val session = FakeWsSession()
            var connects = 0
            val client = GraphQLWsSubscriptionClient(
                url = "wss://api.example.com/graphql",
                connector = WebSocketConnector { _, _ -> connects++; session },
                initialReconnectDelayMs = 100,
                reconnectJitterRatio = 0.0,
                scope = backgroundScope,
            )
            var failure: Throwable? = null
            val job = launch {
                try {
                    client.subscribe(subParams("SubA"), emptyMap()).collect { }
                } catch (e: Throwable) {
                    failure = e
                }
            }
            testScheduler.runCurrent()
            session.push("""{"type":"connection_ack"}""")
            testScheduler.runCurrent()
            session.closeWith(code, "unauthorized")
            testScheduler.advanceTimeBy(10_000)
            testScheduler.runCurrent()
            job.join()
            assertEquals(1, connects, "fatal code $code must not reconnect")
            assertTrue(failure is GraphQLWsConnectionException, "code $code: $failure")
            assertEquals(code, (failure as GraphQLWsConnectionException).closeCode)
        }
    }

    @Test
    fun fatalCloseCodeBeforeAckDoesNotReconnect() = kotlinx.coroutines.test.runTest {
        val session = FakeWsSession()
        var connects = 0
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ -> connects++; session },
            initialReconnectDelayMs = 100,
            reconnectJitterRatio = 0.0,
            scope = backgroundScope,
        )
        var failure: Throwable? = null
        val job = launch {
            try {
                client.subscribe(subParams("SubA"), emptyMap()).collect { }
            } catch (e: Throwable) {
                failure = e
            }
        }
        testScheduler.runCurrent()
        session.closeWith(4401, "unauthorized")
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        job.join()
        assertEquals(1, connects)
        assertEquals(4401, (failure as? GraphQLWsConnectionException)?.closeCode)
    }

    @Test
    fun nonFatalCloseCodeReconnects() = kotlinx.coroutines.test.runTest {
        val sessions = mutableListOf<FakeWsSession>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ -> FakeWsSession().also { sessions.add(it) } },
            initialReconnectDelayMs = 100,
            reconnectJitterRatio = 0.0,
            scope = backgroundScope,
        )
        val received = mutableListOf<String?>()
        val job = launch {
            client.subscribe(subParams("SubA"), emptyMap()).collect {
                @Suppress("UNCHECKED_CAST")
                received.add((it.data?.get("tick") as Map<String, Any?>)["v"] as String?)
            }
        }
        testScheduler.runCurrent()
        sessions[0].push("""{"type":"connection_ack"}""")
        testScheduler.runCurrent()
        sessions[0].push("""{"id":"1","type":"next","payload":{"data":{"tick":{"v":"a1"}}}}""")
        testScheduler.runCurrent()
        sessions[0].closeWith(1012, "service restart")
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        assertEquals(2, sessions.size, "1012 must reconnect")
        sessions[1].push("""{"type":"connection_ack"}""")
        testScheduler.runCurrent()
        sessions[1].push("""{"id":"1","type":"next","payload":{"data":{"tick":{"v":"a2"}}}}""")
        sessions[1].push("""{"id":"1","type":"complete"}""")
        testScheduler.runCurrent()
        job.join()
        assertEquals(listOf<String?>("a1", "a2"), received)
    }

    @Test
    fun ackThenImmediateDropExhaustsAttempts() = kotlinx.coroutines.test.runTest {
        var connects = 0
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ ->
                connects++
                // Acks, then the socket ends immediately with no
                // operation frame: not a healthy connection.
                FakeWsSession().also { it.push("""{"type":"connection_ack"}"""); it.drop() }
            },
            maxReconnectAttempts = 2,
            initialReconnectDelayMs = 100,
            reconnectJitterRatio = 0.0,
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        var failure: Throwable? = null
        val job = launch {
            try {
                client.subscribe(subParams("SubA"), emptyMap()).collect { }
            } catch (e: Throwable) {
                failure = e
            }
        }
        testScheduler.advanceUntilIdle()
        job.join()
        assertEquals(3, connects, "initial + 2 reconnects, then exhausted")
        assertTrue(failure is GraphQLWsConnectionException)
        assertTrue(failure!!.message!!.contains("exhausted"))
    }

    @Test
    fun healthyConnectionResetsAttemptCounter() = kotlinx.coroutines.test.runTest {
        val connectTimes = mutableListOf<Long>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ ->
                connectTimes.add(testScheduler.currentTime)
                FakeWsSession().also {
                    it.push("""{"type":"connection_ack"}""")
                    it.push("""{"id":"1","type":"next","payload":{"data":{"tick":{"v":"x"}}}}""")
                    it.drop()
                }
            },
            maxReconnectAttempts = 1,
            initialReconnectDelayMs = 100,
            reconnectJitterRatio = 0.0,
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        val job = launch {
            client.subscribe(subParams("SubA"), emptyMap()).collect { }
        }
        // Each connection delivers a frame before dropping, so the
        // counter resets and the single reconnect attempt never
        // exhausts: connects keep coming every initial delay.
        testScheduler.advanceTimeBy(350)
        testScheduler.runCurrent()
        assertEquals(listOf(0L, 100L, 200L, 300L), connectTimes)
        job.cancel()
        testScheduler.runCurrent()
    }

    @Test
    fun keepAlivePingPongTimeoutReconnects() = kotlinx.coroutines.test.runTest {
        val sessions = mutableListOf<FakeWsSession>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ -> FakeWsSession().also { sessions.add(it) } },
            initialReconnectDelayMs = 100,
            reconnectJitterRatio = 0.0,
            keepAlivePingIntervalMs = 1_000,
            pongTimeoutMs = 500,
            scope = backgroundScope,
        )
        val job = launch {
            client.subscribe(subParams("SubA"), emptyMap()).collect { }
        }
        testScheduler.runCurrent()
        sessions[0].push("""{"type":"connection_ack"}""")
        testScheduler.runCurrent()
        assertTrue(sessions[0].sent.none { it.contains("\"ping\"") })

        // Ping after the interval; no pong within the timeout drops
        // the socket and reconnects after backoff.
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertTrue(sessions[0].sent.any { it == """{"type":"ping"}""" })
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertTrue(sessions[0].closed, "pong timeout must close the socket")
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        assertEquals(2, sessions.size)

        // On the new socket a pong in time keeps the connection up.
        sessions[1].push("""{"type":"connection_ack"}""")
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertTrue(sessions[1].sent.any { it == """{"type":"ping"}""" })
        sessions[1].push("""{"type":"pong"}""")
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertTrue(!sessions[1].closed, "pong in time must keep the socket")
        assertEquals(2, sessions.size)

        sessions[1].push("""{"id":"1","type":"complete"}""")
        testScheduler.runCurrent()
        job.join()
    }

    @Test
    fun reconnectBackoffJitterStaysWithinRatioBounds() = kotlinx.coroutines.test.runTest {
        val connectTimes = mutableListOf<Long>()
        val client = GraphQLWsSubscriptionClient(
            url = "wss://api.example.com/graphql",
            connector = WebSocketConnector { _, _ ->
                connectTimes.add(testScheduler.currentTime)
                FakeWsSession().also { it.drop() }
            },
            connectionAckTimeoutMs = 0,
            maxReconnectAttempts = 5,
            initialReconnectDelayMs = 1_000,
            maxReconnectDelayMs = 1_000,
            reconnectBackoffMultiplier = 1.0,
            reconnectJitterRatio = 0.5,
            keepAlivePingIntervalMs = 0,
            scope = backgroundScope,
        )
        var failure: Throwable? = null
        val job = launch {
            try {
                client.subscribe(subParams("SubA"), emptyMap()).collect { }
            } catch (e: Throwable) {
                failure = e
            }
        }
        testScheduler.advanceUntilIdle()
        job.join()
        assertEquals(6, connectTimes.size)
        val gaps = connectTimes.zipWithNext { a, b -> b - a }
        assertTrue(
            gaps.all { it in 500..1_500 },
            "jittered gaps must stay within ±50% of 1000ms: $gaps",
        )
        assertTrue(failure is GraphQLWsConnectionException)
    }
}
