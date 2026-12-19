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
 * Unmasks a [FragmentRef] by reading its fragment fields from the store
 * and subscribing to reactive updates for only the records this fragment
 * depends on.
 *
 * Throws [MissingFragmentDataException] when the fragment's data is missing
 * from the store or its record was deleted, instead of silently parsing an
 * empty map into default values (React Relay suspends here). Use
 * [useFragmentOrNull] for a nullable fragment ref.
 */
@Composable
fun <TKey : FragmentRef<TData>, TData> useFragment(
    fragment: RelayFragment<TKey, TData>,
    fragmentRef: TKey,
): TData = useFragmentInternal(fragment, fragmentRef)
    ?: throw MissingFragmentDataException(fragment.fragment.name, fragmentRef.__id)

/**
 * Nullable-ref variant of [useFragment], mirroring React Relay's
 * `useFragment(fragment, null) === null`: returns `null` for a null
 * [fragmentRef] or a deleted record, and still throws
 * [MissingFragmentDataException] when data was never fetched.
 */
@Composable
fun <TKey : FragmentRef<TData>, TData> useFragmentOrNull(
    fragment: RelayFragment<TKey, TData>,
    fragmentRef: TKey?,
): TData? = useFragmentInternal(fragment, fragmentRef)

@Composable
internal fun <TKey : FragmentRef<TData>, TData> useFragmentInternal(
    fragment: RelayFragment<TKey, TData>,
    fragmentRef: TKey?,
): TData? {
    val environment = useRelayEnvironment()
    val fragmentName = fragment.fragment.name
    if (fragmentRef != null) {
        require(fragmentRef.__fragments.containsKey(fragmentName)) {
            "Relay Data Masking error: FragmentRef for record '${fragmentRef.__id}' does not contain " +
                "spread '...$fragmentName'. Available spreads: ${fragmentRef.__fragments.keys}. " +
                "Did you forget to spread '...$fragmentName' in the parent query or fragment?"
        }
    }
    val fragmentVariables = fragmentRef?.__fragments?.get(fragmentName) ?: emptyMap()
    val selector = remember(fragment, fragmentRef?.__id, fragmentVariables) {
        fragmentRef?.let {
            SingularReaderSelector(
                dataID = it.__id,
                node = fragment.fragment,
                variables = fragmentVariables,
            )
        }
    }

    var snapshot by remember(environment, selector) {
        mutableStateOf<Snapshot?>(selector?.let { environment.store.lookup(it) })
    }

    DisposableEffect(environment, selector) {
        val sub = selector?.let { sel ->
            val current = environment.store.lookup(sel)
            snapshot = current
            environment.store.subscribe(current) { next -> snapshot = next }
        }
        onDispose { sub?.dispose() }
    }

    if (fragmentRef == null || selector == null) return null
    val currentSnapshot = snapshot ?: environment.store.lookup(selector)
    if (currentSnapshot.isMissingData) {
        throw MissingFragmentDataException(fragmentName, fragmentRef.__id)
    }
    val rawData = currentSnapshot.data ?: return null // deleted record
    return remember(rawData, fragment) {
        fragment.parseData(rawData)
    }
}
