package io.github.aman0007.noctule.core.fakes

import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemCapabilities
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.modem.RawPayload
import io.github.aman0007.noctule.core.wire.FrameClass
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

const val SAMPLES_PER_MS = 8

/**
 * Deterministic modem with real `ggwave` airtimes. A frame is a marker symbol followed by one
 * constant-level symbol per byte, so overlapping signals sum and corrupt each other.
 */
class FakeModem : AcousticModem {
    val decoders = mutableListOf<FakeDecoder>()
    val encoded = mutableListOf<ByteArray>()
    var encodeFailure: Exception? = null

    override val capabilities = object : ModemCapabilities {
        override val sampleRateHz = SAMPLES_PER_MS * 1000
        override val profiles = setOf(ModemProfile.ROBUST, ModemProfile.BALANCED, ModemProfile.FAST)
        override fun airtime(frameClass: FrameClass, profile: ModemProfile): Duration = when (profile) {
            ModemProfile.ROBUST -> listOf(1152, 2112, 3840)
            ModemProfile.BALANCED -> listOf(768, 1408, 2560)
            else -> listOf(384, 704, 1280)
        }[frameClass.ordinal].milliseconds
    }

    override fun encode(payload: ByteArray, profile: ModemProfile): FloatArray {
        encodeFailure?.let { throw it }
        encoded += payload
        val frameClass = checkNotNull(FrameClass.ofSize(payload.size))
        val length = samplesFor(frameClass, profile)
        val symbol = length / (payload.size + 1)
        return FloatArray(length) { i ->
            when (val index = i / symbol) {
                0 -> marker(frameClass, profile).toFloat()
                in 1..payload.size -> (payload[index - 1].toInt() and 0xFF) + 1f
                else -> 1f
            }
        }
    }

    override fun openDecoder(config: DecoderConfig) = FakeDecoder(config).also { decoders += it }

    override fun close() = Unit

    private fun samplesFor(frameClass: FrameClass, profile: ModemProfile) =
        capabilities.airtime(frameClass, profile).inWholeMilliseconds.toInt() * SAMPLES_PER_MS

    private fun marker(frameClass: FrameClass, profile: ModemProfile) =
        1000 + frameClass.ordinal * 10 + profile.ordinal

    inner class FakeDecoder(val config: DecoderConfig) : AcousticModem.Decoder {
        var closeCount = 0
        var nonSilentSamples = 0

        private var receiving: Pair<FrameClass, ModemProfile>? = null
        private var position = 0
        private var bytes = ByteArray(0)

        override fun decode(pcm: FloatArray, length: Int): List<RawPayload> {
            check(closeCount == 0) { "decode after close: a use-after-free in the native modem" }
            val out = mutableListOf<RawPayload>()
            for (i in 0 until length) {
                if (pcm[i] != 0f) nonSilentSamples++
                if (receiving == null) start(pcm[i].roundToInt())
                step(pcm[i])?.let { out += it }
            }
            return out
        }

        private fun start(level: Int) {
            for (c in config.frameClasses) for (p in config.profiles) {
                if (marker(c, p) == level) {
                    receiving = c to p
                    position = 0
                    bytes = ByteArray(c.bytes)
                }
            }
        }

        private fun step(sample: Float): RawPayload? {
            val (frameClass, profile) = receiving ?: return null
            val total = samplesFor(frameClass, profile)
            val symbol = total / (frameClass.bytes + 1)
            val index = position / symbol
            if (position % symbol == symbol / 2 && index in 1..frameClass.bytes) {
                bytes[index - 1] = (sample.roundToInt() - 1).toByte()
            }
            if (++position < total) return null
            receiving = null
            return RawPayload(bytes, profile)
        }

        override fun reset() {
            receiving = null
        }

        override fun close() {
            closeCount++
        }
    }
}
