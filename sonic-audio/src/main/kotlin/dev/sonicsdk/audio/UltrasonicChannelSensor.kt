package dev.sonicsdk.audio

import dev.sonicsdk.audio.internal.Spectrum
import dev.sonicsdk.core.audio.ChannelSensor
import dev.sonicsdk.core.audio.ChannelState
import dev.sonicsdk.core.modem.ModemProfile
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

public data class SensorConfig(
    val sampleRateHz: Int = 48_000,
    val signalBandHz: IntRange = 15_000..19_500,
    /** Nearby frequencies the modem never uses, to tell a burst from noise that covers both bands. */
    val referenceBandHz: IntRange = 10_000..14_000,
    val busyAboveDb: Float = 5f,
    /** Lower than [busyAboveDb], so the state does not flicker near the threshold. */
    val idleBelowDb: Float = 3f,
    /** Anything quieter in the signal band is idle, whatever the ratio. In dB relative to full scale. */
    val minimumLevelDb: Float = -90f,
) {
    init {
        for (band in listOf(signalBandHz, referenceBandHz)) {
            require(!band.isEmpty() && band.first > 0 && band.last < sampleRateHz / 2) { "Unusable band $band" }
        }
        require(idleBelowDb <= busyAboveDb) { "idleBelowDb must not exceed busyAboveDb" }
    }

    public companion object {
        public fun forProfile(profile: ModemProfile): SensorConfig =
            if (profile == ModemProfile.NARROWBAND) SensorConfig(signalBandHz = 15_000..16_500) else SensorConfig()
    }
}

/**
 * Detects bursts by comparing energy in the modem's band with a reference band next to it.
 *
 * Broadband noise raises both bands and is ignored. The normal balance between the two differs by
 * microphone, so it is learned: it is a low percentile of the last four seconds, which is longer
 * than any burst. So a steady ultrasonic source, such as a pest repeller, counts as busy for four
 * seconds and is then treated as background. Until then a balance above 1 is never assumed, so a
 * burst already under way when listening starts is still seen.
 */
public class UltrasonicChannelSensor(private val config: SensorConfig = SensorConfig()) : ChannelSensor {
    private val spectrum = Spectrum()
    private val signalBins = binsOf(config.signalBandHz)
    private val referenceBins = binsOf(config.referenceBandHz)

    private val frame = FloatArray(Spectrum.SIZE)
    private var filled = 0

    private val ratios = DoubleArray(HISTORY_SECONDS * config.sampleRateHz / Spectrum.SIZE)
    private val sorted = DoubleArray(ratios.size)
    private var ratioCount = 0
    private var nextRatio = 0

    private var state = ChannelState(busy = false, bandLevelDb = SILENCE_DB, snrDb = 0f)

    /** Analyses whole frames of 1024 samples. A call that completes none repeats the last state. */
    override fun process(pcm: FloatArray, length: Int): ChannelState {
        var offset = 0
        var completed = false
        var anyBusy = false
        while (offset < length) {
            val n = minOf(length - offset, frame.size - filled)
            pcm.copyInto(frame, filled, offset, offset + n)
            offset += n
            filled += n
            if (filled == frame.size) {
                filled = 0
                completed = true
                state = analyse()
                anyBusy = anyBusy || state.busy
            }
        }
        // A burst ending inside a long buffer must not be reported as an idle buffer.
        return if (completed && anyBusy && !state.busy) state.copy(busy = true) else state
    }

    private fun analyse(): ChannelState {
        spectrum.load(frame)
        val signal = spectrum.power(signalBins)
        // Compare density per bin, because the bands differ in width.
        val ratio = (signal / signalBins.count() + TINY) / (spectrum.power(referenceBins) / referenceBins.count() + TINY)
        val snrDb = decibels(ratio / background())
        remember(ratio)

        val levelDb = decibels(signal + TINY)
        val threshold = if (state.busy) config.idleBelowDb else config.busyAboveDb
        return ChannelState(snrDb >= threshold && levelDb >= config.minimumLevelDb, levelDb, snrDb)
    }

    private fun remember(ratio: Double) {
        ratios[nextRatio] = ratio
        nextRatio = (nextRatio + 1) % ratios.size
        if (ratioCount < ratios.size) ratioCount++
    }

    /** The usual signal-to-reference ratio when nobody is transmitting. */
    private fun background(): Double {
        if (ratioCount < MINIMUM_HISTORY) return 1.0
        ratios.copyInto(sorted, 0, 0, ratioCount)
        sorted.sort(0, ratioCount)
        val learned = sorted[ratioCount / 10].coerceAtLeast(LOWEST_BACKGROUND)
        return if (ratioCount == ratios.size) learned else minOf(1.0, learned)
    }

    private fun binsOf(band: IntRange): IntRange {
        val binHz = config.sampleRateHz.toDouble() / Spectrum.SIZE
        return ceil(band.first / binHz).toInt()..floor(band.last / binHz).toInt()
    }

    private fun decibels(power: Double) = (10 * log10(power)).toFloat()

    private companion object {
        const val HISTORY_SECONDS = 4
        const val MINIMUM_HISTORY = 25 // About half a second.
        const val TINY = 1e-14
        const val SILENCE_DB = -140f

        /** Stops loud treble, such as speech sibilants, from teaching an extreme background. */
        val LOWEST_BACKGROUND = 10.0.pow(-1.2)
    }
}
