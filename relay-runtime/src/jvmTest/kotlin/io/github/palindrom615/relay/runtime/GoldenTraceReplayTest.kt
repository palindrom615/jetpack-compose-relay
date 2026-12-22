package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.GraphQLError
import io.github.palindrom615.relay.runtime.network.GraphQLResponseException
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.RelayResult
import io.github.palindrom615.relay.runtime.query.RelayArtifactJson
import io.github.palindrom615.relay.runtime.store.Disposable
import io.github.palindrom615.relay.runtime.store.RecordSourceProxy
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Cross-language golden-trace replay (parity item 04c).
 *
 * `tools/golden-traces/generate-traces.js` executes scripted scenarios
 * against the official relay-runtime 21.0.1 using the real relay-compiler
 * artifacts and records canonicalized semantic outputs per step (normalized
 * store dump, reader/fragment snapshots, subscriber notification set,
 * availability, surfaced GraphQL error messages, operation result snapshot).
 * This test replays the same inputs through the Kotlin runtime and diffs
 * the same canonicalized outputs.
 *
 * Artifacts are loaded as fork-compiler `nodeJson` fixtures
 * (`src/jvmTest/resources/node-json`, parsed by [RelayArtifactJson];
 * parity with the official JS artifacts is asserted by the adapter's
 * `RelayArtifactJsonParityTest`), so this test needs only the runtime.
 *
 * Canonicalization mirrors the generator: sorted keys, `__fragmentOwner`
 * dropped, `__fragments` reduced to sorted names, deleted tombstone records
 * dropped, availability reduced to status, error delivery mechanism reduced
 * to messages, `client:local:<n>` roots renumbered per step. React
 * rendering/Suspense timing and object identity are out of scope.
 */
class GoldenTraceReplayTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val tracesDir: File get() = NodeJsonFixtures.goldenTracesDir

    @Test
    fun replayAllGoldenTraces() = runBlocking {
        val scenarios = json.parseToJsonElement(
            File(tracesDir, "scenarios.json").readText(),
        ).jsonObject.getValue("scenarios").jsonArray
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }

        val failures = mutableListOf<String>()
        for (name in scenarios) {
            val trace = json.parseToJsonElement(
                File(tracesDir, "traces/$name.json").readText(),
            ).jsonObject
            val scenarioFailures = replayScenario(name, trace)
            val known = trace["knownDivergence"]?.jsonObject
            if (known == null) {
                failures += scenarioFailures
            } else {
                // Known-divergence scenarios still replay every step;
                // only diffs matching the recorded allow-patterns are
                // tolerated, and at least one must still reproduce so
                // the marker cannot outlive the divergence.
                val allow = known.getValue("allow").jsonArray
                    .map { it.jsonPrimitive.content }
                val (tolerated, unexpected) = scenarioFailures.partition { failure ->
                    allow.any { failure.contains(it) }
                }
                failures += unexpected
                if (tolerated.isEmpty()) {
                    failures += "$name: known divergence no longer reproduces; " +
                        "remove the knownDivergence marker"
                }
            }
        }
        // JUnit console truncates assertion messages; print every
        // divergence so preflight/CI logs carry the full list.
        failures.forEach { println("GOLDEN-DIVERGENCE $it") }
        assertTrue(
            failures.isEmpty(),
            "Golden trace divergences (${failures.size}):\n" + failures.joinToString("\n"),
        )
    }

    private suspend fun replayScenario(name: String, trace: JsonObject): List<String> {
        val failures = mutableListOf<String>()
        var fetchHandler: suspend (String, Map<String, Any?>) -> GraphQLResponse =
            { op, _ -> error("unexpected fetch $op") }
        var subscribeHandler: (String, Map<String, Any?>) -> kotlinx.coroutines.flow.Flow<GraphQLResponse> =
            { _, _ -> flow {} }
        val network = Network.create(
            fetchFn = { params, variables -> fetchHandler(params.name, variables) },
            subscribeFn = { params, variables -> subscribeHandler(params.name, variables) },
        )
        val env = RelayEnvironment(
            network = network,
            // Mirror generate-traces.js: gcReleaseBufferSize 0 for
            // deterministic GC traces (library default is now 10).
            store = io.github.palindrom615.relay.runtime.store.RelayStore(
                gcReleaseBufferSize = trace["storeOptions"]?.jsonObject
                    ?.get("gcReleaseBufferSize")?.jsonPrimitive?.content?.toInt() ?: 0,
            ),
            relayResolvers = io.github.palindrom615.relay.runtime.store.RelayResolverRegistry()
                .register("User", "greeting", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    // Mirrors the JS fixture resolver in FixturesClient.js.
                    (dep?.get("name") as? String)?.let { "Hello, $it" }
                })
                // Mirrors FixturesClientEdges.js (loop6 L6-1 client edges).
                .register("User", "bestFriend", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    if (dep?.get("id") != null) mapOf("id" to "u2") else null
                })
                .register("User", "profile", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    (dep?.get("name") as? String)?.let {
                        mapOf(
                            "displayName" to it,
                            "score" to 7,
                            "friend" to mapOf("id" to "u2"),
                        )
                    }
                })
                .register("LocalProfile", "displayName", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("displayName")
                })
                .register("LocalProfile", "score", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("score")
                })
                .register("LocalProfile", "friend", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("friend")
                })
                .register("Query", "savedFilter", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { _, _ ->
                    mapOf("id" to "f1")
                })
                .register("SavedFilter", "__relay_model_instance", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    mapOf("id" to dep?.get("id"), "label" to "Filter ${dep?.get("id")}")
                })
                .register("SavedFilter", "label", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { dep, _ ->
                    (dep?.get("__relay_model_instance") as? Map<*, *>)?.get("label")
                })
                .register("SavedFilter", "owner", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { _, _ ->
                    mapOf("id" to "u1")
                })
                .register("Query", "profiles", io.github.palindrom615.relay.runtime.store.RelayResolverFunction { _, _ ->
                    listOf(
                        mapOf("displayName" to "P1", "score" to 1, "friend" to null),
                        null,
                        mapOf("displayName" to "P2", "score" to 2, "friend" to null),
                    )
                }),
        )
        val snapshots = linkedMapOf<String, SingularReaderSelector>()
        val subscriptions = mutableMapOf<String, Disposable>()
        val notifications = mutableSetOf<String>()
        val retained = mutableMapOf<String, Disposable>()
        val pending = mutableMapOf<String, PendingMutation>()
        val pendingSubscriptions = mutableMapOf<String, PendingSubscription>()
        val pendingQueries = mutableMapOf<String, PendingQuery>()
        val inFlightFetches = mutableMapOf<String, CompletableDeferred<GraphQLResponse>>()
        var networkFetchCount = 0
        val gcHolds = mutableMapOf<String, Disposable>()

        val steps = trace.getValue("steps").jsonArray
        for ((index, stepElement) in steps.withIndex()) {
            val step = stepElement.jsonObject
            val action = step.getValue("action").jsonObject
            notifications.clear()
            var availability: String? = null
            var error: JsonElement = JsonNull
            var result: JsonElement = JsonNull
            var subscriptionEvents: Int? = null

            when (val type = action.getValue("type").jsonPrimitive.content) {
                "check" -> {
                    val request = request(action.str("artifact"))
                    availability = env.store.check(
                        OperationDescriptor(request, action.variables()),
                    ).name.lowercase()
                }
                "execute" -> {
                    val request = request(action.str("artifact"))
                    val variables = action.variables()
                    val networkError = action["networkError"]?.jsonPrimitive?.content
                    if (networkError != null) {
                        fetchHandler = { _, _ -> throw RuntimeException(networkError) }
                    } else {
                        val payload = action.getValue("payload").jsonObject.toGraphQLResponse()
                        fetchHandler = { _, _ -> payload }
                    }
                    try {
                        val response = if (request.params.operationKind.name == "MUTATION") {
                            env.executeMutation(
                                request, variables,
                                optimisticResponse = action["optimisticResponse"]
                                    ?.toKotlinValue() as Map<String, Any?>?,
                                optimisticUpdater = action["optimisticUpdaterOps"]?.let { ops ->
                                    { proxy: RecordSourceProxy -> applyLocalOps(proxy, ops.jsonArray) }
                                },
                                updater = action["updaterOps"]?.let { ops ->
                                    { proxy: RecordSourceProxy, _: Map<String, Any?>? ->
                                        applyLocalOps(proxy, ops.jsonArray)
                                    }
                                },
                            )
                        } else {
                            env.execute(request, variables)
                        }
                        // DELIVER (default since loop6 L6-10): partial-data
                        // errors arrive on the response, not as a throw.
                        // generate-traces.js canonicalizes response.errors
                        // to the same surfaced messages.
                        response.errors?.takeIf { it.isNotEmpty() }?.let { errors ->
                            error = errorJson(errors.map { it.message })
                        }
                        result = resultSnapshot(
                            env, request, variables,
                            localRoot = request.params.operationKind.name == "MUTATION",
                        )
                    } catch (e: GraphQLResponseException) {
                        error = errorJson(e.errors.map { it.message })
                        result = resultSnapshot(
                            env, request, variables,
                            localRoot = request.params.operationKind.name == "MUTATION",
                        )
                    } catch (e: Exception) {
                        error = errorJson(listOf(e.message ?: e.toString()))
                    }
                }
                "beginMutation" -> {
                    val request = request(action.str("artifact"))
                    val variables = action.variables()
                    val deferred = CompletableDeferred<GraphQLResponse>()
                    fetchHandler = { _, _ -> deferred.await() }
                    var failure: Throwable? = null
                    var response: GraphQLResponse? = null
                    val job = CoroutineScope(Dispatchers.Unconfined + Job()).launch {
                        try {
                            response = env.executeMutation(
                                request = request,
                                variables = variables,
                                optimisticResponse = action["optimisticResponse"]
                                    ?.toKotlinValue() as Map<String, Any?>?,
                                optimisticUpdater = action["optimisticUpdaterOps"]?.let { ops ->
                                    { proxy: RecordSourceProxy -> applyLocalOps(proxy, ops.jsonArray) }
                                },
                                updater = action["updaterOps"]?.let { ops ->
                                    { proxy: RecordSourceProxy, _: Map<String, Any?>? ->
                                        applyLocalOps(proxy, ops.jsonArray)
                                    }
                                },
                            )
                        } catch (t: Throwable) {
                            failure = t
                        }
                    }
                    pending[action.str("id")] = PendingMutation(
                        deferred, job, request, variables, { failure }, { response },
                        // Capture this mutation's local root now: with
                        // overlapping mutations the newest root at resolve
                        // time may belong to a later mutation.
                        localRoot = newestLocalRoot(env),
                    )
                }
                "resolveMutation" -> {
                    val mutation = pending.remove(action.str("id"))
                        ?: error("no pending mutation ${action.str("id")}")
                    val networkError = action["networkError"]?.jsonPrimitive?.content
                    if (networkError != null) {
                        mutation.deferred.completeExceptionally(RuntimeException(networkError))
                    } else {
                        mutation.deferred.complete(
                            action.getValue("payload").jsonObject.toGraphQLResponse(),
                        )
                    }
                    mutation.job.join()
                    when (val failure = mutation.failure()) {
                        is GraphQLResponseException ->
                            error = errorJson(failure.errors.map { it.message })
                        // DELIVER: onCompleted(response, errors) in the JS
                        // generator surfaces response.errors as messages.
                        null -> mutation.response()?.errors
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { errors -> error = errorJson(errors.map { it.message }) }
                        else -> error = errorJson(listOf(failure.message ?: failure.toString()))
                    }
                    // Network error: JS onError delivers no response, so
                    // the recorded result is null, not a store snapshot.
                    result = if (mutation.failure() != null &&
                        mutation.failure() !is GraphQLResponseException
                    ) {
                        JsonNull
                    } else {
                        resultSnapshot(
                            env, mutation.request, mutation.variables,
                            localRoot = true, rootOverride = mutation.localRoot,
                        )
                    }
                }
                "subscribe" -> {
                    val fragment = fragment(action.str("artifact"))
                    val selector = SingularReaderSelector(
                        dataID = action.str("recordId"),
                        node = fragment,
                        variables = action.variables(),
                    )
                    snapshots[action.str("id")] = selector
                    val id = action.str("id")
                    subscriptions[id] =
                        env.store.subscribe(env.store.lookup(selector)) { notifications.add(id) }
                }
                "unsubscribe" -> subscriptions.remove(action.str("id"))?.dispose()
                "localUpdate" -> env.commitUpdate { proxy ->
                    applyLocalOps(proxy, action.getValue("ops").jsonArray)
                }
                "connectionOps" -> env.commitUpdate { proxy ->
                    for (opElement in action.getValue("ops").jsonArray) {
                        val op = opElement.jsonObject
                        val parent = proxy.get(op.str("parentId"))!!
                        val connection = ConnectionHandler.getConnection(
                            parent, op.str("connectionKey"),
                        )!!
                        when (op.str("op")) {
                            "insertEdgeAfter", "insertEdgeBefore" -> {
                                val node = proxy.get(op.str("nodeId"))!!
                                val edge = ConnectionHandler.createEdge(
                                    proxy, connection, node, op.str("edgeType"),
                                )
                                val cursor = op["cursor"]?.takeUnless { it is JsonNull }
                                    ?.jsonPrimitive?.content
                                if (op.str("op") == "insertEdgeAfter") {
                                    ConnectionHandler.insertEdgeAfter(connection, edge, cursor)
                                } else {
                                    ConnectionHandler.insertEdgeBefore(connection, edge, cursor)
                                }
                            }
                            "deleteNode" ->
                                ConnectionHandler.deleteNode(connection, op.str("nodeId"))
                            else -> error("unknown connection op ${op.str("op")}")
                        }
                    }
                }
                "subscription" -> {
                    val request = request(action.str("artifact"))
                    val payloads = action.getValue("payloads").jsonArray
                        .map { it.jsonObject.toGraphQLResponse() }
                    val networkError = action["networkError"]?.jsonPrimitive?.content
                    subscribeHandler = { _, _ ->
                        flow {
                            for (payload in payloads) emit(payload)
                            if (networkError != null) throw RuntimeException(networkError)
                        }
                    }
                    subscriptionEvents = 0
                    val updater = action["updaterOps"]?.let { ops ->
                        { proxy: RecordSourceProxy, _: Map<String, Any?>? ->
                            applyLocalOps(proxy, ops.jsonArray)
                        }
                    }
                    try {
                        env.executeSubscription(request, action.variables(), updater).collect {
                            subscriptionEvents = (subscriptionEvents ?: 0) + 1
                        }
                    } catch (e: GraphQLResponseException) {
                        error = errorJson(e.errors.map { it.message })
                    } catch (e: Exception) {
                        error = errorJson(listOf(e.message ?: e.toString()))
                    }
                    if ((subscriptionEvents ?: 0) > 0) {
                        result = resultSnapshot(env, request, action.variables(), localRoot = true)
                    }
                }
                "beginSubscription" -> {
                    val request = request(action.str("artifact"))
                    val variables = action.variables()
                    val channel = Channel<SubscriptionSignal>(Channel.UNLIMITED)
                    subscribeHandler = { _, _ ->
                        flow {
                            for (sig in channel) {
                                when (sig) {
                                    is SubscriptionSignal.Next -> emit(sig.response)
                                    is SubscriptionSignal.Error -> throw RuntimeException(sig.message)
                                    SubscriptionSignal.Complete -> break
                                }
                            }
                        }
                    }
                    val sub = PendingSubscription(channel)
                    val updater = action["updaterOps"]?.let { ops ->
                        { proxy: RecordSourceProxy, _: Map<String, Any?>? ->
                            applyLocalOps(proxy, ops.jsonArray)
                        }
                    }
                    sub.job = CoroutineScope(Dispatchers.Unconfined + Job()).launch {
                        try {
                            env.executeSubscription(request, variables, updater).collect { response ->
                                sub.events++
                                response.errors?.takeIf { it.isNotEmpty() }?.let { errors ->
                                    sub.lastError = errorJson(errors.map { it.message })
                                }
                                sub.nextAck?.complete(Unit)
                            }
                        } catch (e: GraphQLResponseException) {
                            sub.lastError = errorJson(e.errors.map { it.message })
                            sub.nextAck?.complete(Unit)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            sub.lastError = errorJson(listOf(e.message ?: e.toString()))
                            sub.nextAck?.complete(Unit)
                        }
                    }
                    pendingSubscriptions[action.str("id")] = sub
                }
                "nextSubscription" -> {
                    val sub = pendingSubscriptions.getValue(action.str("id"))
                    val prevEvents = sub.events
                    sub.lastError = JsonNull
                    if (!sub.disposed) {
                        val ack = CompletableDeferred<Unit>()
                        sub.nextAck = ack
                        sub.channel.trySend(
                            SubscriptionSignal.Next(
                                action.getValue("payload").jsonObject.toGraphQLResponse(),
                            ),
                        )
                        ack.await()
                    } else {
                        sub.channel.trySend(
                            SubscriptionSignal.Next(
                                action.getValue("payload").jsonObject.toGraphQLResponse(),
                            ),
                        )
                    }
                    subscriptionEvents = sub.events - prevEvents
                    error = sub.lastError
                }
                "completeSubscription" -> {
                    val sub = pendingSubscriptions.remove(action.str("id"))!!
                    sub.channel.trySend(SubscriptionSignal.Complete)
                    sub.channel.close()
                    sub.job?.join()
                }
                "errorSubscription" -> {
                    val sub = pendingSubscriptions.remove(action.str("id"))!!
                    sub.lastError = JsonNull
                    sub.channel.trySend(SubscriptionSignal.Error(action.str("networkError")))
                    sub.channel.close()
                    sub.job?.join()
                    error = sub.lastError
                }
                "disposeSubscription" -> {
                    val sub = pendingSubscriptions.getValue(action.str("id"))
                    sub.disposed = true
                    sub.job?.cancel()
                    sub.job?.join()
                }
                "beginQuery" -> {
                    val request = request(action.str("artifact"))
                    val variables = action.variables()
                    val dedupKey = "${action.str("artifact")}:${action["variables"] ?: JsonObject(emptyMap())}"
                    fetchHandler = { _, _ ->
                        networkFetchCount++
                        val d = CompletableDeferred<GraphQLResponse>()
                        inFlightFetches[dedupKey] = d
                        d.await()
                    }
                    var failure: Throwable? = null
                    var response: GraphQLResponse? = null
                    val job = CoroutineScope(Dispatchers.Unconfined + Job()).launch {
                        try {
                            response = env.execute(request, variables)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            failure = t
                        }
                    }
                    pendingQueries[action.str("id")] = PendingQuery(
                        dedupKey = dedupKey,
                        job = job,
                        request = request,
                        variables = variables,
                        failure = { failure },
                        response = { response },
                    )
                    result = JsonObject(mapOf("networkFetches" to JsonPrimitive(networkFetchCount)))
                }
                "resolveQuery" -> {
                    val q = pendingQueries.remove(action.str("id"))
                        ?: error("no pending query ${action.str("id")}")
                    val d = inFlightFetches[q.dedupKey]
                    if (d != null && !d.isCompleted) {
                        val networkError = action["networkError"]?.jsonPrimitive?.content
                        if (networkError != null) {
                            d.completeExceptionally(RuntimeException(networkError))
                        } else {
                            d.complete(action.getValue("payload").jsonObject.toGraphQLResponse())
                        }
                    }
                    q.job.join()
                    when (val failure = q.failure()) {
                        is GraphQLResponseException ->
                            error = errorJson(failure.errors.map { it.message })
                        null -> q.response()?.errors
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { errors -> error = errorJson(errors.map { it.message }) }
                        else -> error = errorJson(listOf(failure.message ?: failure.toString()))
                    }
                    if (q.failure() == null || q.failure() is GraphQLResponseException) {
                        result = resultSnapshot(env, q.request, q.variables, localRoot = false)
                    }
                    if (pendingQueries.values.none { it.dedupKey == q.dedupKey }) {
                        inFlightFetches.remove(q.dedupKey)
                    }
                }
                "cancelQuery" -> {
                    val q = pendingQueries.remove(action.str("id"))
                    q?.job?.cancel()
                    q?.job?.join()
                }
                "checkOperationTracker" -> {
                    val request = request(action.str("artifact"))
                    val op = OperationDescriptor(request, action.variables())
                    result = JsonObject(
                        mapOf("isPending" to JsonPrimitive(env.operationTracker.isPending(op))),
                    )
                }
                "retain" -> {
                    val request = request(action.str("artifact"))
                    retained[action.str("id")] = env.store.retain(
                        OperationDescriptor(request, action.variables()),
                    )
                }
                "release" -> retained.remove(action.str("id"))?.dispose()
                // Generator gc step is scheduleGC(): an outstanding
                // holdGC defers it. Manual Kotlin gc() runs immediately
                // by design, so the replay models the scheduler deferral.
                "gc" -> if (gcHolds.isEmpty()) env.store.gc()
                // Batch2 vocabulary: disposing a pending mutation cancels
                // it (optimistic layer rolls back, no result delivered);
                // explicit GC holds pause collection across gc steps.
                "disposeMutation" -> {
                    val mutation = pending.remove(action.str("id"))
                    mutation?.job?.cancel()
                    mutation?.job?.join()
                }
                "holdGC" -> gcHolds[action.str("id")] = env.store.holdGC()
                "releaseGCHold" -> gcHolds.remove(action.str("id"))?.dispose()
                else -> fail("unknown action type $type")
            }

            val actual = renumberLocalIDs(
                JsonObject(
                    mapOf(
                        "store" to canonicalStore(env),
                        "snapshots" to JsonObject(
                            snapshots.entries.sortedBy { it.key }.associate { (id, selector) ->
                                id to try {
                                    val snap = env.store.lookup(selector)
                                    JsonObject(
                                        mapOf(
                                            "data" to canonicalizeData(snap.data),
                                            "isMissingData" to JsonPrimitive(snap.isMissingData),
                                        ),
                                    )
                                } catch (e: Exception) {
                                    // Mirrors generate-traces.js lookupError capture.
                                    JsonObject(
                                        mapOf(
                                            "data" to JsonNull,
                                            "isMissingData" to JsonPrimitive(true),
                                            "lookupError" to JsonPrimitive(true),
                                        ),
                                    )
                                }
                            },
                        ),
                        "notifications" to JsonArray(
                            notifications.sorted().map { JsonPrimitive(it) },
                        ),
                        "availability" to (availability?.let { JsonPrimitive(it) } ?: JsonNull),
                        "error" to error,
                        "result" to result,
                        "subscriptionEvents" to
                            (subscriptionEvents?.let { JsonPrimitive(it) } ?: JsonNull),
                    ),
                ),
            )
            val expected = step.getValue("outputs")
            val diffs = mutableListOf<String>()
            diffJson(expected, actual, "outputs", diffs)
            for (diff in diffs.take(10)) {
                failures += "$name step $index (${action.getValue("type").jsonPrimitive.content}): $diff"
            }
        }
        return failures
    }

    private fun applyLocalOps(proxy: RecordSourceProxy, ops: JsonArray) {
        for (opElement in ops) {
            val op = opElement.jsonObject
            when (op.str("op")) {
                "setValue" -> proxy.get(op.str("recordId"))
                    ?.setValue(op["value"]?.toKotlinValue(), op.str("field"))
                "createRecord" -> {
                    val record = proxy.create(op.str("recordId"), op.str("recordType"))
                    op["fields"]?.jsonObject?.forEach { (field, value) ->
                        record.setValue(value.toKotlinValue(), field)
                    }
                }
                "setLinkedRecord" -> {
                    val target = op["targetId"]?.takeUnless { it is JsonNull }
                        ?.jsonPrimitive?.content?.let { proxy.get(it) }
                    proxy.get(op.str("recordId"))
                        ?.setLinkedRecord(target, op.str("field"))
                }
                "deleteRecord" -> proxy.delete(op.str("recordId"))
                "invalidateRecord" -> proxy.get(op.str("recordId"))?.invalidateRecord()
                "invalidateStore" -> proxy.invalidateStore()
                else -> error("unknown local op ${op.str("op")}")
            }
        }
    }

    private class PendingMutation(
        val deferred: CompletableDeferred<GraphQLResponse>,
        val job: Job,
        val request: ConcreteRequest,
        val variables: Map<String, Any?>,
        val failure: () -> Throwable?,
        val response: () -> GraphQLResponse?,
        val localRoot: String?,
    )

    private sealed interface SubscriptionSignal {
        data class Next(val response: GraphQLResponse) : SubscriptionSignal
        data class Error(val message: String) : SubscriptionSignal
        data object Complete : SubscriptionSignal
    }

    private class PendingSubscription(
        val channel: Channel<SubscriptionSignal>,
        var job: Job? = null,
        var events: Int = 0,
        var lastError: JsonElement = JsonNull,
        var nextAck: CompletableDeferred<Unit>? = null,
        var disposed: Boolean = false,
    )

    private class PendingQuery(
        val dedupKey: String,
        val job: Job,
        val request: ConcreteRequest,
        val variables: Map<String, Any?>,
        val failure: () -> Throwable?,
        val response: () -> GraphQLResponse?,
    )

    private fun request(name: String): ConcreteRequest =
        RelayArtifactJson.parseRequest(NodeJsonFixtures.nodeJson(name))

    private fun fragment(name: String): ReaderFragment {
        // Fragment artifacts parse directly; request artifacts carry
        // their reader fragment. Dispatch on the root artifact kind.
        val nodeJson = NodeJsonFixtures.nodeJson(name)
        val kind = json.parseToJsonElement(nodeJson).jsonObject
            .getValue("kind").jsonPrimitive.content
        return when (kind) {
            "Fragment" -> RelayArtifactJson.parseFragment(nodeJson)
            "Request" -> RelayArtifactJson.parseRequest(nodeJson).fragment
            else -> error("artifact $name (kind $kind) has no reader fragment")
        }
    }

    private fun resultSnapshot(
        env: RelayEnvironment,
        request: ConcreteRequest,
        variables: Map<String, Any?>,
        localRoot: Boolean,
        rootOverride: String? = null,
    ): JsonElement {
        val rootID = rootOverride
            ?: if (localRoot) newestLocalRoot(env) ?: ROOT_ID else ROOT_ID
        return try {
            val snap = env.store.lookup(SingularReaderSelector(rootID, request.fragment, variables))
            JsonObject(
                mapOf(
                    "data" to canonicalizeData(snap.data),
                    "isMissingData" to JsonPrimitive(snap.isMissingData),
                ),
            )
        } catch (e: Exception) {
            JsonObject(
                mapOf(
                    "data" to JsonNull,
                    "isMissingData" to JsonPrimitive(true),
                    "lookupError" to JsonPrimitive(true),
                ),
            )
        }
    }

    private fun newestLocalRoot(env: RelayEnvironment): String? =
        env.store.getRecordSourceSnapshot().getRecordIDs()
            .filter { it.matches(Regex("""client:local:\d+""")) }
            .maxByOrNull { it.removePrefix("client:local:").toInt() }

    private fun canonicalStore(env: RelayEnvironment): JsonObject {
        val entries = env.store.getRecordSourceSnapshot().entries()
        val out = sortedMapOf<String, JsonElement>()
        for ((id, record) in entries) {
            if (record == null) continue // deleted tombstone
            val fields = sortedMapOf<String, JsonElement>()
            fields["__id"] = JsonPrimitive(id)
            fields["__typename"] = JsonPrimitive(record.typename)
            for ((key, value) in record.fields) {
                // $r:<field> weak refs are the Kotlin form of
                // relay-runtime's resolver-record links, dropped by the
                // JS canonicalizer as an implementation detail (loop6
                // L6-1). Strong client records carry the model instance
                // inline where JS keeps it in a resolver record; drop
                // it when the record has an id (weak records keep it,
                // matching the JS weak-model record shape).
                if (key.startsWith("\$r:")) continue
                // Invalidation epoch: see generate-traces.js canonicalStore.
                if (key == "__invalidated_at") continue
                if (key == "__relay_model_instance" &&
                    record.fields.containsKey("id")
                ) {
                    continue
                }
                fields[key] = when (value) {
                    is RecordValue.ScalarValue -> canonicalizeData(value.value)
                    is RecordValue.LinkedRecordRef ->
                        value.dataId?.let {
                            JsonObject(mapOf("__ref" to JsonPrimitive(it)))
                        } ?: JsonNull
                    is RecordValue.WeakLinkedRecordRef ->
                        value.dataId?.let {
                            JsonObject(mapOf("__weakRef" to JsonPrimitive(it)))
                        } ?: JsonNull
                    is RecordValue.LinkedRecordListRef -> JsonObject(
                        mapOf(
                            "__refs" to JsonArray(
                                value.dataIds.map { it?.let { id -> JsonPrimitive(id) } ?: JsonNull },
                            ),
                        ),
                    )
                    is RecordValue.WeakLinkedRecordListRef -> JsonObject(
                        mapOf(
                            "__weakRefs" to JsonArray(
                                value.dataIds.map { it?.let { id -> JsonPrimitive(id) } ?: JsonNull },
                            ),
                        ),
                    )
                }
            }
            out[id] = JsonObject(fields)
        }
        return JsonObject(out)
    }

    private fun canonicalizeData(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Int -> JsonPrimitive(value.toLong())
        is Long -> JsonPrimitive(value)
        is Double -> if (value % 1.0 == 0.0) JsonPrimitive(value.toLong()) else JsonPrimitive(value)
        is Number -> JsonPrimitive(value.toLong())
        is List<*> -> JsonArray(value.map { canonicalizeData(it) })
        // @catch(to: RESULT) values: JS relay-runtime 21.0.1 produces
        // {ok: true, value} / {ok: false, errors: [{}]} (opaque empty
        // objects per field error).
        is RelayResult.Ok<*> -> JsonObject(
            mapOf("ok" to JsonPrimitive(true), "value" to canonicalizeData(value.value)),
        )
        is RelayResult.Err -> JsonObject(
            mapOf(
                "ok" to JsonPrimitive(false),
                "errors" to JsonArray(value.errors.map { JsonObject(emptyMap()) }),
            ),
        )
        is Map<*, *> -> JsonObject(
            value.entries
                .filter { it.key.toString() != "__fragmentOwner" && it.key.toString() != "__clientEdgeTraversalPath" }
                .sortedBy { it.key.toString() }
                .associate { (key, v) ->
                    val k = key.toString()
                    k to if (k == "__fragments" && v is Map<*, *>) {
                        JsonArray(v.keys.map { it.toString() }.sorted().map { JsonPrimitive(it) })
                    } else {
                        canonicalizeData(v)
                    }
                },
        )
        else -> JsonPrimitive(value.toString())
    }

    private fun errorJson(messages: List<String>): JsonElement =
        JsonObject(mapOf("messages" to JsonArray(messages.map { JsonPrimitive(it) })))

    private fun renumberLocalIDs(outputs: JsonElement): JsonElement {
        val suffixes = sortedSetOf<Int>()
        fun collect(element: JsonElement) {
            when (element) {
                is JsonPrimitive -> element.contentOrNull
                    ?.let { LOCAL_ID.find(it) }
                    ?.let { suffixes.add(it.groupValues[1].toInt()) }
                is JsonArray -> element.forEach(::collect)
                is JsonObject -> element.forEach { (key, value) ->
                    LOCAL_ID.find(key)?.let { suffixes.add(it.groupValues[1].toInt()) }
                    collect(value)
                }
                else -> Unit
            }
        }
        collect(outputs)
        val mapping = suffixes.withIndex().associate { (index, suffix) -> suffix to index }
        fun rewriteString(value: String): String =
            value.replace(LOCAL_ID_PREFIX) { match ->
                "client:local:${mapping.getValue(match.groupValues[1].toInt())}"
            }
        fun rewrite(element: JsonElement): JsonElement = when (element) {
            is JsonPrimitive ->
                if (element.isString) JsonPrimitive(rewriteString(element.content)) else element
            is JsonArray -> JsonArray(element.map(::rewrite))
            is JsonObject -> JsonObject(
                element.entries.associate { (key, value) -> rewriteString(key) to rewrite(value) },
            )
            else -> element
        }
        return rewrite(outputs)
    }

    private fun diffJson(
        expected: JsonElement,
        actual: JsonElement,
        path: String,
        diffs: MutableList<String>,
    ) {
        if (diffs.size >= 25) return
        when {
            expected is JsonObject && actual is JsonObject -> {
                for (key in (expected.keys + actual.keys).sorted()) {
                    val e = expected[key]
                    val a = actual[key]
                    if (e == null || a == null) {
                        diffs += "$path.$key expected=${e?.let { truncate(it) }} actual=${a?.let { truncate(it) }}"
                    } else {
                        diffJson(e, a, "$path.$key", diffs)
                    }
                }
            }
            expected is JsonArray && actual is JsonArray -> {
                if (expected.size != actual.size) {
                    diffs += "$path size expected=${expected.size} actual=${actual.size} " +
                        "expected=${truncate(expected)} actual=${truncate(actual)}"
                } else {
                    for (i in expected.indices) diffJson(expected[i], actual[i], "$path[$i]", diffs)
                }
            }
            !jsonEquals(expected, actual) ->
                diffs += "$path expected=${truncate(expected)} actual=${truncate(actual)}"
        }
    }

    private fun jsonEquals(a: JsonElement, b: JsonElement): Boolean {
        if (a is JsonPrimitive && b is JsonPrimitive) {
            val aNum = a.doubleOrNull
            val bNum = b.doubleOrNull
            if (aNum != null && bNum != null && !a.isString && !b.isString) return aNum == bNum
            return a.contentOrNull == b.contentOrNull && a.isString == b.isString
        }
        return a == b
    }

    private fun truncate(element: JsonElement): String {
        val text = element.toString()
        return if (text.length > 240) text.substring(0, 240) + "…" else text
    }

    private fun JsonObject.str(key: String): String =
        getValue(key).jsonPrimitive.content

    private fun JsonObject.variables(): Map<String, Any?> =
        this["variables"]?.jsonObject?.mapValues { (_, v) -> v.toKotlinValue() } ?: emptyMap()

    private fun JsonObject.toGraphQLResponse(): GraphQLResponse = GraphQLResponse(
        data = this["data"]?.takeUnless { it is JsonNull }?.toKotlinValue() as Map<String, Any?>?,
        errors = this["errors"]?.jsonArray?.map { errorElement ->
            val error = errorElement.jsonObject
            GraphQLError(
                message = error.getValue("message").jsonPrimitive.content,
                path = error["path"]?.jsonArray?.mapNotNull { it.toKotlinValue() },
            )
        },
    )

    private fun JsonElement.toKotlinValue(): Any? = when (this) {
        is JsonNull -> null
        is JsonObject -> mapValues { (_, v) -> v.toKotlinValue() }
        is JsonArray -> map { it.toKotlinValue() }
        is JsonPrimitive -> when {
            isString -> content
            booleanOrNull != null -> booleanOrNull
            longOrNull != null -> {
                val long = longOrNull!!
                if (long in Int.MIN_VALUE..Int.MAX_VALUE) long.toInt() else long
            }
            else -> doubleOrNull
        }
    }

    private companion object {
        val LOCAL_ID = Regex("""^client:local:(\d+)(?::|$)""")
        val LOCAL_ID_PREFIX = Regex("""^client:local:(\d+)""")
    }
}
