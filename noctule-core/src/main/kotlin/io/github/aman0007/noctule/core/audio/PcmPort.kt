package io.github.aman0007.noctule.core.audio

import kotlinx.coroutines.flow.Flow

/**
 * Microphone and speaker access, implemented by `noctule-audio`.
 * All audio is mono float PCM at the modem's sample rate.
 */
public interface PcmPort {
    /** Cold: each collection opens the microphone and closes it when cancelled. */
    public val input: Flow<PcmChunk>

    /** Plays [pcm] and returns once it has left the speaker, not merely been buffered. */
    public suspend fun play(pcm: FloatArray)

    /** The same at [volume], from 0 to 1, on top of the device's own volume. */
    public suspend fun play(pcm: FloatArray, volume: Float): Unit =
        play(if (volume == 1f) pcm else FloatArray(pcm.size) { pcm[it] * volume })

    /**
     * Silences output and restores anything changed for the burst, such as media volume.
     * Called after every [play], including failed and cancelled ones, in a non-cancellable context.
     * Must be idempotent and must not block indefinitely.
     */
    public suspend fun stop()
}

/** One microphone buffer. The producer must not reuse [samples] after emitting it. */
public class PcmChunk(
    public val samples: FloatArray,
    /** When the first sample was captured, on the same clock as [MonotonicClock]. */
    public val captureNanos: Long,
    public val length: Int = samples.size,
) {
    init {
        require(length in 0..samples.size) { "length $length exceeds buffer of ${samples.size}" }
    }
}

/** Defaults to [System.nanoTime], which matches Android's `AudioTimestamp.TIMEBASE_MONOTONIC`. */
public fun interface MonotonicClock {
    public fun nanos(): Long

    public companion object {
        public val SYSTEM: MonotonicClock = MonotonicClock { System.nanoTime() }
    }
}

public class NoctuleAudioException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
