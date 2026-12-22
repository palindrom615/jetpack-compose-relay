package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLJsonCodec
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.NormalizationSelection
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderArgument
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.DataID
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayResponseNormalizer
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Parity item 25: JSON payloads normalize directly from JsonElement (no
 * intermediate Map tree), publish copies only changed field values (and
 * normalization no longer snapshots the whole base store), and the
 * reader skips argument resolution when a storage key is precomputed.
 */
@OptIn(RelayInternalApi::class)
class Parity25JsonPublishReaderTest {

    private val operation = NormalizationOperation(
        name = "FeedQuery",
        selections = listOf(
            NormalizationSelection.LinkedField(
                name = "user",
                concreteType = "User",
                selections = listOf(
                    NormalizationSelection.ScalarField("id"),
                    NormalizationSelection.ScalarField("name"),
                    NormalizationSelection.ScalarField("score"),
                    NormalizationSelection.ScalarField("tags"),
                    NormalizationSelection.LinkedField(
                        name = "posts",
                        plural = true,
                        concreteType = "Post",
                        selections = listOf(
                            NormalizationSelection.ScalarField("id"),
                            NormalizationSelection.ScalarField("title"),
                        ),
                    ),
                ),
            ),
        ),
    )

    private val payloadJson = """
        {"user":{"id":"u1","name":"Alice","score":1.5,"tags":["a","b"],
        "posts":[{"id":"p1","title":"One"},null,{"id":"p2","title":"Two"}]}}
    """.trimIndent()

    @Test
    fun jsonNormalizationMatchesMapNormalization() {
        val jsonObject = Json.parseToJsonElement(payloadJson).jsonObject
        val fromJson = RelayResponseNormalizer(RecordSource())
            .normalize(operation, emptyMap(), jsonObject)
            .recordSource
        val asMap = GraphQLJsonCodec.decodeResponse("{\"data\":$payloadJson}").data!!
        val fromMap = RelayResponseNormalizer(RecordSource())
            .normalize(operation, emptyMap(), asMap)
            .recordSource
        assertEquals(fromMap.entries(), fromJson.entries())
        assertEquals("Alice", fromJson.get("u1")?.getScalar("name"))
        assertEquals(listOf("a", "b"), fromJson.get("u1")?.getScalar("tags"))
    }

    @Test
    fun decodedResponseCarriesJsonAndMaterializesDataLazilyOnce() {
        val response = GraphQLJsonCodec.decodeResponse(
            """{"data":{"ping":"pong"},"hasNext":false}""",
        )
        // Loop4 L4-2: text responses carry raw JSON for streaming
        // normalization; no JsonElement tree is built at decode time.
        assertNotNull(response.rawJson, "decoded response carries raw JSON text")
        assertEquals(null, response.dataJson)
        assertTrue(response.hasData)
        val first = response.data
        assertEquals(mapOf("ping" to "pong"), first)
        assertSame(first, response.data, "Map form materializes once and is cached")
        // HTTP metadata copy preserves the raw JSON representation.
        val withMeta = response.withHttpMetadata(200, mapOf("X" to listOf("1")))
        assertNotNull(withMeta.rawJson)
        assertEquals(200, withMeta.httpStatus)
        assertEquals(mapOf("ping" to "pong"), withMeta.data)
    }

    private class CountingRecordSource(
        initial: Map<DataID, Record?>,
    ) : RecordSource(initial) {
        var entriesCalls = 0

        override fun entries(): Map<DataID, Record?> {
            entriesCalls++
            return super.entries()
        }
    }

    @Test
    fun queryPublishDoesNotSnapshotWholeBaseStore() = runTest {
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
            params = RequestParameters("FeedQuery", OperationKind.QUERY),
            operation = operation,
            fragment = ReaderFragment("FeedQuery", "Query"),
        )
        val network = Network.create(
            fetchFn = { _, _ ->
                GraphQLJsonCodec.decodeResponse("""{"data":$payloadJson}""")
            },
        )
        val env = RelayEnvironment(network, store)
        counting.entriesCalls = 0
        env.execute(request)
        assertEquals(
            0, counting.entriesCalls,
            "normalization must overlay the live base, not snapshot-copy it",
        )
        val nameFrag = ReaderFragment(
            "NameFrag", "User",
            selections = listOf(ReaderSelection.ScalarField("name")),
        )
        assertEquals(
            "Alice",
            store.lookup(SingularReaderSelector("u1", nameFrag)).data?.get("name"),
        )
    }

    @Test
    fun publishCopiesOnlyChangedFieldValues() {
        val store = RelayStore(RecordSource())
        val tagsFrag = ReaderFragment(
            "TagsFrag", "User",
            selections = listOf(
                ReaderSelection.ScalarField("name"),
                ReaderSelection.ScalarField("tags"),
            ),
        )
        val incomingTags = mutableListOf<Any?>("a", "b")
        store.publish(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1", "User",
                        mutableMapOf(
                            "name" to RecordValue.ScalarValue("Alice"),
                            "tags" to RecordValue.ScalarValue(incomingTags),
                        ),
                    ),
                ),
                copyInitialRecords = false,
            ),
        )
        val firstTags = store.lookup(SingularReaderSelector("u1", tagsFrag)).data?.get("tags")
        assertEquals(listOf("a", "b"), firstTags)
        // Mutating the caller's list after publish must not leak in.
        incomingTags.add("mutated")
        assertEquals(
            listOf("a", "b"),
            store.lookup(SingularReaderSelector("u1", tagsFrag)).data?.get("tags"),
        )

        // Republishing identical values replaces nothing: the stored
        // container identity is preserved (no copyDeep for unchanged).
        store.publish(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1", "User",
                        mutableMapOf(
                            "name" to RecordValue.ScalarValue("Alice"),
                            "tags" to RecordValue.ScalarValue(listOf("a", "b")),
                        ),
                    ),
                ),
                copyInitialRecords = false,
            ),
        )
        assertSame(
            firstTags,
            store.lookup(SingularReaderSelector("u1", tagsFrag)).data?.get("tags"),
            "unchanged record publish must not copy/replace field values",
        )

        // A changed field is copied defensively.
        val changedTags = mutableListOf<Any?>("a", "b", "c")
        store.publish(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1", "User",
                        mutableMapOf(
                            "name" to RecordValue.ScalarValue("Alice"),
                            "tags" to RecordValue.ScalarValue(changedTags),
                        ),
                    ),
                ),
                copyInitialRecords = false,
            ),
        )
        changedTags.add("mutated")
        assertEquals(
            listOf("a", "b", "c"),
            store.lookup(SingularReaderSelector("u1", tagsFrag)).data?.get("tags"),
        )
    }

    private class CountingVariablesMap(
        private val backing: Map<String, Any?>,
    ) : Map<String, Any?> by backing {
        var getCalls = 0
        var entriesCalls = 0

        override fun get(key: String): Any? {
            getCalls++
            return backing[key]
        }

        override val entries: Set<Map.Entry<String, Any?>>
            get() {
                entriesCalls++
                return backing.entries
            }
    }

    @Test
    fun readerSkipsArgumentResolutionWhenStorageKeyPrecomputed() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1", "User",
                        mutableMapOf(
                            "name" to RecordValue.ScalarValue("Alice"),
                            "greeting(locale:\"en\")" to RecordValue.ScalarValue("Hello"),
                            "friend" to RecordValue.LinkedRecordRef("u2"),
                        ),
                    ),
                    "u2" to Record(
                        "u2", "User",
                        mutableMapOf("name" to RecordValue.ScalarValue("Bob")),
                    ),
                ),
                copyInitialRecords = false,
            ),
        )
        val frag = ReaderFragment(
            "GreetingFrag", "User",
            selections = listOf(
                ReaderSelection.ScalarField(
                    name = "greeting",
                    args = listOf(ReaderArgument.Variable("locale", "locale")),
                    storageKey = "greeting(locale:\"en\")",
                ),
                ReaderSelection.LinkedField(
                    name = "friend",
                    args = listOf(ReaderArgument.Variable("locale", "locale")),
                    storageKey = "friend",
                    selections = listOf(ReaderSelection.ScalarField("name")),
                ),
            ),
        )
        val variables = CountingVariablesMap(mapOf("locale" to "en"))
        val snap = store.lookup(SingularReaderSelector("u1", frag, variables))
        assertEquals("Hello", snap.data?.get("greeting"))
        @Suppress("UNCHECKED_CAST")
        assertEquals("Bob", (snap.data?.get("friend") as Map<String, Any?>)["name"])
        assertEquals(0, variables.getCalls, "storageKey shortcut skips arg resolution")
        assertEquals(0, variables.entriesCalls, "variables map is not copied per read")

        // Without a storage key, args resolve from variables as before.
        val noKeyFrag = ReaderFragment(
            "GreetingFrag2", "User",
            selections = listOf(
                ReaderSelection.ScalarField(
                    name = "greeting",
                    args = listOf(ReaderArgument.Literal("locale", "en")),
                ),
            ),
        )
        val snap2 = store.lookup(SingularReaderSelector("u1", noKeyFrag, variables))
        assertEquals("Hello", snap2.data?.get("greeting"))
    }

    @Test
    fun responseEqualityAndCopyStillWork() {
        val a = GraphQLResponse(data = mapOf("ping" to "pong"), hasNext = true)
        val b = GraphQLJsonCodec.decodeResponse(
            """{"data":{"ping":"pong"},"hasNext":true}""",
        )
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        val copied = a.copy(hasNext = false)
        assertEquals(false, copied.hasNext)
        assertEquals(mapOf("ping" to "pong"), copied.data)
    }
}
