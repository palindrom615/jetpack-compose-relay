@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.runtime

import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Loop8 HIGH-6: version-conditional atomic subscription registration.
 * A publish between the snapshot read and registration must make
 * [RelayStore.subscribeIfUnchanged] refuse (null, nothing registered)
 * so the caller re-reads, instead of registering against a stale
 * snapshot and losing the publish.
 */
class SubscribeIfUnchangedTest {

    private val fragment = ReaderFragment(
        "User_name",
        "User",
        selections = listOf(ReaderSelection.ScalarField("name")),
    )
    private val selector = SingularReaderSelector("u1", fragment)

    private fun store(): RelayStore = RelayStore(
        RecordSource(
            mapOf(
                "u1" to Record(
                    "u1", "User",
                    mutableMapOf("name" to RecordValue.ScalarValue("Alice")),
                ),
            ),
        ),
    )

    @Test
    fun registersWhenVersionUnchangedAndNotifies() {
        val store = store()
        val (snapshot, version) = store.lookupWithVersion(selector)
        val received = mutableListOf<String?>()
        val disposable = store.subscribeIfUnchanged(snapshot, version) { next ->
            received.add(next.data?.get("name") as String?)
        }
        assertNotNull(disposable)
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Alicia", "name")
        }
        assertEquals<List<String?>>(listOf("Alicia"), received)
        disposable.dispose()
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Al", "name")
        }
        assertEquals<List<String?>>(listOf("Alicia"), received, "disposed subscription stays silent")
    }

    @Test
    fun refusesStaleVersionAndRegistersNothing() {
        val store = store()
        val (snapshot, version) = store.lookupWithVersion(selector)
        // Publish lands between read and registration.
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Alicia", "name")
        }
        val received = mutableListOf<String?>()
        val disposable = store.subscribeIfUnchanged(snapshot, version) { next ->
            received.add(next.data?.get("name") as String?)
        }
        assertNull(disposable, "stale version must refuse registration")
        // Nothing was registered: later publishes do not notify.
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Al", "name")
        }
        assertEquals(emptyList<String?>(), received)
        // Re-read + retry at the fresh version registers and sees
        // current data.
        val (fresh, freshVersion) = store.lookupWithVersion(selector)
        assertEquals("Al", fresh.data?.get("name"))
        assertNotNull(store.subscribeIfUnchanged(fresh, freshVersion) { })
    }

    @Test
    fun subscribeIfUnchangedWithVersionDeliversLockCapturedVersion() {
        val store = store()
        val (snapshot, initialVersion) = store.lookupWithVersion(selector)
        val received = mutableListOf<Pair<String?, Long>>()
        var triggeredSecond = false

        val disposable = store.subscribeIfUnchangedWithVersion(snapshot, initialVersion) { next, version ->
            val name = next.data?.get("name") as String?
            if (!triggeredSecond && name == "v1") {
                triggeredSecond = true
                // Advance the store to v2 while inside the v1 callback; the
                // callback's `version` argument must remain v1's version, not
                // the store's newer changeVersion.
                store.commitUpdate { proxy ->
                    proxy.get("u1")?.setValue("v2", "name")
                }
            }
            received.add(name to version)
        }
        assertNotNull(disposable)

        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("v1", "name")
        }

        assertEquals(2, received.size)
        assertEquals("v1", received[0].first)
        assertEquals(initialVersion + 1L, received[0].second, "v1 callback must carry v1's lock-captured version")
        assertEquals("v2", received[1].first)
        assertEquals(initialVersion + 2L, received[1].second, "v2 callback must carry v2's lock-captured version")
        disposable.dispose()
    }
}
