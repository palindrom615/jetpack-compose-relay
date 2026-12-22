package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
class ComposeStabilitySkippabilityTest {

    @Stable
    interface StablePostKey : FragmentRef<String>

    private object PostTitleFragment : RelayFragment<StablePostKey, String> {
        override val fragment = ReaderFragment("PostTitle_post", "Post", selections = listOf(ReaderSelection.ScalarField("title")))
        override fun parseData(raw: Map<String, Any?>): String = (raw["title"] as? String).orEmpty()
    }

    @Composable
    private fun ChildCard(postRef: StablePostKey, onCompose: (String) -> Unit) {
        val title = useFragment(PostTitleFragment, postRef)
        onCompose(title)
    }

    @Test
    fun childUsingUseFragmentSkipsParentRecompositionAndRecomposesOnlyOnStoreChange() = runComposeUiTest {
        val store = RelayStore(
            RecordSource(mapOf("p1" to Record("p1", "Post", mutableMapOf("title" to RecordValue.ScalarValue("Initial"))))),
        )
        val env = RelayEnvironment(network = Network.create(fetchFn = { _, _ -> GraphQLResponse() }), store = store)
        val rawRef = DefaultFragmentRef<String>("p1", mapOf("PostTitle_post" to emptyMap()))
        val stableKey = object : StablePostKey, FragmentRef<String> by rawRef {}

        var parentState by mutableStateOf(0)
        var childRecompositions = 0
        var latestTitle = ""
        val onCompose: (String) -> Unit = { t ->
            childRecompositions++
            latestTitle = t
        }

        setContent {
            RelayEnvironmentProvider(env) {
                @Suppress("UNUSED_VARIABLE")
                val tick = parentState
                ChildCard(stableKey, onCompose)
            }
        }
        waitForIdle()
        assertEquals(1, childRecompositions)
        assertEquals("Initial", latestTitle)

        // Trigger 5 unrelated parent recompositions -> child must skip all of them
        repeat(5) {
            parentState++
            waitForIdle()
        }
        assertEquals(1, childRecompositions, "Child Composable must skip unrelated parent recompositions")

        // Mutate p1 in RelayStore -> child must recompose once with updated title
        env.commitUpdate { proxy -> proxy.get("p1")?.setValue("Updated", "title") }
        waitForIdle()
        assertEquals(2, childRecompositions)
        assertEquals("Updated", latestTitle)
    }
}
