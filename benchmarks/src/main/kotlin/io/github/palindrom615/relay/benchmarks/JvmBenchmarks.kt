package io.github.palindrom615.relay.benchmarks

import io.github.palindrom615.relay.runtime.RelayInternalApi
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.handlers.ConnectionHandler
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.HandleFieldPayload
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.OptimisticUpdate
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * JVM benchmark suite (parity item 27). Run via `benchmarks/run-jvm.sh`
 * (kotlinc + JDK, no Gradle) or `./gradlew :benchmarks:runBenchmarks`.
 *
 * Options: `--quick` (smoke run, fewer samples/reps), `--filter=<regex>`,
 * `--json=<path>`, `--markdown=<path>`, `--list`.
 */

private fun normalizePublishSpec(
    name: String,
    operation: io.github.palindrom615.relay.runtime.query.NormalizationOperation,
    payload: Map<String, Any?>,
    variables: Map<String, Any?> = emptyMap(),
    innerReps: Int,
): BenchSpec {
    val (records, fields) = probeCounts(operation, payload, variables)
    return BenchSpec(name, records, fields, warmupSamples = 10, samples = 25, innerReps) {
        val op: () -> Long = {
            val store = RelayStore()
            val result = RelayResponseNormalizer(RecordSource())
                .normalize(operation, variables, payload)
            store.publish(result.recordSource)
            Blackhole.retained = store
            result.recordSource.size().toLong()
        }
        op
    }
}

private fun connectionSpec(existing: Int, page: Int): BenchSpec {
    val fixture = ConnectionFixture(existing, page)
    val records = fixture.records.size
    val fields = fixture.records.values.sumOf { it?.fields?.size ?: 0 }
    val args = mutableMapOf<String, Any?>("first" to page)
    fixture.afterCursor?.let { args["after"] = it }
    fun merge(store: RelayStore) {
        store.commitUpdate { proxy ->
            ConnectionHandler.update(
                proxy,
                HandleFieldPayload(
                    dataID = ROOT_ID,
                    fieldKey = "feed",
                    handleKey = "__Feed_feed_connection",
                    handle = "connection",
                    args = args,
                    filters = null,
                ),
            )
        }
    }
    // Correctness check once, outside the timed region: verifying the
    // merged edge count inside the operation would add an O(edges)
    // reader traversal that dwarfs the merge itself at 10k edges.
    run {
        val verifyStore = fixture.newStore()
        merge(verifyStore)
        val connection = verifyStore.lookup(
            SingularReaderSelector(
                ROOT_ID,
                io.github.palindrom615.relay.runtime.query.ReaderFragment(
                    name = "BenchConnectionCount",
                    type = "Query",
                    selections = listOf(
                        io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField(
                            name = "__Feed_feed_connection",
                            storageKey = "__Feed_feed_connection",
                            concreteType = "PostConnection",
                            selections = listOf(
                                io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField(
                                    name = "edges",
                                    storageKey = "edges",
                                    plural = true,
                                    concreteType = "PostEdge",
                                    selections = listOf(
                                        io.github.palindrom615.relay.runtime.query.ReaderSelection
                                            .ScalarField("cursor", storageKey = "cursor"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val edges = ((connection.data?.get("__Feed_feed_connection") as? Map<String, Any?>)
            ?.get("edges") as? List<*>)?.size ?: -1
        check(edges == existing + page) {
            "connection merge produced $edges edges, expected ${existing + page}"
        }
    }
    return BenchSpec(
        name = "connection-merge-existing$existing-page$page",
        records = records,
        fields = fields,
        warmupSamples = 8,
        samples = 21,
        innerReps = 1,
    ) {
        // Fresh store per sample (deep-copied fixture records), untimed.
        val store = fixture.newStore()
        val op: () -> Long = {
            merge(store)
            (existing + page).toLong()
        }
        op
    }
}

private fun toggleSource(ids: List<String>, value: Int): RecordSource {
    val records = ids.associateWith { id ->
        Record(
            id, "Post",
            mutableMapOf("likeCount" to RecordValue.ScalarValue(value)),
        )
    }
    return RecordSource(records)
}

@OptIn(RelayInternalApi::class)
fun benchmarkSpecs(): List<BenchSpec> {
    val specs = mutableListOf<BenchSpec>()

    // --- Normalize + publish: flat list at four scales ---
    for ((count, inner) in listOf(10 to 500, 100 to 100, 1_000 to 20, 10_000 to 3)) {
        specs += normalizePublishSpec(
            "normalize-publish-flat-$count", flatOperation(), flatPayload(count),
            innerReps = inner,
        )
    }

    // --- Normalize + publish: nested feed, argument-heavy ---
    specs += normalizePublishSpec(
        "normalize-publish-nested-feed-100",
        nestedFeedOperation(), nestedFeedPayload(edges = 100, commentsPerPost = 5),
        innerReps = 20,
    )
    specs += normalizePublishSpec(
        "normalize-publish-argument-heavy",
        argumentHeavyOperation(), argumentHeavyPayload(), argVariables,
        innerReps = 50,
    )

    // --- JSON decode + normalize + publish (the item-25 hot path) ---
    run {
        val jsonText = flatJsonText(1_000)
        val (records, fields) = probeCounts(flatOperation(), flatPayload(1_000))
        specs += BenchSpec(
            "json-decode-normalize-publish-1000", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 10,
        ) {
            val operation = flatOperation()
            val op: () -> Long = {
                // Tree path explicitly: decodeResponse(String) now carries
                // raw text for streaming normalization (loop4 L4-2).
                val response = GraphQLJsonCodec.decodeResponse(
                    Json.parseToJsonElement(jsonText).jsonObject,
                )
                val store = RelayStore()
                val result = RelayResponseNormalizer(RecordSource())
                    .normalize(operation, emptyMap(), response.dataJson!!)
                store.publish(result.recordSource)
                Blackhole.retained = store
                result.recordSource.size().toLong()
            }
            op
        }
        specs += BenchSpec(
            "json-stream-normalize-publish-1000", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 10,
        ) {
            val operation = flatOperation()
            val op: () -> Long = {
                val store = RelayStore()
                val result = io.github.palindrom615.relay.runtime.store.StreamingJsonNormalizer(RecordSource())
                    .normalizeResponseJson(operation, emptyMap(), jsonText)
                store.publish(result.recordSource)
                Blackhole.retained = store
                result.recordSource.size().toLong()
            }
            op
        }
    }

    // --- Full environment execute (Kotlin-only): quantifies the
    // environment layer (retain, operation tracker, dedup, coroutine +
    // normalization-dispatcher hop, fake network) on top of
    // normalize+publish, which is the closest Kotlin equivalent of the
    // Node side's commitPayload operation execution.
    run {
        val payload = flatPayload(1_000)
        val request = ConcreteRequest(
            params = RequestParameters("BenchFlatQuery", OperationKind.QUERY),
            operation = flatOperation(),
            fragment = flatReaderFragment(),
        )
        val (records, fields) = probeCounts(flatOperation(), payload)
        specs += BenchSpec(
            "environment-execute-flat-1000", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 10,
            // Normalization runs on Dispatchers.Default, so benchmark-
            // thread allocation would under-report; see BenchSpec.
            allocMeaningful = false,
            setup = {
            val op: () -> Long = {
                val environment = RelayEnvironment(
                    Network.create(fetchFn = { _, _ -> GraphQLResponse(data = payload) }),
                    RelayStore(),
                )
                runBlocking { environment.execute(request) }
                Blackhole.retained = environment
                records.toLong()
            }
            op
            },
        )
    }

    // --- Fragment reads: small / large / argument-heavy ---
    run {
        val store = storeWithPayload(postAuthorOperation(), postAuthorPayload())
        val selector = SingularReaderSelector("post:0", postAuthorReaderFragment())
        specs += BenchSpec(
            "fragment-read-small", records = 2, fields = 6,
            warmupSamples = 10, samples = 25, innerReps = 2_000,
        ) {
            val op: () -> Long = {
                val snapshot = store.lookup(selector)
                snapshot.seenRecords.size.toLong() +
                    ((snapshot.data?.get("likeCount") as? Int) ?: -1)
            }
            op
        }
    }
    run {
        val store = storeWithPayload(flatOperation(), flatPayload(1_000))
        val selector = SingularReaderSelector(ROOT_ID, flatReaderFragment())
        val (records, fields) = probeCounts(flatOperation(), flatPayload(1_000))
        specs += BenchSpec(
            "fragment-read-large-1000", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 50,
        ) {
            val op: () -> Long = {
                val snapshot = store.lookup(selector)
                @Suppress("UNCHECKED_CAST")
                val posts = snapshot.data?.get("posts") as? List<*>
                (posts?.size ?: -1).toLong() + snapshot.seenRecords.size
            }
            op
        }
    }
    run {
        val store = storeWithPayload(
            argumentHeavyOperation(), argumentHeavyPayload(), argVariables,
        )
        val selector = SingularReaderSelector(
            ROOT_ID, argumentHeavyReaderFragment(), argVariables,
        )
        val (records, fields) = probeCounts(
            argumentHeavyOperation(), argumentHeavyPayload(), argVariables,
        )
        specs += BenchSpec(
            "fragment-read-argument-heavy", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 100,
        ) {
            val op: () -> Long = {
                val snapshot = store.lookup(selector)
                @Suppress("UNCHECKED_CAST")
                val items = snapshot.data?.get("items") as? List<*>
                (items?.size ?: -1).toLong() + snapshot.seenRecords.size
            }
            op
        }
    }

    // --- Publish: no-change / one-field-in-1000 / single-record delta ---
    run {
        val payload = flatPayload(1_000)
        val store = storeWithPayload(flatOperation(), payload)
        val identical = RelayResponseNormalizer(RecordSource())
            .normalize(flatOperation(), emptyMap(), payload).recordSource
        val (records, fields) = probeCounts(flatOperation(), payload)
        specs += BenchSpec(
            "publish-nochange-1000", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 20,
        ) {
            val op: () -> Long = {
                store.publish(identical)
                identical.size().toLong()
            }
            op
        }
        // Same 1000-record source with one field of one record changed;
        // alternate two variants so every publish really changes it.
        val variantA = RelayResponseNormalizer(RecordSource())
            .normalize(flatOperation(), emptyMap(), payload).recordSource
        val changedPayload = flatPayload(1_000).toMutableMap()
        @Suppress("UNCHECKED_CAST")
        val changedPosts = (changedPayload["posts"] as List<Map<String, Any?>>)
            .mapIndexed { index, post ->
                if (index == 0) post + ("likeCount" to 999_999) else post
            }
        changedPayload["posts"] = changedPosts
        val variantB = RelayResponseNormalizer(RecordSource())
            .normalize(flatOperation(), emptyMap(), changedPayload).recordSource
        var toggle = false
        specs += BenchSpec(
            "publish-onefield-in-1000", records, fields,
            warmupSamples = 10, samples = 25, innerReps = 20,
        ) {
            val op: () -> Long = {
                toggle = !toggle
                store.publish(if (toggle) variantB else variantA)
                1L
            }
            op
        }
        var singleToggle = false
        val singleA = toggleSource(listOf("post:0"), 1)
        val singleB = toggleSource(listOf("post:0"), 2)
        specs += BenchSpec(
            "publish-single-record", records = 1, fields = 1,
            warmupSamples = 10, samples = 25, innerReps = 500,
        ) {
            val op: () -> Long = {
                singleToggle = !singleToggle
                store.publish(if (singleToggle) singleA else singleB)
                1L
            }
            op
        }
    }

    // --- Subscriber notification: 1 of 1000, 100 of 1000 ---
    for ((changed, inner) in listOf(1 to 200, 100 to 50)) {
        val store = storeWithPayload(flatOperation(), flatPayload(1_000))
        var notifications = 0L
        for (i in 0 until 1_000) {
            val snapshot = store.lookup(
                SingularReaderSelector("post:$i", postReaderFragment()),
            )
            store.subscribe(snapshot) { notifications++ }
        }
        val changedIDs = (0 until changed).map { "post:$it" }
        val sourceA = toggleSource(changedIDs, 100_000)
        val sourceB = toggleSource(changedIDs, 200_000)
        var toggle = false
        specs += BenchSpec(
            "notify-$changed-of-1000-subscribers",
            records = changed, fields = changed,
            warmupSamples = 10, samples = 25, innerReps = inner,
        ) {
            val op: () -> Long = {
                toggle = !toggle
                val before = notifications
                store.publish(if (toggle) sourceA else sourceB)
                notifications - before
            }
            op
        }
    }

    // --- Optimistic layer: lookup with layer active, apply+dispose ---
    run {
        val store = storeWithPayload(flatOperation(), flatPayload(1_000))
        val update = OptimisticUpdate { proxy ->
            proxy.get("post:0")?.setValue(999_999, "likeCount")
        }
        store.applyOptimisticUpdate(update)
        val selector = SingularReaderSelector("post:0", postReaderFragment())
        specs += BenchSpec(
            "optimistic-lookup", records = 1, fields = 3,
            warmupSamples = 10, samples = 25, innerReps = 2_000,
        ) {
            val op: () -> Long = {
                val snapshot = store.lookup(selector)
                ((snapshot.data?.get("likeCount") as? Int) ?: -1).toLong()
            }
            op
        }
    }
    run {
        val store = storeWithPayload(flatOperation(), flatPayload(1_000))
        val update = OptimisticUpdate { proxy ->
            proxy.get("post:0")?.setValue(999_999, "likeCount")
        }
        specs += BenchSpec(
            "optimistic-apply-dispose", records = 1, fields = 1,
            warmupSamples = 10, samples = 25, innerReps = 500,
        ) {
            val op: () -> Long = {
                val disposable = store.applyOptimisticUpdate(update)
                disposable.dispose()
                1L
            }
            op
        }
    }

    // --- Connection merge: existing 0/100/1k/10k, page 20/100 ---
    for (existing in listOf(0, 100, 1_000, 10_000)) {
        for (page in listOf(20, 100)) {
            specs += connectionSpec(existing, page)
        }
    }

    // --- Incremental chunks on a large store (item 23 delta overlay) ---
    run {
        val store = storeWithPayload(flatOperation(), flatPayload(10_000))
        // Root -> post link the chunk path resolves through.
        val postResult = RelayResponseNormalizer(RecordSource())
            .normalize(postAuthorOperation(), emptyMap(), postAuthorPayload())
        store.publish(postResult.recordSource)
        var chunkIndex = 0
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse(data = emptyMap()) },
            streamFetchFn = { _, _ ->
                chunkIndex++
                flowOf(
                    GraphQLResponse(
                        incremental = listOf(
                            IncrementalPayload(
                                label = "BenchDefer",
                                path = listOf("post"),
                                data = mapOf(
                                    "title" to "Chunk title $chunkIndex",
                                    "likeCount" to chunkIndex,
                                ),
                            ),
                        ),
                    ),
                )
            },
        )
        val environment = RelayEnvironment(network, store)
        val request = ConcreteRequest(
            params = RequestParameters("BenchPostQuery", OperationKind.QUERY),
            operation = postAuthorOperation(),
            fragment = io.github.palindrom615.relay.runtime.query.ReaderFragment(
                name = "BenchPostQuery",
                type = "Query",
                selections = listOf(
                    io.github.palindrom615.relay.runtime.query.ReaderSelection.LinkedField(
                        name = "post",
                        storageKey = "post",
                        concreteType = "Post",
                        selections = listOf(
                            io.github.palindrom615.relay.runtime.query.ReaderSelection
                                .ScalarField("id", storageKey = "id"),
                        ),
                    ),
                ),
            ),
        )
        specs += BenchSpec(
            "incremental-chunk-on-10000-store", records = 10_002, fields = 2,
            warmupSamples = 10, samples = 25, innerReps = 50,
        ) {
            val op: () -> Long = {
                runBlocking { environment.executeIncremental(request).toList() }
                chunkIndex.toLong()
            }
            op
        }
    }

    // --- GC: retained (mark only) vs unretained (full sweep) ---
    run {
        val payload = flatPayload(10_000)
        val store = storeWithPayload(flatOperation(), payload)
        val request = ConcreteRequest(
            params = RequestParameters("BenchFlatQuery", OperationKind.QUERY),
            operation = flatOperation(),
            fragment = flatReaderFragment(),
        )
        store.retain(OperationDescriptor(request))
        val (records, fields) = probeCounts(flatOperation(), payload)
        specs += BenchSpec(
            "gc-retained-10000", records, fields,
            warmupSamples = 8, samples = 21, innerReps = 5,
        ) {
            val op: () -> Long = {
                store.gc()
                val snapshot = store.lookup(
                    SingularReaderSelector("post:0", postReaderFragment()),
                )
                if (snapshot.data == null) -1L else 1L
            }
            op
        }
        specs += BenchSpec(
            "gc-unretained-10000", records, fields,
            warmupSamples = 8, samples = 21, innerReps = 1,
        ) {
            // Fresh 10k store per sample (untimed); gc sweeps everything
            // except the root record (no retains, no subscribers).
            val fresh = storeWithPayload(flatOperation(), payload)
            val op: () -> Long = {
                fresh.gc()
                val snapshot = fresh.lookup(
                    SingularReaderSelector("post:0", postReaderFragment()),
                )
                if (snapshot.data == null) 1L else -1L
            }
            op
        }
    }

    return specs
}

fun main(args: Array<String>) {
    val quick = "--quick" in args
    val filter = args.firstOrNull { it.startsWith("--filter=") }
        ?.removePrefix("--filter=")?.let { Regex(it) }
    val jsonPath = args.firstOrNull { it.startsWith("--json=") }?.removePrefix("--json=")
    val markdownPath = args.firstOrNull { it.startsWith("--markdown=") }
        ?.removePrefix("--markdown=")

    val specs = benchmarkSpecs().filter { filter == null || filter.containsMatchIn(it.name) }
    if ("--list" in args) {
        specs.forEach { println(it.name) }
        return
    }
    check(specs.isNotEmpty()) { "no benchmarks matched filter" }

    val runtime = "Kotlin ${KotlinVersion.CURRENT} on " +
        "${System.getProperty("java.vm.name")} ${System.getProperty("java.version")} " +
        "(${System.getProperty("os.name")} ${System.getProperty("os.arch")}, " +
        "${Runtime.getRuntime().availableProcessors()} processors, " +
        "maxHeap=${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MiB)"
    println("Runtime: $runtime")
    println("Mode: ${if (quick) "quick (smoke only, not recorded results)" else "full"}")
    println()

    val results = specs.map { spec ->
        val result = runBench(spec, quick)
        println(
            "${spec.name}: median ${formatDuration(result.medianNs)}/op " +
                "(p95 ${formatDuration(result.p95Ns)}, alloc ${formatBytes(result.allocBytesPerOp)}/op)",
        )
        result
    }

    println()
    println(resultsToMarkdown(results))
    println("Blackhole sink: ${Blackhole.sink}")

    if (jsonPath != null) {
        File(jsonPath).writeText(resultsToJson(results, runtime))
        println("Wrote $jsonPath")
    }
    if (markdownPath != null) {
        File(markdownPath).writeText(resultsToMarkdown(results))
        println("Wrote $markdownPath")
    }
}
