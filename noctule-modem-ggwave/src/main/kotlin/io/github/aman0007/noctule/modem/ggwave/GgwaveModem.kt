package io.github.aman0007.noctule.modem.ggwave

import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemCapabilities
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.FrameClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * [AcousticModem] that speaks the sound format of `ggwave` v0.4.3 with a fixed length. Thread-safe.
 *
 * The modem itself holds no native memory; decoders do. Closing the modem refuses new work, but
 * decoders already open keep working and must be closed by their owners.
 *
 * @throws ModemException if the native library cannot be loaded, for example on an unsupported ABI
 */
public class GgwaveModem : AcousticModem {
    @Volatile
    private var closed = false

    init {
        try {
            GgwaveNative.load()
        } catch (e: LinkageError) {
            throw ModemException("The native modem library could not be loaded", e)
        }
    }

    override val capabilities: ModemCapabilities get() = GgwaveCapabilities

    override fun encode(payload: ByteArray, profile: ModemProfile): FloatArray {
        check(!closed) { "Modem is closed" }
        requireNotNull(FrameClass.ofSize(payload.size)) { "No frame class has ${payload.size} bytes" }
        return nativeCall { GgwaveNative.encode(profile.nativeId, payload) }
    }

    override fun openDecoder(config: DecoderConfig): AcousticModem.Decoder {
        check(!closed) { "Modem is closed" }
        val profiles = config.profiles.map { it.nativeId }.toIntArray()
        val sizes = config.frameClasses.map { it.bytes }.toIntArray()
        return GgwaveDecoder(nativeCall { GgwaveNative.openDecoder(profiles, sizes) })
    }

    override fun close() {
        closed = true
    }
}

internal object GgwaveCapabilities : ModemCapabilities {
    override val sampleRateHz: Int = 48_000
    override val profiles: Set<ModemProfile> = ModemProfile.entries.toSet()

    override fun airtime(frameClass: FrameClass, profile: ModemProfile): Duration =
        (sampleCount(frameClass, profile) * 1_000_000L / sampleRateHz).microseconds

    fun sampleCount(frameClass: FrameClass, profile: ModemProfile): Int {
        val bytesPerSymbol = if (profile == ModemProfile.NARROWBAND) 1 else 3
        val framesPerSymbol = when (profile) {
            ModemProfile.ROBUST -> 9
            ModemProfile.BALANCED -> 6
            ModemProfile.FAST, ModemProfile.NARROWBAND -> 3
        }
        // ggwave's Reed-Solomon parity size for payloads of at least 4 bytes.
        val parity = maxOf(4, 2 * (frameClass.bytes / 5))
        val symbols = (frameClass.bytes + parity + bytesPerSymbol - 1) / bytesPerSymbol
        return symbols * framesPerSymbol * SAMPLES_PER_FRAME
    }

    private const val SAMPLES_PER_FRAME = 1024
}

internal inline fun <T> nativeCall(block: () -> T): T = try {
    block()
} catch (e: RuntimeException) {
    throw ModemException("The modem failed: ${e.message}", e)
}
