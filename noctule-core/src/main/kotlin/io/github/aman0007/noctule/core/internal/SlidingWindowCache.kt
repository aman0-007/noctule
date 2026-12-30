package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.audio.MonotonicClock
import kotlin.time.Duration

/**
 * Remembers entries for a fixed [ttl]. Lookups do not extend an entry's life, so replaying a frame
 * cannot keep it cached. Bounded: the oldest entry goes first. Not thread-safe.
 */
internal class SlidingWindowCache<K : Any, V : Any>(
    ttl: Duration,
    private val maxEntries: Int,
    private val clock: MonotonicClock,
) {
    private class Entry<V>(val value: V, val storedAt: Long)

    private val ttlNanos = ttl.inWholeNanoseconds
    private val entries = LinkedHashMap<K, Entry<V>>()

    init {
        require(ttlNanos > 0) { "ttl must be positive" }
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    val size: Int get() = entries.size

    operator fun get(key: K): V? {
        evictExpired()
        return entries[key]?.value
    }

    operator fun set(key: K, value: V) {
        evictExpired()
        entries.remove(key) // Re-insert at the end so iteration order stays oldest first.
        if (entries.size >= maxEntries) entries.remove(entries.keys.first())
        entries[key] = Entry(value, clock.nanos())
    }

    fun remove(key: K): V? {
        evictExpired()
        return entries.remove(key)?.value
    }

    /** Unexpired values, newest first. */
    fun valuesSnapshot(): List<V> {
        evictExpired()
        return entries.values.map { it.value }.asReversed()
    }

    private fun evictExpired() {
        val now = clock.nanos()
        val iterator = entries.values.iterator()
        while (iterator.hasNext() && now - iterator.next().storedAt >= ttlNanos) iterator.remove()
    }
}
