@file:OptIn(io.github.palindrom615.relay.runtime.RelayInternalApi::class)

package io.github.palindrom615.relay.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.RelayFragment
import io.github.palindrom615.relay.runtime.store.MissingFragmentDataException
import io.github.palindrom615.relay.runtime.store.SingularReaderSelector
import io.github.palindrom615.relay.runtime.store.Snapshot

/**
 * Relay `@relay(plural: true)` hook: unmasks a list of [FragmentRef]s and
 * subscribes reactively to every referenced record in the store. Throws
 * [MissingFragmentDataException] if any item's data is missing or deleted;
 * see [usePluralFragmentOrNull] for nullable items.
 */
@Composable
public fun <TKey : FragmentRef<TData>, TData> usePluralFragment(
    fragment: RelayFragment<TKey, TData>,
    fragmentRefs: List<TKey>,
): List<TData> = usePluralFragmentInternal(fragment, fragmentRefs).mapIndexed { index, data ->
    data ?: throw MissingFragmentDataException(fragment.fragment.name, fragmentRefs[index].__id)
}

/** Nullable-item variant: null refs (or deleted records) map to null data. */
@Composable
public fun <TKey : FragmentRef<TData>, TData> usePluralFragmentOrNull(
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

    // Parity item 26: one lookup per item per mount (version-guarded
    // subscription, as in useFragment), and per-item parseData caching
    // below so one changed item does not re-parse the whole list.
    var snapshotsState by remember(environment, selectors) {
        mutableStateOf(
            selectors.map { it?.let { sel -> environment.store.lookupWithVersion(sel) } },
        )
    }
    val snapshots = snapshotsState.map { it?.first }

    DisposableEffect(environment, selectors) {
        // Loop8: per-item atomic registration (subscribeCurrent);
        // a publish between composition and effect reconciles that
        // item's state from the re-read instead of being lost.
        val disposables = selectors.mapIndexedNotNull { index, sel ->
            sel?.let {
                environment.store.subscribeCurrent(
                    selector = it,
                    initial = snapshotsState[index],
                    onCurrent = { fresh, version ->
                        snapshotsState = snapshotsState.toMutableList().also { list ->
                            list[index] = fresh to version
                        }
                    },
                ) { next, version ->
                    snapshotsState = snapshotsState.toMutableList().also { list ->
                        list[index] = next to version
                    }
                }
            }
        }
        onDispose {
            disposables.forEach { it.dispose() }
        }
    }

    // Client-edge waterfall (loop6 L6-1), as in useFragment: fetch
    // missing client edges per item; partial data renders meanwhile.
    var clientEdgeError by remember(environment, selectors) {
        mutableStateOf<Throwable?>(null)
    }
    val missingEdgeKey = snapshots.joinToString(";") { snap ->
        snap?.missingClientEdgeKey() ?: ""
    }
    LaunchedEffect(environment, selectors, missingEdgeKey) {
        if (missingEdgeKey.isNotBlank()) {
            // Loop8: clear the previous failure on a new trigger and
            // retry transient failures a bounded number of times, as
            // in useFragment — never a permanent throw.
            clientEdgeError = null
            try {
                fetchClientEdgesWithRetry {
                    for ((index, sel) in selectors.withIndex()) {
                        if (sel != null &&
                            snapshots.getOrNull(index)?.missingClientEdges?.isNotEmpty() == true
                        ) {
                            environment.fetchMissingClientEdges(sel)
                        }
                    }
                }
                clientEdgeError = null
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                clientEdgeError = t
            }
        } else {
            clientEdgeError = null
        }
    }
    if (missingEdgeKey.isNotBlank()) {
        clientEdgeError?.let { throw it }
    }

    val parseCaches = remember(fragment) {
        mutableMapOf<String, ParsedDataCache<TData>>()
    }
    return remember(snapshots, fragment, fragmentRefs) {
        if (parseCaches.size > fragmentRefs.size * 2 + 16) parseCaches.clear()
        snapshots.mapIndexed { index, snap ->
            val ref = fragmentRefs[index] ?: return@mapIndexed null
            if (snap == null ||
                (snap.isMissingData && !snap.isMissingOnlyClientEdges)
            ) {
                throw MissingFragmentDataException(fragment.fragment.name, ref.__id)
            }
            snap.data?.let { raw ->
                parseCaches.getOrPut(ref.__id) {
                    ParsedDataCache { fragment.parseData(it) }
                }.parse(raw)
            }
        }
    }
}
