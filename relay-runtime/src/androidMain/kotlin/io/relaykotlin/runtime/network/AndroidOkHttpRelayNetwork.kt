package io.relaykotlin.runtime.network

import okhttp3.OkHttpClient

/**
 * Android counterpart of `OkHttpRelayNetwork.create`
 * (`relay-network-okhttp`, a JVM artifact): 1-line factory creating a
 * production [Network] backed by OkHttp for GraphQL HTTP (GET for
 * queries, opt-in batching, multipart upload), `graphql-ws`
 * subscriptions via [AndroidOkHttpWebSocketConnector], and
 * `multipart/mixed` `@defer` / `@stream` incremental delivery
 * (loop5 L5-4).
 *
 * [headerProvider] is evaluated per HTTP request and per WebSocket
 * connect (dynamic auth). See [HttpGraphQLNetwork.create] for the
 * GET/batch/upload/persisted-query decisions and
 * [GraphQLWsSubscriptionClient] for the subscription options.
 */
public object AndroidOkHttpRelayNetwork {
    public fun create(
        url: String,
        wsUrl: String? = null,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = OkHttpClient(),
        headerProvider: (suspend () -> Map<String, String>)? = null,
        persistedQueryMode: PersistedQueryMode = PersistedQueryMode.DOC_ID_ONLY,
        getForQueries: Boolean = false,
        batchWindowMs: Long = 0,
        maxBatchSize: Int = 10,
        connectionParams: Map<String, Any?> = emptyMap(),
        connectionParamsProvider: (suspend () -> Map<String, Any?>)? = null,
        connectionAckTimeoutMs: Long = 10_000,
        maxReconnectAttempts: Int = 5,
        initialReconnectDelayMs: Long = 1_000,
        maxReconnectDelayMs: Long = 30_000,
        keepAlivePingIntervalMs: Long = 30_000,
        pongTimeoutMs: Long = 10_000,
        reconnectJitterRatio: Double = 0.2,
        minConnectionLifetimeMs: Long = 10_000,
        fatalCloseCodes: Set<Int> = setOf(4401, 4403),
        /** Single-flight 401 auth refresh hook; see [HttpGraphQLNetwork.create]. */
        authRefresh: (suspend () -> Unit)? = null,
        /** Opt-in 429/5xx retry; null (default) disables it. */
        retryPolicy: HttpRetryPolicy? = null,
    ): Network {
        val httpNet = HttpGraphQLNetwork.create(
            url = url,
            headers = headers,
            transport = AndroidOkHttpTransport(client),
            headerProvider = headerProvider,
            persistedQueryMode = persistedQueryMode,
            getForQueries = getForQueries,
            batchWindowMs = batchWindowMs,
            maxBatchSize = maxBatchSize,
            incrementalMultipart = true,
            authRefresh = authRefresh,
            retryPolicy = retryPolicy,
        )
        val subFn = wsUrl?.let {
            GraphQLWsSubscriptionClient(
                url = it,
                connector = AndroidOkHttpWebSocketConnector(client),
                headers = headers,
                headerProvider = headerProvider,
                persistedQueryMode = persistedQueryMode,
                connectionParams = connectionParams,
                connectionParamsProvider = connectionParamsProvider,
                connectionAckTimeoutMs = connectionAckTimeoutMs,
                maxReconnectAttempts = maxReconnectAttempts,
                initialReconnectDelayMs = initialReconnectDelayMs,
                maxReconnectDelayMs = maxReconnectDelayMs,
                keepAlivePingIntervalMs = keepAlivePingIntervalMs,
                pongTimeoutMs = pongTimeoutMs,
                reconnectJitterRatio = reconnectJitterRatio,
                minConnectionLifetimeMs = minConnectionLifetimeMs,
                fatalCloseCodes = fatalCloseCodes,
            ).asSubscribeFunction()
        }
        return httpNet.withSubscribeFunction(subFn)
    }
}
