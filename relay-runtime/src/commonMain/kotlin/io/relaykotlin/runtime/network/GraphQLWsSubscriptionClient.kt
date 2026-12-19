package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.query.RequestParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

interface WebSocketSession {
    val incoming: Flow<String>
    suspend fun send(text: String)
    suspend fun close()
}

fun interface WebSocketConnector {
    suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession
}

/**
 * Standard `graphql-ws` (`graphql-transport-ws`) subscription client returning a [SubscribeFunction]
 * compatible with [Network] and `useSubscription`.
 */
class GraphQLWsSubscriptionClient(
    private val url: String,
    private val connector: WebSocketConnector,
    private val headers: Map<String, String> = emptyMap(),
    /** Evaluated at connect time (dynamic auth), merged over [headers]. */
    private val headerProvider: (suspend () -> Map<String, String>)? = null,
    private val persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var nextOpId = 1

    fun asSubscribeFunction(): SubscribeFunction = SubscribeFunction { params, variables ->
        subscribe(params, variables)
    }

    fun subscribe(
        params: RequestParameters,
        variables: Map<String, Any?>,
    ): Flow<GraphQLResponse> = flow {
        val opId = (nextOpId++).toString()
        val session = connector.connect(
            url,
            mapOf("Sec-WebSocket-Protocol" to "graphql-transport-ws") + headers +
                (headerProvider?.invoke() ?: emptyMap()),
        )
        var subscribed = false
        try {
            session.send("""{"type":"connection_init"}""")
            session.incoming.collect { frame ->
                val obj = json.parseToJsonElement(frame).jsonObject
                val type = obj["type"]?.jsonPrimitive?.content ?: return@collect
                when (type) {
                    "connection_ack" -> {
                        if (!subscribed) {
                            subscribed = true
                            val payloadJson = GraphQLJsonCodec.encodeRequest(params, variables, persistedQueryMode)
                            session.send("""{"id":"$opId","type":"subscribe","payload":$payloadJson}""")
                        }
                    }
                    "ping" -> {
                        session.send("""{"type":"pong"}""")
                    }
                    "next" -> {
                        if (obj["id"]?.jsonPrimitive?.content == opId) {
                            val payloadObj = obj["payload"]?.jsonObject
                            if (payloadObj != null) {
                                emit(GraphQLJsonCodec.decodeResponse(payloadObj.toString()))
                            }
                        }
                    }
                    "error" -> {
                        if (obj["id"]?.jsonPrimitive?.content == opId) {
                            throw RuntimeException("GraphQL-WS subscription error: ${obj["payload"]}")
                        }
                    }
                    "complete" -> {
                        if (obj["id"]?.jsonPrimitive?.content == opId) {
                            session.close()
                        }
                    }
                }
            }
        } finally {
            if (subscribed) {
                runCatching { session.send("""{"id":"$opId","type":"complete"}""") }
            }
            runCatching { session.close() }
        }
    }
}
