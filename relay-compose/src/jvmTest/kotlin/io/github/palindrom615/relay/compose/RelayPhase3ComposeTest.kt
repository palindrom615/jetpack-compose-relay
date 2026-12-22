package io.github.palindrom615.relay.compose

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import io.github.palindrom615.relay.runtime.environment.RelayEnvironment
import io.github.palindrom615.relay.runtime.network.GraphQLResponse
import io.github.palindrom615.relay.runtime.network.Network
import io.github.palindrom615.relay.runtime.query.DefaultFragmentRef
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.ReaderFragment
import io.github.palindrom615.relay.runtime.query.ReaderSelection
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.store.Record
import io.github.palindrom615.relay.runtime.store.RecordSource
import io.github.palindrom615.relay.runtime.store.RecordValue
import io.github.palindrom615.relay.runtime.store.RelayStore
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RelayPhase3ComposeTest {

    interface TagKey : FragmentRef<String>

    @Test
    fun usePluralFragmentUnmasksListAndReactsToIndividualItemUpdates() = runComposeUiTest {
        val store = RelayStore(
            RecordSource(
                mapOf(
                    "t1" to Record("t1", "Tag", mutableMapOf("label" to RecordValue.ScalarValue("Kotlin"))),
                    "t2" to Record("t2", "Tag", mutableMapOf("label" to RecordValue.ScalarValue("Compose"))),
                ),
            ),
        )
        val env = RelayEnvironment(
            network = Network.create(fetchFn = { _, _ -> GraphQLResponse() }),
            store = store,
        )
        val tagFrag = object : RelayFragment<TagKey, String> {
            override val fragment = ReaderFragment("Tag_tag", "Tag", selections = listOf(ReaderSelection.ScalarField("label")))
            override fun parseData(raw: Map<String, Any?>): String = (raw["label"] as? String).orEmpty()
        }

        val refs = listOf("t1", "t2").map { id ->
            val raw = DefaultFragmentRef<String>(id, mapOf("Tag_tag" to emptyMap()))
            object : TagKey, FragmentRef<String> by raw {}
        }

        var latestLabels = emptyList<String>()
        setContent {
            RelayEnvironmentProvider(env) {
                latestLabels = usePluralFragment(tagFrag, refs)
            }
        }
        waitForIdle()
        assertEquals(listOf("Kotlin", "Compose"), latestLabels)

        env.commitUpdate { proxy ->
            proxy.get("t2")?.setValue("Jetpack Compose", "label")
        }
        waitForIdle()
        assertEquals(listOf("Kotlin", "Jetpack Compose"), latestLabels)
    }
}
