package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.HttpGraphQLNetwork
import io.github.palindrom615.relay.runtime.network.HttpRequestData
import io.github.palindrom615.relay.runtime.network.HttpStreamingResponse
import io.github.palindrom615.relay.runtime.network.HttpTransport
import io.github.palindrom615.relay.runtime.network.IncrementalPayload
import io.github.palindrom615.relay.runtime.network.MultipartIncrementalParser
import io.github.palindrom615.relay.runtime.network.MultipartIncrementalStreamParser
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Parity item 23: incremental payloads apply as a sparse delta overlay
 * (no full-store copy per chunk) and `multipart/mixed` is parsed as a
 * true stream (parts emitted as boundaries arrive, custom boundary from
 * Content-Type honored).
 */
class Parity23IncrementalStreamingTest {

    private class CountingRecordSource(
        initial: Map<DataID, Record?>,
    ) : RecordSource(initial) {
        var entriesCalls = 0
        var getCalls = 0

        override fun entries(): Map<DataID, Record?> {
            entriesCalls++
            return super.entries()
        }

        override fun get(dataID: DataID): Record? {
            getCalls++
            return super.get(dataID)
        }

        fun resetCounts() {
            entriesCalls = 0
            getCalls = 0
        }
    }

    @Test
    fun incrementalChunksTouchOnlyDeltaRecordsOnLargeStore() = runTest {
        val initial = mutableMapOf<DataID, Record?>()
        for (i in 0 until 2_000) {
            initial["item-$i"] = Record(
                "item-$i", "Item",
                mutableMapOf("id" to RecordValue.ScalarValue("item-$i")),
            )
        }
        val counting = CountingRecordSource(initial)
        val store = RelayStore.adopting(counting)

        val request = ConcreteRequest(
            params = RequestParameters("UserDeferQuery", OperationKind.QUERY),
            operation = NormalizationOperation(
                name = "UserDeferQuery",
                selections = listOf(
                    NormalizationSelection.LinkedField(
                        name = "user",
                        concreteType = "User",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("name"),
                        ),
                    ),
                ),
            ),
            fragment = ReaderFragment("UserDeferQuery", "Query"),
        )
        val chunks = 20
        val network = Network.create(
            fetchFn = { _, _ -> GraphQLResponse() },
            streamFetchFn = { _, _ ->
                flow {
                    emit(
                        GraphQLResponse(
                            data = mapOf("user" to mapOf("id" to "u1", "name" to "Alice")),
                            hasNext = true,
                        ),
                    )
                    // Isolate the incremental chunks from the initial
                    // payload publish: from here on, no whole-store
                    // entries() snapshot may be taken per chunk.
                    counting.resetCounts()
                    for (i in 0 until chunks) {
                        emit(
                            GraphQLResponse(
                                incremental = listOf(
                                    IncrementalPayload(
                                        path = listOf("user"),
                                        data = mapOf("bio" to "bio-$i"),
                                    ),
                                ),
                                hasNext = i < chunks - 1,
                            ),
                        )
                    }
                }
            },
        )
        val env = RelayEnvironment(network, store)
        env.executeIncremental(request).collect()

        val bioFrag = ReaderFragment(
            "BioFrag", "User",
            selections = listOf(ReaderSelection.ScalarField("bio")),
        )
        assertEquals(
            "bio-${chunks - 1}",
            store.lookup(SingularReaderSelector("u1", bioFrag)).data?.get("bio"),
        )
        assertEquals(
            0, counting.entriesCalls,
            "incremental chunks must not snapshot the whole store (entries())",
        )
        assertTrue(
            counting.getCalls in 1 until chunks * 10,
            "expected O(chunk) record lookups on a 2000-record store, got ${counting.getCalls}",
        )
    }

    @Test
    fun streamParserEmitsPartsAsBoundariesArriveAcrossSplitChunks() {
        val part1 = "\r\n--graphql\r\nContent-Type: application/json\r\n\r\n" +
            """{"data":{"user":{"id":"u1","name":"앨리스"}},"hasNext":true}"""
        val part2 = "\r\n--graphql\r\nContent-Type: application/json\r\n\r\n" +
            """{"incremental":[{"path":["user"],"data":{"bio":"Hi"}}],"hasNext":false}"""
        val end = "\r\n--graphql--\r\n"

        val parser = MultipartIncrementalStreamParser("graphql")
        // First part plus a delimiter split across the chunk boundary:
        // nothing is complete yet.
        val part1Bytes = part1.encodeToByteArray()
        val splitAt = part1Bytes.size + 5 // inside "\r\n--graphql"
        val first = (part1 + part2).encodeToByteArray()
        assertEquals(
            emptyList(),
            parser.feed(first.copyOfRange(0, splitAt)),
        )
        // Completing the delimiter emits part 1 immediately, before the
        // rest of part 2 has arrived.
        val second = parser.feed(first.copyOfRange(splitAt, part1Bytes.size + 12))
        assertEquals(1, second.size)
        @Suppress("UNCHECKED_CAST")
        assertEquals("앨리스", (second[0].data?.get("user") as Map<String, Any?>)["name"])
        // Remainder + final boundary emits part 2; finish() has nothing left.
        val third = parser.feed(
            first.copyOfRange(part1Bytes.size + 12, first.size) + end.encodeToByteArray(),
        )
        assertEquals(1, third.size)
        assertEquals("Hi", third[0].incremental?.first()?.data?.get("bio"))
        assertEquals(emptyList(), parser.finish())
        assertEquals(0, parser.bufferedBytes)
    }

    @Test
    fun streamParserByteByByteMatchesWholeBodyParse() {
        val body = "\r\n---\r\nContent-Type: application/json; charset=utf-8\r\n\r\n" +
            """{"data":{"user":{"id":"u1","name":"Alice"}},"hasNext":true}""" +
            "\r\n---\r\nContent-Type: application/json; charset=utf-8\r\n\r\n" +
            """{"incremental":[{"label":"UserBio","path":["user"],"data":{"bio":"Hi"}}],"hasNext":false}""" +
            "\r\n-----\r\n"
        val whole = MultipartIncrementalParser.parse(body, boundary = "-")
        val parser = MultipartIncrementalStreamParser("-")
        val streamed = mutableListOf<GraphQLResponse>()
        for (byte in body.encodeToByteArray()) {
            streamed.addAll(parser.feed(byteArrayOf(byte)))
        }
        streamed.addAll(parser.finish())
        assertEquals(whole, streamed)
        assertEquals(2, streamed.size)
    }

    @Test
    fun boundaryExtractedFromContentType() {
        assertEquals(
            "graphql",
            MultipartIncrementalParser.boundaryFromContentType(
                "multipart/mixed; boundary=\"graphql\"; deferSpec=20220824",
            ),
        )
        assertEquals(
            "-",
            MultipartIncrementalParser.boundaryFromContentType("multipart/mixed;boundary=-"),
        )
        assertEquals(null, MultipartIncrementalParser.boundaryFromContentType("application/json"))
        assertEquals(null, MultipartIncrementalParser.boundaryFromContentType(null))
    }

    @Test
    fun httpStreamingTransportEmitsFirstChunkBeforeBodyCompletes() = runTest {
        val bodyChunks = Channel<ByteArray>(Channel.UNLIMITED)
        val transport = object : HttpTransport {
            override suspend fun post(url: String, headers: Map<String, String>, body: String): String =
                error("streaming transport must not fall back to post")

            override suspend fun executeStreaming(request: HttpRequestData): HttpStreamingResponse =
                HttpStreamingResponse(
                    status = 200,
                    headers = mapOf(
                        "Content-Type" to listOf("multipart/mixed; boundary=graphql"),
                    ),
                    body = flow { for (chunk in bodyChunks) emit(chunk) },
                )
        }
        val network = HttpGraphQLNetwork.create(
            url = "https://example.com/graphql",
            transport = transport,
            incrementalMultipart = true,
        )
        val received = mutableListOf<GraphQLResponse>()
        val job = backgroundScope.launch {
            network.executeStream(
                RequestParameters("DeferQuery", OperationKind.QUERY, text = "{ user { id } }"),
                emptyMap(),
            ).collect { received.add(it) }
        }
        runCurrent()
        // Send part 1 and the start of part 2's delimiter line; the first
        // chunk must be delivered without waiting for the rest of the body.
        bodyChunks.send(
            ("\r\n--graphql\r\nContent-Type: application/json\r\n\r\n" +
                """{"data":{"user":{"id":"u1"}},"hasNext":true}""" +
                "\r\n--graphql\r\n").encodeToByteArray(),
        )
        runCurrent()
        assertEquals(1, received.size, "first chunk emitted before body completed")
        assertTrue(received[0].hasNext)
        assertEquals(200, received[0].httpStatus)

        bodyChunks.send(
            ("Content-Type: application/json\r\n\r\n" +
                """{"incremental":[{"path":["user"],"data":{"bio":"streamed"}}],"hasNext":false}""" +
                "\r\n--graphql--\r\n").encodeToByteArray(),
        )
        bodyChunks.close()
        runCurrent()
        job.join()
        assertEquals(2, received.size)
        assertEquals("streamed", received[1].incremental?.first()?.data?.get("bio"))
    }
}
