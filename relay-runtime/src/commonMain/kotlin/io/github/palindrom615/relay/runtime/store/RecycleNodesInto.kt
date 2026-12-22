package io.github.palindrom615.relay.runtime.store

/**
 * Mirrors Meta Relay's `recycleNodesInto`: recursively reuses unchanged [Map] and [List]
 * references (`===`) from [prevData] when constructing [nextData], minimizing downstream
 * Jetpack Compose recompositions.
 */
@Suppress("UNCHECKED_CAST")
public fun recycleNodesInto(prevData: Any?, nextData: Any?): Any? {
    if (prevData === nextData) return prevData
    if (prevData == null || nextData == null) return nextData

    if (prevData is List<*> && nextData is List<*>) {
        var canRecycle = prevData.size == nextData.size
        val result = ArrayList<Any?>(nextData.size)
        for (i in nextData.indices) {
            val prevItem = if (i < prevData.size) prevData[i] else null
            val nextItem = nextData[i]
            val recycled = recycleNodesInto(prevItem, nextItem)
            result.add(recycled)
            if (canRecycle && recycled !== prevItem) {
                canRecycle = false
            }
        }
        return if (canRecycle) prevData else result
    }

    if (prevData is Map<*, *> && nextData is Map<*, *>) {
        var canRecycle = prevData.size == nextData.size
        val result = LinkedHashMap<Any?, Any?>(nextData.size)
        for ((k, nextVal) in nextData) {
            val hasPrev = prevData.containsKey(k)
            val prevVal = if (hasPrev) prevData[k] else null
            val recycled = if (hasPrev) recycleNodesInto(prevVal, nextVal) else nextVal
            result[k] = recycled
            if (canRecycle && (!hasPrev || recycled !== prevVal)) {
                canRecycle = false
            }
        }
        return if (canRecycle) prevData else result
    }

    return if (prevData == nextData) prevData else nextData
}
