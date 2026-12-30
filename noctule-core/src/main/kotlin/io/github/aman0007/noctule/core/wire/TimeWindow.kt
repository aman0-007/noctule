package io.github.aman0007.noctule.core.wire

/**
 * Time buckets for token expiry.
 *
 * The wire carries only the low byte, which repeats every 256 buckets (about 2 h 8 min at 30 s).
 * Verifiers must [reconstruct] the full bucket and MAC all 64 bits of it. MACing the wire byte
 * alone would make an expired token valid again on every wrap.
 */
public object TimeWindow {
    public const val BUCKET_SECONDS: Long = 30
    public const val DEFAULT_SKEW: Int = 1

    public fun bucketAt(epochSeconds: Long): Long = Math.floorDiv(epochSeconds, BUCKET_SECONDS)

    public fun toWire(bucket: Long): Int = (bucket and 0xFF).toInt()

    /** The bucket within [skew] of [currentBucket] whose low byte is [wireWindow], or null if expired. */
    public fun reconstruct(wireWindow: Int, currentBucket: Long, skew: Int = DEFAULT_SKEW): Long? {
        require(wireWindow in 0..0xFF) { "wireWindow must fit in 8 bits: $wireWindow" }
        require(skew in 0..127) { "skew must be in 0..127 to be unambiguous: $skew" }
        val start = if (currentBucket < Long.MIN_VALUE + skew) Long.MIN_VALUE else currentBucket - skew
        val end = if (currentBucket > Long.MAX_VALUE - skew) Long.MAX_VALUE else currentBucket + skew
        return (start..end).firstOrNull { toWire(it) == wireWindow }
    }
}
