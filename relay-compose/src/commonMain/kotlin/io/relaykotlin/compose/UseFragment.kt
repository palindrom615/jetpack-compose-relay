package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.RelayFragment
import io.relaykotlin.runtime.store.SingularReaderSelector

/**
 * Unmasks a [FragmentRef] by reading its fragment fields from [RelayStore]
 * and subscribing to reactive updates for only the records this fragment depends on.
 */
@Composable
fun <TKey : FragmentRef<TData>, TData> useFragment(
    fragment: RelayFragment<TKey, TData>,
    fragmentRef: TKey,
): TData {
    val environment = useRelayEnvironment()
    val fragmentName = fragment.fragment.name
    require(fragmentRef.__fragments.containsKey(fragmentName)) {
        "Relay Data Masking error: FragmentRef for record '${fragmentRef.__id}' does not contain " +
            "spread '...$fragmentName'. Available spreads: ${fragmentRef.__fragments.keys}. " +
            "Did you forget to spread '...$fragmentName' in the parent query or fragment?"
    }
    val fragmentVariables = fragmentRef.__fragments[fragmentName] ?: emptyMap()
    val selector = remember(fragment, fragmentRef.__id, fragmentVariables) {
        SingularReaderSelector(
            dataID = fragmentRef.__id,
            node = fragment.fragment,
            variables = fragmentVariables,
        )
    }

    var snapshot by remember(environment, selector) {
        mutableStateOf(environment.store.lookup(selector))
    }

    DisposableEffect(environment, selector) {
        val current = environment.store.lookup(selector)
        snapshot = current
        val sub = environment.store.subscribe(current) { next ->
            snapshot = next
        }
        onDispose { sub.dispose() }
    }

    val rawData = snapshot.data ?: emptyMap()
    return remember(rawData, fragment) {
        fragment.parseData(rawData)
    }
}
