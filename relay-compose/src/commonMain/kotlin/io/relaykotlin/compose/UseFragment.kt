@file:OptIn(io.relaykotlin.runtime.RelayInternalApi::class)

package io.relaykotlin.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
 *
 * Client edges to server objects (loop6 L6-1) are the exception: when
 * the only missing data is a client edge (`@waterfall` selection whose
 * target is not fetched yet), partial data renders (the edge field
 * parses as null) while the compiler-generated client-edge query is
 * fetched, then the subscription recomposes with the completed data —
 * the Compose equivalent of React Relay suspending on
 * `missingClientEdges`. A fetch failure is thrown from composition.
 */
@Composable
public fun <TKey : FragmentRef<TData>, TData> useFragment(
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
public fun <TKey : FragmentRef<TData>, TData> useFragmentOrNull(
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

    // Parity item 26: one lookup per mount. The snapshot is read with
    // the store change-version; the effect subscribes to that same
    // snapshot when the store has not changed since composition, and
    // only re-looks-up when it has (no missed update in between).
    var snapshotState by remember(environment, selector) {
        mutableStateOf<Pair<Snapshot, Long>?>(
            selector?.let { environment.store.lookupWithVersion(it) },
        )
    }
    val snapshot = snapshotState?.first

    DisposableEffect(environment, selector) {
        val sub = selector?.let { sel ->
            val (initial, version) = snapshotState
                ?: environment.store.lookupWithVersion(sel).also { snapshotState = it }
            val current = if (environment.store.changeVersion == version) {
                initial
            } else {
                environment.store.lookupWithVersion(sel)
                    .also { snapshotState = it }.first
            }
            environment.store.subscribe(current) { next ->
                snapshotState = next to environment.store.changeVersion
            }
        }
        onDispose { sub?.dispose() }
    }

    // Client-edge waterfall (loop6 L6-1): fetch missing client edges
    // for this fragment; completion publishes into the store and the
    // subscription above recomposes with the completed snapshot.
    var clientEdgeError by remember(environment, selector) {
        mutableStateOf<Throwable?>(null)
    }
    val missingEdgeKey = snapshot?.missingClientEdges
        ?.joinToString(",") { "${it.operationName}:${it.targetID}" }
        ?: ""
    LaunchedEffect(environment, selector, missingEdgeKey) {
        if (selector != null && missingEdgeKey.isNotEmpty()) {
            try {
                environment.fetchMissingClientEdges(selector)
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                clientEdgeError = t
            }
        }
    }
    clientEdgeError?.let { throw it }

    if (fragmentRef == null || selector == null) return null
    val currentSnapshot = snapshot ?: environment.store.lookup(selector)
    if (currentSnapshot.isMissingData && !currentSnapshot.isMissingOnlyClientEdges) {
        throw MissingFragmentDataException(fragmentName, fragmentRef.__id)
    }
    val rawData = currentSnapshot.data ?: return null // deleted record
    val parseCache = remember(fragment) { ParsedDataCache<TData> { fragment.parseData(it) } }
    return remember(rawData, fragment) {
        parseCache.parse(rawData)
    }
}

/**
 * Single-entry parseData cache (parity item 26): reuses the parsed
 * result when the raw snapshot data is identical or equal to the last
 * parsed input, so duplicate lookup/parse paths (subscription callback
 * + post-fetch lookup, recomposition with an equal snapshot) parse
 * once. Equality is structural over the raw map; identity hits first.
 */
internal class ParsedDataCache<TData>(
    private val parser: (Map<String, Any?>) -> TData,
) {
    private var lastRaw: Map<String, Any?>? = null
    private var lastParsed: TData? = null
    private var hasParsed = false

    fun parse(raw: Map<String, Any?>): TData {
        if (hasParsed && (raw === lastRaw || raw == lastRaw)) {
            @Suppress("UNCHECKED_CAST")
            return lastParsed as TData
        }
        val parsed = parser(raw)
        lastRaw = raw
        lastParsed = parsed
        hasParsed = true
        return parsed
    }
}
