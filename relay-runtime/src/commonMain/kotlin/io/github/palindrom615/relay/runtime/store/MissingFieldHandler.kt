package io.github.palindrom615.relay.runtime.store

import io.github.palindrom615.relay.runtime.query.FragmentRef
import io.github.palindrom615.relay.runtime.query.RelayFragment

/**
 * Relay `MissingFieldHandler`: resolves missing fields from existing store records
 * without requiring a network round-trip (e.g. `Query.node(id: $id)`).
 */
public interface MissingFieldHandler {
    public fun handleLinked(
        fieldName: String,
        args: Map<String, Any?>,
        record: Record,
        store: RecordSource,
    ): DataID? = null

    public fun handleScalar(
        fieldName: String,
        args: Map<String, Any?>,
        record: Record,
        store: RecordSource,
    ): Any? = null
}

/**
 * Standard Relay `node(id: $id)` MissingFieldHandler.
 */
public object NodeMissingFieldHandler : MissingFieldHandler {
    override fun handleLinked(
        fieldName: String,
        args: Map<String, Any?>,
        record: Record,
        store: RecordSource,
    ): DataID? {
        if (record.id == ROOT_ID && fieldName == "node") {
            val id = args["id"] as? DataID ?: return null
            if (store.has(id) && !store.isDeleted(id)) {
                return id
            }
        }
        return null
    }
}

/**
 * Relay `@inline` fragment synchronous reader (`readInlineData`).
 */
public fun <TKey : FragmentRef<TData>, TData> readInlineData(
    store: RelayStore,
    fragment: RelayFragment<TKey, TData>,
    fragmentRef: TKey,
): TData {
    val vars = fragmentRef.__fragments[fragment.fragment.name] ?: emptyMap()
    val snapshot = store.lookup(
        SingularReaderSelector(
            dataID = fragmentRef.__id,
            node = fragment.fragment,
            variables = vars,
        ),
    )
    return fragment.parseData(snapshot.data ?: emptyMap())
}
