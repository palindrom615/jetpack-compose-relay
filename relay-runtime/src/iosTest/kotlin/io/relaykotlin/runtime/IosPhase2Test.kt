@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.relaykotlin.runtime

import io.relaykotlin.runtime.network.IosHttpTransport
import io.relaykotlin.runtime.network.IosRelayNetwork
import io.relaykotlin.runtime.network.IosWebSocketConnector
import io.relaykotlin.runtime.store.FileRecordSourceStorage
import io.relaykotlin.runtime.store.Record
import io.relaykotlin.runtime.store.RecordSource
import io.relaykotlin.runtime.store.RecordValue
import io.relaykotlin.runtime.store.RelayStore
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Loop7 iOS phase 2: NSURLSession transport/connector and file
 * persistence. These run only in the macOS CI iOS-simulator job
 * (`:relay-runtime:iosSimulatorArm64Test`); they are not run in the
 * Linux development VM. No network access is required: transport
 * tests cover construction and invalid-URL failure only.
 */
class IosPhase2Test {

    @Test
    fun fileStorageRoundTripsAndMissingFileLoadsEmpty() {
        val dir = NSTemporaryDirectory() + "relay-ios-phase2-test"
        val path = "$dir/nested/relay_store.json"
        val storage = FileRecordSourceStorage(path)
        assertTrue(storage.load().entries().isEmpty(), "missing file loads empty")

        val source = RecordSource(
            mapOf(
                "p1" to Record(
                    "p1", "Post",
                    mutableMapOf(
                        "id" to RecordValue.ScalarValue("p1"),
                        "title" to RecordValue.ScalarValue("Offline"),
                        "likes" to RecordValue.ScalarValue(10),
                    ),
                ),
            ),
        )
        storage.save(RelayStore(source))
        assertTrue(NSFileManager.defaultManager.fileExistsAtPath(path))

        val restored = storage.load()
        assertEquals("Offline", restored.get("p1")?.getScalar("title"))
        assertEquals(10, restored.get("p1")?.getScalar("likes"))

        // Overwrite (atomic rename) with a newer snapshot.
        source.get("p1")?.setScalar("title", "Updated")
        storage.save(RelayStore(source))
        assertEquals("Updated", storage.load().get("p1")?.getScalar("title"))

        NSFileManager.defaultManager.removeItemAtPath(dir, error = null)
    }

    @Test
    fun defaultPathIsInDocuments() {
        assertTrue(FileRecordSourceStorage.defaultPath().endsWith("/relay_store.json"))
        assertTrue(
            FileRecordSourceStorage.defaultPath("custom.json").endsWith("/custom.json"),
        )
    }

    @Test
    fun transportAndConnectorRejectInvalidUrls() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            IosHttpTransport().post("ht tp://invalid url", emptyMap(), "{}")
        }
        assertFailsWith<IllegalArgumentException> {
            IosWebSocketConnector().connect("ht tp://invalid url", emptyMap())
        }
        Unit
    }

    @Test
    fun relayNetworkFactoryConstructs() {
        // Construction only; no request is made.
        IosRelayNetwork.create(
            url = "https://example.invalid/graphql",
            wsUrl = "wss://example.invalid/graphql",
        )
    }
}
