package io.github.aman0007.noctule.core.audio

/**
 * Measures energy in the modem's band. Fixed-length frames have no start marker, so this is what
 * drives listen-before-talk. Stateful (it tracks the noise floor): use one instance per session.
 */
public interface ChannelSensor {
    public fun process(pcm: FloatArray, length: Int = pcm.size): ChannelState
}

public data class ChannelState(
    val busy: Boolean,
    val bandLevelDb: Float,
    /** In-band level above the tracked noise floor. */
    val snrDb: Float,
)
