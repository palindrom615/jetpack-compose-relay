package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ConcreteRequest
import io.github.palindrom615.relay.runtime.query.NormalizationOperation
import io.github.palindrom615.relay.runtime.query.OperationKind
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RequestParameters
import io.github.palindrom615.relay.runtime.store.Availability
import io.github.palindrom615.relay.runtime.store.FileRecordSourceStorage
import io.github.palindrom615.relay.runtime.store.OperationDescriptor
import io.github.palindrom615.relay.runtime.store.ROOT_ID
import io.github.palindrom615.relay.runtime.store.ROOT_TYPE
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.ScalarCodecRegistry
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RelayStorePersistenceTest {

    @Test
    fun persistsStoreToFileAndRestoresAcrossSimulatedAppRestart() {
        val tempDir = createTempDirectory("relay-cache-test").toFile()
        val cacheFile = File(tempDir, "relay_store.json")
        val storage = FileRecordSourceStorage(cacheFile)

        // Session 1: populate store and save to disk
        val source = RecordSource(
            mapOf(
                ROOT_ID to Record(ROOT_ID, ROOT_TYPE, mutableMapOf("posts" to RecordValue.LinkedRecordListRef(listOf("p1", "p2")))),
                "p1" to Record("p1", "Post", mutableMapOf("id" to RecordValue.ScalarValue("p1"), "title" to RecordValue.ScalarValue("Offline 1"), "likes" to RecordValue.ScalarValue(10))),
                "p2" to Record("p2", "Post", mutableMapOf("id" to RecordValue.ScalarValue("p2"), "title" to RecordValue.ScalarValue("Offline 2"), "likes" to RecordValue.ScalarValue(20))),
            ),
        )
        source.delete("deleted-post")
        val store1 = RelayStore(source)
        storage.save(store1)
        assertTrue(cacheFile.exists())

        // Session 2: cold start -> restore into a brand new RelayStore
        val restoredStore = RelayStore(storage.load())
        val frag = ReaderFragment(
            name = "OfflineFeed",
            type = "Query",
            selections = listOf(
                ReaderSelection.LinkedField(
                    name = "posts",
                    plural = true,
                    selections = listOf(
                        ReaderSelection.ScalarField("id"),
                        ReaderSelection.ScalarField("title"),
                        ReaderSelection.ScalarField("likes"),
                    ),
                ),
            ),
        )
        val op = OperationDescriptor(
            ConcreteRequest(RequestParameters("OfflineFeed", OperationKind.QUERY), NormalizationOperation("OfflineFeed"), frag),
        )

        assertEquals(Availability.AVAILABLE, restoredStore.check(op))
        val snap = restoredStore.lookup(SingularReaderSelector(ROOT_ID, frag))
        @Suppress("UNCHECKED_CAST")
        val posts = snap.data?.get("posts") as List<Map<String, Any?>>
        assertEquals(2, posts.size)
        assertEquals("Offline 1", posts[0]["title"])
        assertEquals(20, posts[1]["likes"])
        assertTrue(restoredStore.getRecordSourceSnapshot().isDeleted("deleted-post"))

        tempDir.deleteRecursively()
    }

    @Test
    fun atomicSaveOverwritesAndLeavesNoTempFiles() {
        val tempDir = createTempDirectory("relay-atomic-test").toFile()
        try {
            val cacheFile = File(tempDir, "relay_store.json")
            val storage = FileRecordSourceStorage(cacheFile)

            val store1 = RelayStore(
                RecordSource(
                    mapOf(
                        "p1" to Record(
                            "p1", "Post",
                            mutableMapOf("title" to RecordValue.ScalarValue("v1")),
                        ),
                    ),
                ),
            )
            storage.save(store1)
            assertEquals("v1", storage.load().get("p1")?.getScalar("title"))
            assertTrue(cacheFile.readText().contains("\"version\":2"))

            // Overwrite with newer state; readers see the complete new file.
            store1.commitUpdate { it.get("p1")?.setValue("v2", "title") }
            storage.save(store1)
            assertEquals("v2", storage.load().get("p1")?.getScalar("title"))

            val leftovers = tempDir.listFiles()?.filter { it.name != "relay_store.json" }.orEmpty()
            assertTrue(leftovers.isEmpty(), "no temp files left behind: $leftovers")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private data class EpochMillis(val value: Long)

    @Test
    fun fileStorageRoundTripsCodecTypedScalars() {
        // Loop5 L5-11: save() wrote codec:<type> tags via the store
        // registry but load() deserialized without one, so codec users
        // could never read their own file back.
        val tempDir = createTempDirectory("relay-codec-test").toFile()
        try {
            val cacheFile = File(tempDir, "relay_store.json")
            val codecs = ScalarCodecRegistry().register<EpochMillis>(
                typeName = "DateTime",
                decode = { EpochMillis((it as Number).toLong()) },
                encode = { it.value },
            )
            val store = RelayStore(
                RecordSource(
                    mapOf(
                        "p1" to Record(
                            "p1", "Post",
                            mutableMapOf(
                                "createdAt" to RecordValue.ScalarValue(EpochMillis(12345)),
                            ),
                        ),
                    ),
                ),
                scalarCodecs = codecs,
            )
            FileRecordSourceStorage(cacheFile, codecs).save(store)
            assertTrue(cacheFile.readText().contains("codec:DateTime"))

            val restored = FileRecordSourceStorage(cacheFile, codecs).load()
            assertEquals(EpochMillis(12345), restored.get("p1")?.getScalar("createdAt"))

            // Without the registry the codec tag cannot be restored and
            // still fails fast with guidance instead of corrupting data.
            assertFailsWith<IllegalArgumentException> {
                FileRecordSourceStorage(cacheFile).load()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
