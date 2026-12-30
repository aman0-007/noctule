package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.audio.MonotonicClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.nanoseconds

class SlidingWindowCacheTest {
    // Starts just below overflow, because nanoTime has an arbitrary origin.
    private var now = Long.MAX_VALUE - 5
    private val cache = SlidingWindowCache<String, Int>(10.nanoseconds, 2, MonotonicClock { now })

    @Test
    fun `entries expire after the ttl and lookups do not extend it`() {
        cache["a"] = 1
        now += 9
        assertEquals(1, cache["a"])
        now += 1
        assertNull(cache["a"])
        assertEquals(0, cache.size)
    }

    @Test
    fun `oldest entry is evicted at capacity`() {
        cache["a"] = 1
        cache["b"] = 2
        cache["a"] = 3 // refreshes a, so b is now oldest
        cache["c"] = 4
        assertNull(cache["b"])
        assertEquals(3, cache["a"])
        assertEquals(4, cache["c"])
    }
}
