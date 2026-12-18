package io.relaykotlin.runtime.network

import io.relaykotlin.runtime.store.StorageKey

/**
 * Mirrors Meta Relay `RelayQueryResponseCache`: LRU + TTL cache for GraphQL network responses.
 */
class QueryResponseCache(
    private val size: Int = 100,
    private val ttlMs: Long = 60_000L,
    private val clock: () -> Long = { currentTimeMillis() },
) {
    private data class CacheEntry(
        val fetchTime: Long,
        val payload: GraphQLResponse,
    )

    private val entries = LinkedHashMap<String, CacheEntry>()

    fun get(queryID: String, variables: Map<String, Any?> = emptyMap()): GraphQLResponse? {
        val key = cacheKey(queryID, variables)
        val entry = entries.remove(key) ?: return null
        if (clock() - entry.fetchTime > ttlMs) {
            return null
        }
        // Re-insert to maintain LRU order
        entries[key] = entry
        return entry.payload
    }

    fun set(queryID: String, variables: Map<String, Any?> = emptyMap(), payload: GraphQLResponse) {
        if (size <= 0) return
        val key = cacheKey(queryID, variables)
        entries.remove(key)
        if (entries.size >= size) {
            val oldest = entries.keys.firstOrNull()
            if (oldest != null) entries.remove(oldest)
        }
        entries[key] = CacheEntry(fetchTime = clock(), payload = payload)
    }

    fun clear() {
        entries.clear()
    }

    private fun cacheKey(queryID: String, variables: Map<String, Any?>): String =
        StorageKey.format(queryID, variables)

    companion object {
        private var fallbackClock = 0L
        private fun currentTimeMillis(): Long = ++fallbackClock
    }
}
