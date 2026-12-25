package dev.sonicsdk.audio.internal

/** A frame position and the `System.nanoTime` at which it was at the speaker or microphone. */
internal class FrameTimestamp(val frame: Long, val nanos: Long)

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val MS = 1_000_000L

internal fun framesToNanos(frames: Long, sampleRateHz: Int): Long = frames * NANOS_PER_SECOND / sampleRateHz
internal fun nanosToFrames(nanos: Long, sampleRateHz: Int): Long = nanos * sampleRateHz / NANOS_PER_SECOND

/**
 * Works out when a burst has left the speaker.
 *
 * The playback head says what the mixer has consumed, which runs ahead of the speaker by the output
 * latency. Timestamps say what has been presented, but some devices report none or nonsense, so
 * they are checked against the head. Without a usable one, a fixed latency is added.
 */
internal class PlaybackDrain(
    private val totalFrames: Long,
    private val sampleRateHz: Int,
    private val fallbackLatencyNanos: Long,
) {
    /** Output latency from the last usable timestamp. Null means the fallback was used. */
    var measuredLatencyNanos: Long? = null
        private set
    private var headFinishedAt: Long? = null

    fun isDrained(headFrames: Long, timestamp: FrameTimestamp?, now: Long): Boolean {
        val presented = timestamp?.let { presentedFrames(it, headFrames, now) }
        if (presented != null) {
            measuredLatencyNanos = framesToNanos(headFrames - presented, sampleRateHz)
            return presented >= totalFrames
        }
        if (headFrames < totalFrames) return false
        val finishedAt = headFinishedAt ?: now.also { headFinishedAt = it }
        return now - finishedAt >= (measuredLatencyNanos ?: fallbackLatencyNanos)
    }

    private fun presentedFrames(timestamp: FrameTimestamp, headFrames: Long, now: Long): Long? {
        val age = now - timestamp.nanos
        if (timestamp.frame <= 0 || age !in -50 * MS..1_000 * MS) return null
        val presented = timestamp.frame + nanosToFrames(age, sampleRateHz)
        val latency = framesToNanos(headFrames - presented, sampleRateHz)
        // Slightly negative is normal, because the head only moves once per mixer period.
        if (latency !in -60 * MS..1_000 * MS) return null
        return minOf(presented, headFrames)
    }
}

/** Dates microphone buffers. Late dating would let our own echo past the discard window. */
internal class CaptureClock(private val sampleRateHz: Int, private val bufferNanos: Long) {
    /** When frame [startFrame] was captured, for a buffer of [frameCount] frames read at [now]. */
    fun captureNanos(startFrame: Long, frameCount: Int, timestamp: FrameTimestamp?, now: Long): Long {
        val duration = framesToNanos(frameCount.toLong(), sampleRateHz)
        if (timestamp != null) {
            val start = timestamp.nanos + framesToNanos(startFrame - timestamp.frame, sampleRateHz)
            // Audio cannot come from the future, or be much older than the buffer it waited in.
            val age = now - (start + duration)
            if (age in -5 * MS..bufferNanos + PIPELINE_ALLOWANCE_NANOS) return start
        }
        return now - duration - ASSUMED_INPUT_LATENCY_NANOS
    }

    private companion object {
        const val ASSUMED_INPUT_LATENCY_NANOS = 40 * MS

        /** Time from the microphone to our buffer, and for this process to get scheduled. */
        const val PIPELINE_ALLOWANCE_NANOS = 1_000 * MS
    }
}
