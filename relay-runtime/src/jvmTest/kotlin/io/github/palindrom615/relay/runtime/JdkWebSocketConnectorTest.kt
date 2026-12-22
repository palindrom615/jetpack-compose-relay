package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.network.GraphQLWsSubscriptionClient
import io.github.palindrom615.relay.runtime.network.JdkWebSocketConnector
import io.github.palindrom615.relay.runtime.network.Network
import kotlin.test.Test
import kotlin.test.assertNotNull

class JdkWebSocketConnectorTest {

    @Test
    fun createsGraphQLWsSubscriptionClientBackedByJdkWebSocketConnector() {
        val connector = JdkWebSocketConnector()
        val wsClient = GraphQLWsSubscriptionClient(
            url = "wss://example.com/graphql",
            connector = connector,
            headers = mapOf("Authorization" to "Bearer token"),
        )
        val network = Network.create(
            fetchFn = { _, _ -> error("unused") },
            subscribeFn = wsClient.asSubscribeFunction(),
        )
        assertNotNull(network)
    }
}
