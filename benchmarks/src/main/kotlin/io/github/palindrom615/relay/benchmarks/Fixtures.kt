package io.github.palindrom615.relay.benchmarks

import io.github.palindrom615.relay.runtime.query.NormalizationArgument
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE

/**
 * Deterministic benchmark fixtures (parity item 27). The Node comparison
 * suite in `tools/benchmarks-node/bench.js` builds byte-equivalent payloads
 * and ASTs with the same ids, field values, and selection shapes, so the
 * two sides measure the same logical work. ASTs are hand-built to mirror
 * relay-compiler output shape (precomputed `storageKey` for argument-free
 * fields, which is what the Kotlin codegen emits; the argument-heavy
 * fixture deliberately omits storage keys to measure argument resolution
 * and storage-key formatting).
 */

private fun normScalar(name: String) =
    NormalizationSelection.ScalarField(name = name, storageKey = name)

private fun readerScalar(name: String) =
    ReaderSelection.ScalarField(name = name, storageKey = name)

val postScalarNames = listOf(
    "id", "title", "body", "likeCount", "score", "published", "tags",
)

fun postPayload(index: Int): Map<String, Any?> = linkedMapOf(
    "__typename" to "Post",
    "id" to "post:$index",
    "title" to "Post title number $index",
    "body" to "Body text for post $index with some realistic length to it.",
    "likeCount" to index,
    "score" to index * 0.5,
    "published" to (index % 2 == 0),
    "tags" to listOf("kotlin", "relay", "tag-$index"),
)

fun flatPayload(count: Int): Map<String, Any?> = mapOf(
    "posts" to (0 until count).map { postPayload(it) },
)

fun flatOperation(): NormalizationOperation = NormalizationOperation(
    name = "BenchFlatQuery",
    selections = listOf(
        NormalizationSelection.LinkedField(
            name = "posts",
            storageKey = "posts",
            plural = true,
            concreteType = "Post",
            selections = postScalarNames.map { normScalar(it) },
        ),
    ),
)

fun flatReaderFragment(): ReaderFragment = ReaderFragment(
    name = "BenchFlatQuery",
    type = "Query",
    selections = listOf(
        ReaderSelection.LinkedField(
            name = "posts",
            storageKey = "posts",
            plural = true,
            concreteType = "Post",
            selections = postScalarNames.map { readerScalar(it) },
        ),
    ),
)

/** Small fragment: one post plus its author (2 records, 6 fields). */
fun postAuthorOperation(): NormalizationOperation = NormalizationOperation(
    name = "BenchPostQuery",
    selections = listOf(
        NormalizationSelection.LinkedField(
            name = "post",
            storageKey = "post",
            concreteType = "Post",
            selections = listOf(
                normScalar("id"),
                normScalar("title"),
                normScalar("likeCount"),
                NormalizationSelection.LinkedField(
                    name = "author",
                    storageKey = "author",
                    concreteType = "User",
                    selections = listOf(normScalar("id"), normScalar("name")),
                ),
            ),
        ),
    ),
)

fun postAuthorPayload(): Map<String, Any?> = mapOf(
    "post" to linkedMapOf<String, Any?>(
        "__typename" to "Post",
        "id" to "post:0",
        "title" to "Post title number 0",
        "likeCount" to 0,
        "author" to linkedMapOf<String, Any?>(
            "__typename" to "User",
            "id" to "user:0",
            "name" to "User 0",
        ),
    ),
)

fun postAuthorReaderFragment(): ReaderFragment = ReaderFragment(
    name = "BenchPost_post",
    type = "Post",
    selections = listOf(
        readerScalar("id"),
        readerScalar("title"),
        readerScalar("likeCount"),
        ReaderSelection.LinkedField(
            name = "author",
            storageKey = "author",
            concreteType = "User",
            selections = listOf(readerScalar("id"), readerScalar("name")),
        ),
    ),
)

/** Post fragment used for subscriber/optimistic fixtures. */
fun postReaderFragment(): ReaderFragment = ReaderFragment(
    name = "BenchPostCard_post",
    type = "Post",
    selections = listOf(readerScalar("id"), readerScalar("title"), readerScalar("likeCount")),
)

/**
 * Nested feed: `feed { edges { cursor node { ... author comments { ...
 * author } } } pageInfo }`. Authors are shared (20 distinct users), so
 * normalization also exercises repeated-record merging.
 */
fun nestedFeedPayload(edges: Int, commentsPerPost: Int): Map<String, Any?> {
    fun author(index: Int): Map<String, Any?> = linkedMapOf(
        "__typename" to "User",
        "id" to "user:${index % 20}",
        "name" to "User ${index % 20}",
        "avatarUrl" to "https://example.invalid/avatar/${index % 20}.png",
    )
    return mapOf(
        "feed" to linkedMapOf<String, Any?>(
            "__typename" to "PostConnection",
            "edges" to (0 until edges).map { i ->
                linkedMapOf<String, Any?>(
                    "__typename" to "PostEdge",
                    "cursor" to "c$i",
                    "node" to linkedMapOf<String, Any?>(
                        "__typename" to "Post",
                        "id" to "post:$i",
                        "title" to "Post title number $i",
                        "likeCount" to i,
                        "author" to author(i),
                        "comments" to (0 until commentsPerPost).map { c ->
                            linkedMapOf<String, Any?>(
                                "__typename" to "Comment",
                                "id" to "comment:$i:$c",
                                "body" to "Comment $c on post $i",
                                "author" to author(i + c),
                            )
                        },
                    ),
                )
            },
            "pageInfo" to linkedMapOf<String, Any?>(
                "__typename" to "PageInfo",
                "hasNextPage" to true,
                "endCursor" to "c${edges - 1}",
            ),
        ),
    )
}

fun nestedFeedOperation(): NormalizationOperation {
    val authorSelections = listOf(
        normScalar("id"),
        normScalar("name"),
        NormalizationSelection.ScalarField(
            name = "avatarUrl",
            args = listOf(NormalizationArgument.Literal("size", 64)),
            storageKey = "avatarUrl(size:64)",
        ),
    )
    return NormalizationOperation(
        name = "BenchFeedQuery",
        selections = listOf(
            NormalizationSelection.LinkedField(
                name = "feed",
                storageKey = "feed",
                concreteType = "PostConnection",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "edges",
                        storageKey = "edges",
                        plural = true,
                        concreteType = "PostEdge",
                        selections = listOf(
                            normScalar("cursor"),
                            NormalizationSelection.LinkedField(
                                name = "node",
                                storageKey = "node",
                                concreteType = "Post",
                                selections = listOf(
                                    normScalar("id"),
                                    normScalar("title"),
                                    normScalar("likeCount"),
                                    NormalizationSelection.LinkedField(
                                        name = "author",
                                        storageKey = "author",
                                        concreteType = "User",
                                        selections = authorSelections,
                                    ),
                                    NormalizationSelection.LinkedField(
                                        name = "comments",
                                        storageKey = "comments",
                                        plural = true,
                                        concreteType = "Comment",
                                        selections = listOf(
                                            normScalar("id"),
                                            normScalar("body"),
                                            NormalizationSelection.LinkedField(
                                                name = "author",
                                                storageKey = "author",
                                                concreteType = "User",
                                                selections = listOf(
                                                    normScalar("id"),
                                                    normScalar("name"),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                    NormalizationSelection.LinkedField(
                        name = "pageInfo",
                        storageKey = "pageInfo",
                        concreteType = "PageInfo",
                        selections = listOf(normScalar("hasNextPage"), normScalar("endCursor")),
                    ),
                ),
            ),
        ),
    )
}

/**
 * Argument-heavy fixture: [items] records, each with [metricsPerItem]
 * aliased scalar fields carrying three arguments (two literals, one
 * variable) and no precomputed storage key, so every field pays argument
 * resolution plus `StorageKey.format` on both normalize and read.
 */
const val ARG_ITEMS = 50
const val ARG_METRICS_PER_ITEM = 10
val argVariables: Map<String, Any?> = mapOf("window" to 7)

fun argumentHeavyPayload(): Map<String, Any?> = mapOf(
    "items" to (0 until ARG_ITEMS).map { i ->
        val item = linkedMapOf<String, Any?>(
            "__typename" to "MetricItem",
            "id" to "item:$i",
        )
        for (m in 0 until ARG_METRICS_PER_ITEM) {
            item["metric$m"] = i * 100 + m
        }
        item
    },
)

fun argumentHeavyOperation(): NormalizationOperation = NormalizationOperation(
    name = "BenchArgumentQuery",
    argumentDefinitions = listOf(
        io.github.palindrom615.relay.runtime.query.NormalizationArgumentDefinition("window", 7),
    ),
    selections = listOf(
        NormalizationSelection.LinkedField(
            name = "items",
            storageKey = "items",
            plural = true,
            concreteType = "MetricItem",
            selections = listOf(normScalar("id")) + (0 until ARG_METRICS_PER_ITEM).map { m ->
                NormalizationSelection.ScalarField(
                    name = "metric",
                    alias = "metric$m",
                    args = listOf(
                        NormalizationArgument.Literal("name", "m$m"),
                        NormalizationArgument.Variable("window", "window"),
                        NormalizationArgument.Literal("threshold", m * 0.5),
                    ),
                    storageKey = null,
                )
            },
        ),
    ),
)

fun argumentHeavyReaderFragment(): ReaderFragment = ReaderFragment(
    name = "BenchArgumentQuery",
    type = "Query",
    selections = listOf(
        ReaderSelection.LinkedField(
            name = "items",
            storageKey = "items",
            plural = true,
            concreteType = "MetricItem",
            selections = listOf(readerScalar("id")) + (0 until ARG_METRICS_PER_ITEM).map { m ->
                ReaderSelection.ScalarField(
                    name = "metric",
                    alias = "metric$m",
                    args = listOf(
                        ReaderArgument.Literal("name", "m$m"),
                        ReaderArgument.Variable("window", "window"),
                        ReaderArgument.Literal("threshold", m * 0.5),
                    ),
                    storageKey = null,
                )
            },
        ),
    ),
)

/**
 * Connection-merge fixture state, mirroring `Parity26PaginationMergeTest`:
 * a client connection with [existing] accumulated edges plus a server
 * connection carrying the next [page] edges. With `existing = 0` there is
 * no client connection yet (initial creation path). The handler payload
 * uses `after = c<existing-1>` so the forward-merge guard passes.
 */
class ConnectionFixture(val existing: Int, val page: Int) {
    val records: Map<String, Record?>
    val afterCursor: String? = if (existing > 0) "c${existing - 1}" else null

    init {
        val map = mutableMapOf<String, Record?>()
        val serverEdgeIDs = (0 until page).map { "server:edge${existing + it}" }
        map[ROOT_ID] = Record(
            ROOT_ID, ROOT_TYPE,
            mutableMapOf<String, RecordValue>(
                "__typename" to RecordValue.ScalarValue(ROOT_TYPE),
            ).apply {
                if (existing > 0) {
                    put("__Feed_feed_connection", RecordValue.LinkedRecordRef("client:conn"))
                }
                put("feed", RecordValue.LinkedRecordRef("server:conn"))
            },
        )
        if (existing > 0) {
            val prevEdgeIDs = (0 until existing).map { "client:conn:edges:$it" }
            map["client:conn"] = Record(
                "client:conn", "PostConnection",
                mutableMapOf(
                    "__typename" to RecordValue.ScalarValue("PostConnection"),
                    "edges" to RecordValue.LinkedRecordListRef(prevEdgeIDs),
                    "pageInfo" to RecordValue.LinkedRecordRef("client:conn:pageInfo"),
                    "__connection_next_edge_index" to RecordValue.ScalarValue(existing),
                ),
            )
            map["client:conn:pageInfo"] = pageInfoRecord(
                "client:conn:pageInfo", "c0", "c${existing - 1}",
            )
            for (i in 0 until existing) {
                map[prevEdgeIDs[i]] = edgeRecord(prevEdgeIDs[i], "post:$i", "c$i")
                map["post:$i"] = postRecord(i)
            }
        }
        map["server:conn"] = Record(
            "server:conn", "PostConnection",
            mutableMapOf(
                "__typename" to RecordValue.ScalarValue("PostConnection"),
                "edges" to RecordValue.LinkedRecordListRef(serverEdgeIDs),
                "pageInfo" to RecordValue.LinkedRecordRef("server:pageInfo"),
            ),
        )
        for (j in 0 until page) {
            val index = existing + j
            map[serverEdgeIDs[j]] = edgeRecord(serverEdgeIDs[j], "post:$index", "c$index")
            map["post:$index"] = postRecord(index)
        }
        map["server:pageInfo"] = pageInfoRecord(
            "server:pageInfo",
            if (page > 0) "c$existing" else "c0",
            if (page > 0) "c${existing + page - 1}" else "c0",
        )
        records = map
    }

    fun newStore(): RelayStore = RelayStore(RecordSource(records))
}

private fun edgeRecord(id: String, nodeID: String, cursor: String) = Record(
    id, "PostEdge",
    mutableMapOf(
        "__typename" to RecordValue.ScalarValue("PostEdge"),
        "cursor" to RecordValue.ScalarValue(cursor),
        "node" to RecordValue.LinkedRecordRef(nodeID),
    ),
)

private fun pageInfoRecord(id: String, startCursor: String, endCursor: String) = Record(
    id, "PageInfo",
    mutableMapOf(
        "__typename" to RecordValue.ScalarValue("PageInfo"),
        "hasNextPage" to RecordValue.ScalarValue(true),
        "hasPreviousPage" to RecordValue.ScalarValue(false),
        "endCursor" to RecordValue.ScalarValue(endCursor),
        "startCursor" to RecordValue.ScalarValue(startCursor),
    ),
)

private fun postRecord(index: Int) = Record(
    "post:$index", "Post",
    mutableMapOf(
        "__typename" to RecordValue.ScalarValue("Post"),
        "id" to RecordValue.ScalarValue("post:$index"),
        "title" to RecordValue.ScalarValue("Post title number $index"),
        "likeCount" to RecordValue.ScalarValue(index),
    ),
)

/** JSON text of `{"data": <flat payload>}` for decode benchmarks. */
fun flatJsonText(count: Int): String {
    val sb = StringBuilder()
    sb.append("{\"data\":{\"posts\":[")
    for (i in 0 until count) {
        if (i > 0) sb.append(',')
        sb.append("{\"__typename\":\"Post\",\"id\":\"post:").append(i)
            .append("\",\"title\":\"Post title number ").append(i)
            .append("\",\"body\":\"Body text for post ").append(i)
            .append(" with some realistic length to it.\"")
            .append(",\"likeCount\":").append(i)
            .append(",\"score\":").append(i * 0.5)
            .append(",\"published\":").append(i % 2 == 0)
            .append(",\"tags\":[\"kotlin\",\"relay\",\"tag-").append(i).append("\"]}")
    }
    sb.append("]}}")
    return sb.toString()
}

/** Normalizes [payload] into a fresh store and publishes it. */
fun storeWithPayload(
    operation: NormalizationOperation,
    payload: Map<String, Any?>,
    variables: Map<String, Any?> = emptyMap(),
): RelayStore {
    val store = RelayStore()
    val result = RelayResponseNormalizer(RecordSource())
        .normalize(operation, variables, payload)
    store.publish(result.recordSource)
    return store
}

/** Record/field counts of a normalized payload, for per-record reporting. */
fun probeCounts(
    operation: NormalizationOperation,
    payload: Map<String, Any?>,
    variables: Map<String, Any?> = emptyMap(),
): Pair<Int, Int> {
    val result = RelayResponseNormalizer(RecordSource())
        .normalize(operation, variables, payload)
    val entries = result.recordSource.entries()
    val fields = entries.values.sumOf { it?.fields?.size ?: 0 }
    return entries.size to fields
}
