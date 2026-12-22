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

/**
 * Ported from Meta Relay `RelayResolver-test.js`.
 */
class RelayResolverTest {

    @Test
    fun relayResolverComputesDerivedFieldAndReactsToDependencyChanges() {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "u1" to Record(
                        "u1",
                        "User",
                        mutableMapOf(
                            "firstName" to RecordValue.ScalarValue("Ada"),
                            "lastName" to RecordValue.ScalarValue("Lovelace"),
                        ),
                    ),
                ),
            ),
        )

        val depFragment = ReaderFragment(
            name = "User_fullName_dep",
            type = "User",
            selections = listOf(
                ReaderSelection.ScalarField("firstName"),
                ReaderSelection.ScalarField("lastName"),
            ),
        )

        val userFragment = ReaderFragment(
            name = "UserCard_user",
            type = "User",
            selections = listOf(
                ReaderSelection.RelayResolver(
                    name = "fullName",
                    fragment = depFragment,
                    resolverFunction = { data ->
                        val first = data?.get("firstName") as? String ?: ""
                        val last = data?.get("lastName") as? String ?: ""
                        "$first $last".trim()
                    },
                ),
            ),
        )

        val snap = store.lookup(SingularReaderSelector("u1", userFragment))
        assertEquals("Ada Lovelace", snap.data?.get("fullName"))

        var observedFullName: String? = null
        val sub = store.subscribe(snap) { next ->
            observedFullName = next.data?.get("fullName") as? String
        }

        // Mutate underlying dependency field -> derived fullName recomputes & notifies subscriber
        store.commitUpdate { proxy ->
            proxy.get("u1")?.setValue("Grace", "firstName")
            proxy.get("u1")?.setValue("Hopper", "lastName")
        }
        assertEquals("Grace Hopper", observedFullName)
        sub.dispose()
    }
}
