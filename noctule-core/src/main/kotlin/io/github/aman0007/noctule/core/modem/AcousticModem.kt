package io.github.aman0007.noctule.core.modem

import io.github.aman0007.noctule.core.wire.FrameClass
import kotlin.time.Duration

/**
 * Speed against echo tolerance. `ggwave` names are in brackets.
 * Simulated echo results are in `docs/WIRE_FORMAT.md`.
 */
public enum class ModemProfile {
    /** Slowest; for echoey venues. [Ultrasound Normal] */
    ROBUST,

    /** The default. [Ultrasound Fast] */
    BALANCED,

    /** Opt-in. Unreliable in echoey rooms. [Ultrasound Fastest] */
    FAST,

    /** Fallback slot for speakers that roll off above 16.5 kHz. Never chosen automatically. */
    NARROWBAND,
    ;

    /** The profile to fall back to when this one does not get through, or null. */
    public val slower: ModemProfile?
        get() = when (this) {
            BALANCED, FAST -> ROBUST
            ROBUST, NARROWBAND -> null
        }

    /** What to listen for, so that a sender may slow down: this profile and [slower]. */
    public val withSlower: Set<ModemProfile> get() = setOfNotNull(this, slower)

    public companion object {
        public val DEFAULT: ModemProfile = BALANCED
    }
}

/** Swappable modem. Implementation types must not leak through this interface. */
public interface AcousticModem : AutoCloseable {
    public val capabilities: ModemCapabilities

    /**
     * Returns the full mono waveform for [payload], whose size must match a [FrameClass].
     * @throws ModemException if the underlying engine fails
     */
    public fun encode(payload: ByteArray, profile: ModemProfile = ModemProfile.DEFAULT): FloatArray

    /** Opens an independent decoder. The caller must close it. */
    public fun openDecoder(config: DecoderConfig): Decoder

    /** Stateful streaming decoder. Not thread-safe: confine it to one coroutine. */
    public interface Decoder : AutoCloseable {
        /** Consumes the first [length] samples and returns payloads completed by them. Not CRC-checked. */
        public fun decode(pcm: FloatArray, length: Int = pcm.size): List<RawPayload>

        /** Forgets partially received audio. */
        public fun reset()
    }
}

public interface ModemCapabilities {
    public val sampleRateHz: Int
    public val profiles: Set<ModemProfile>
    public fun airtime(frameClass: FrameClass, profile: ModemProfile): Duration
}

/** Restricts what a decoder listens for. Narrower is cheaper and gives fewer false decodes. */
public data class DecoderConfig(
    val profiles: Set<ModemProfile>,
    val frameClasses: Set<FrameClass>,
) {
    init {
        require(profiles.isNotEmpty()) { "At least one profile is required" }
        require(frameClasses.isNotEmpty()) { "At least one frame class is required" }
    }
}

public class RawPayload(
    public val bytes: ByteArray,
    public val profile: ModemProfile,
    /** Null if the modem cannot estimate it. */
    public val snrDb: Float? = null,
)

public class ModemException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
