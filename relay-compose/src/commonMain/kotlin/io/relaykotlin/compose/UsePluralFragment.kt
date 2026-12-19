package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.relaykotlin.runtime.query.FragmentRef
import io.relaykotlin.runtime.query.RelayFragment
import io.relaykotlin.runtime.store.MissingFragmentDataException
import io.relaykotlin.runtime.store.SingularReaderSelector
import io.relaykotlin.runtime.store.Snapshot

/**
 * Relay `@relay(plural: true)` hook: unmasks a list of [FragmentRef]s and
 * subscribes reactively to every referenced record in the store. Throws
 * [MissingFragmentDataException] if any item's data is missing or deleted;
 * see [usePluralFragmentOrNull] for nullable items.
 */
@Composable
fun <TKey : FragmentRef<TData>, TData> usePluralFragment(
    fragment: RelayFragment<TKey, TData>,
    fragmentRefs: List<TKey>,
): List<TData> = usePluralFragmentInternal(fragment, fragmentRefs).mapIndexed { index, data ->
    data ?: throw MissingFragmentDataException(fragment.fragment.name, fragmentRefs[index].__id)
}

/** Nullable-item variant: null refs (or deleted records) map to null data. */
@Composable
fun <TKey : FragmentRef<TData>, TData> usePluralFragmentOrNull(
    fragment: RelayFragment<TKey, TData>,
    fragmentRefs: List<TKey?>,
): List<TData?> = usePluralFragmentInternal(fragment, fragmentRefs)

@Composable
internal fun <TKey : FragmentRef<TData>, TData> usePluralFragmentInternal(
    fragment: RelayFragment<TKey, TData>,
    fragmentRefs: List<TKey?>,
): List<TData?> {
    val environment = useRelayEnvironment()
    val selectors = remember(fragment, fragmentRefs) {
        fragmentRefs.map { ref ->
            ref?.let {
                SingularReaderSelector(
                    dataID = it.__id,
                    node = fragment.fragment,
                    variables = it.__fragments[fragment.fragment.name] ?: emptyMap(),
                )
            }
        }
    }

    var snapshots by remember(environment, selectors) {
        mutableStateOf<List<Snapshot?>>(selectors.map { it?.let { sel -> environment.store.lookup(sel) } })
    }

    DisposableEffect(environment, selectors) {
        val current = selectors.map { it?.let { sel -> environment.store.lookup(sel) } }
        snapshots = current
        val disposables = current.mapIndexedNotNull { index, snap ->
            snap?.let {
                environment.store.subscribe(it) { next ->
                    snapshots = snapshots.toMutableList().also { list -> list[index] = next }
                }
            }
        }
        onDispose {
            disposables.forEach { it.dispose() }
        }
    }

    return remember(snapshots, fragment, fragmentRefs) {
        snapshots.mapIndexed { index, snap ->
            val ref = fragmentRefs[index] ?: return@mapIndexed null
            if (snap == null || snap.isMissingData) {
                throw MissingFragmentDataException(fragment.fragment.name, ref.__id)
            }
            snap.data?.let { fragment.parseData(it) }
        }
    }
}
