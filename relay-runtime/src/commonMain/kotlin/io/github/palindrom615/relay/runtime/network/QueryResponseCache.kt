package io.github.palindrom615.relay.runtime.network

import io.github.palindrom615.relay.runtime.store.StorageKey
import io.github.palindrom615.relay.runtime.store.StoreLock

/**
 * Mirrors Meta Relay `RelayQueryResponseCache`: LRU + TTL cache for GraphQL
 * network responses (parity item 19).
 *
 * The default [clock] is the platform wall clock ([currentTimeMillis]), so
 * [ttlMs] is real elapsed time. (It previously defaulted to a per-call
 * counter, which made the TTL effectively inert.) Pass a fake [clock] in
 * tests for deterministic expiry.
 *
 * Integration: pass an instance as
 * [io.github.palindrom615.relay.runtime.environment.RelayEnvironment.queryResponseCache]
 * (or via the `relayEnvironment { }` builder) and query execution consults
 * it before the network — the equivalent of wiring Relay's cache into the
 * network layer. It is opt-in (null by default), as in JS where the cache
 * only exists if the network function uses it. Mutations and subscriptions
 * are never cached, and responses carrying GraphQL `errors` are not stored.
 *
 * Thread-safe: all operations are serialized on an internal lock.
 */
public class QueryResponseCache(
    private val size: Int = 100,
    private val ttlMs: Long = 60_000L,
    private val clock: () -> Long = { currentTimeMillis() },
) {
    private data class CacheEntry(
        val fetchTime: Long,
        val payload: GraphQLResponse,
    )

    private val lock = StoreLock()
    private val entries = LinkedHashMap<String, CacheEntry>()

    public fun get(queryID: String, variables: Map<String, Any?> = emptyMap()): GraphQLResponse? =
        lock.withLock {
            val key = cacheKey(queryID, variables)
            val entry = entries.remove(key) ?: return@withLock null
            if (clock() - entry.fetchTime > ttlMs) {
                return@withLock null
            }
            // Re-insert to maintain LRU order
            entries[key] = entry
            entry.payload
        }

    public fun set(queryID: String, variables: Map<String, Any?> = emptyMap(), payload: GraphQLResponse) {
        if (size <= 0) return
        lock.withLock {
            val key = cacheKey(queryID, variables)
            entries.remove(key)
            while (entries.size >= size) {
                val oldest = entries.keys.firstOrNull() ?: break
                entries.remove(oldest)
            }
            entries[key] = CacheEntry(fetchTime = clock(), payload = payload)
        }
    }

    public fun clear() {
        lock.withLock { entries.clear() }
    }

    private fun cacheKey(queryID: String, variables: Map<String, Any?>): String =
        StorageKey.formatCacheKey(queryID, variables)
}
