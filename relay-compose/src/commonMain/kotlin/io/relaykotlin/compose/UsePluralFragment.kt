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
 * Relay `@relay(plural: true)` hook: unmasks a list of [FragmentRef]s and subscribes
 * reactively to every referenced record in [RelayStore].
 */
@Composable
fun <TKey : FragmentRef<TData>, TData> usePluralFragment(
    fragment: RelayFragment<TKey, TData>,
    fragmentRefs: List<TKey>,
): List<TData> {
    val environment = useRelayEnvironment()
    val selectors = remember(fragment, fragmentRefs) {
        fragmentRefs.map { ref ->
            SingularReaderSelector(
                dataID = ref.__id,
                node = fragment.fragment,
                variables = ref.__fragments[fragment.fragment.name] ?: emptyMap(),
            )
        }
    }

    var snapshots by remember(environment, selectors) {
        mutableStateOf(selectors.map { environment.store.lookup(it) })
    }

    DisposableEffect(environment, selectors) {
        val current = selectors.map { environment.store.lookup(it) }
        snapshots = current
        val disposables = current.mapIndexed { index, snap ->
            environment.store.subscribe(snap) { next ->
                snapshots = snapshots.toMutableList().also { it[index] = next }
            }
        }
        onDispose {
            disposables.forEach { it.dispose() }
        }
    }

    return remember(snapshots, fragment) {
        snapshots.map { snap -> fragment.parseData(snap.data ?: emptyMap()) }
    }
}
