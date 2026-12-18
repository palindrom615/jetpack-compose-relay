package io.relaykotlin.network.okhttp

import io.relaykotlin.runtime.network.GraphQLJsonCodec
import io.relaykotlin.runtime.network.GraphQLResponse
import io.relaykotlin.runtime.network.GraphQLWsSubscriptionClient
import io.relaykotlin.runtime.network.HttpGraphQLNetwork
import io.relaykotlin.runtime.network.HttpTransport
import io.relaykotlin.runtime.network.MultipartIncrementalParser
import io.relaykotlin.runtime.network.Network
import io.relaykotlin.runtime.network.StreamFetchFunction
import io.relaykotlin.runtime.network.WebSocketConnector
import io.relaykotlin.runtime.network.WebSocketSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * OkHttp-backed [HttpTransport] for Android and JVM GraphQL HTTP POST requests.
 */
class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient(),
) : HttpTransport {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(jsonMediaType))
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            val respBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw RuntimeException("GraphQL HTTP ${resp.code}: $respBody")
            }
            respBody
        }
    }
}

/**
 * OkHttp-backed [WebSocketConnector] for `graphql-ws` subscriptions on Android and JVM.
 */
class OkHttpWebSocketConnector(
    private val client: OkHttpClient = OkHttpClient(),
) : WebSocketConnector {

    override suspend fun connect(url: String, headers: Map<String, String>): WebSocketSession {
        val incomingChannel = Channel<String>(Channel.UNLIMITED)
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val socket = client.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    incomingChannel.trySend(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    incomingChannel.close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    incomingChannel.close(t)
                }
            },
        )
        return object : WebSocketSession {
            override val incoming: Flow<String> = incomingChannel.receiveAsFlow()
            override suspend fun send(text: String) {
                socket.send(text)
            }
            override suspend fun close() {
                socket.close(1000, "done")
                incomingChannel.close()
            }
        }
    }
}

/**
 * 1-line factory creating a production [Network] backed by OkHttp for:
 * - Standard GraphQL HTTP POST
 * - `graphql-ws` WebSocket subscriptions (Android + JVM)
 * - `multipart/mixed` `@defer` / `@stream` incremental delivery
 */
object OkHttpRelayNetwork {
    fun create(
        url: String,
        wsUrl: String? = null,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = OkHttpClient(),
    ): Network {
        val transport = OkHttpTransport(client)
        val httpNet = HttpGraphQLNetwork.create(url, headers, transport)
        val subFn = wsUrl?.let {
            GraphQLWsSubscriptionClient(
                url = it,
                connector = OkHttpWebSocketConnector(client),
                headers = headers,
            ).asSubscribeFunction()
        }
        val streamFn = StreamFetchFunction { params, variables ->
            flow {
                val body = GraphQLJsonCodec.encodeRequest(params, variables)
                val raw = transport.post(
                    url,
                    mapOf(
                        "Content-Type" to "application/json",
                        "Accept" to "multipart/mixed; deferSpec=20220824, application/json",
                    ) + headers,
                    body,
                )
                if (raw.trimStart().startsWith("{")) {
                    emit(GraphQLJsonCodec.decodeResponse(raw))
                } else {
                    for (chunk in MultipartIncrementalParser.parse(raw)) {
                        emit(chunk)
                    }
                }
            }
        }
        return Network.create(
            fetchFn = httpNet::execute,
            subscribeFn = subFn,
            streamFetchFn = streamFn,
        )
    }
}
