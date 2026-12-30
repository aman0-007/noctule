package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.audio.internal.Spectrum
import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.modem.ModemProfile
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
        require(sampleRateHz >= MIN_SAMPLE_RATE_HZ) { "sampleRateHz must be at least $MIN_SAMPLE_RATE_HZ: $sampleRateHz" }
        for (band in listOf(signalBandHz, referenceBandHz)) {
            require(!band.isEmpty() && band.first > 0 && band.last < sampleRateHz / 2) { "Unusable band $band" }
            require(!binsOf(sampleRateHz, band).isEmpty()) { "Band $band is narrower than one FFT bin at $sampleRateHz Hz" }
        }
        require(signalBandHz.last < referenceBandHz.first || referenceBandHz.last < signalBandHz.first) {
            "signalBandHz and referenceBandHz must not overlap"
        }
        require(busyAboveDb.isFinite() && idleBelowDb.isFinite() && minimumLevelDb.isFinite()) {
            "Thresholds must be finite"
        }
        require(idleBelowDb <= busyAboveDb) { "idleBelowDb must not exceed busyAboveDb" }
    }

    public companion object {
        private const val MIN_SAMPLE_RATE_HZ = Spectrum.SIZE / 4

        public fun forProfile(profile: ModemProfile): SensorConfig =
            if (profile == ModemProfile.NARROWBAND) SensorConfig(signalBandHz = 15_000..16_500) else SensorConfig()
    }
}

internal fun binsOf(sampleRateHz: Int, band: IntRange): IntRange {
    val binHz = sampleRateHz.toDouble() / Spectrum.SIZE
    return ceil(band.first / binHz).toInt()..floor(band.last / binHz).toInt()
}

/**
 * Detects bursts by comparing energy in the modem's band with a reference band next to it.
 *
 * Broadband noise raises both bands and is ignored. So are sounds without the modem's pattern of one
 * clean tone in each part of the band, such as keys, coins, brakes or a pest repeller: waiting for
 * those to stop could keep a sender silent for good.
 *
 * The normal balance between the two bands differs by microphone, so it is learned: it is a low
 * percentile of the last four seconds, which is longer than any burst. Until then a balance above 1 is
 * never assumed, so a burst already under way when listening starts is still seen.
 */
public class UltrasonicChannelSensor(private val config: SensorConfig = SensorConfig()) : ChannelSensor {
    private val spectrum = Spectrum()
    private val signalBins = binsOf(config.sampleRateHz, config.signalBandHz)
    private val referenceBins = binsOf(config.sampleRateHz, config.referenceBandHz)

    /** The modem plays one tone in each group of [TONE_BINS] bins. */
    private val toneGroups = signalBins.step(TONE_BINS).map { it until it + TONE_BINS }
        .filter { it.last <= signalBins.last }

    private val frame = FloatArray(Spectrum.SIZE)
    private var filled = 0

    private val ratios = DoubleArray(HISTORY_SECONDS * config.sampleRateHz / Spectrum.SIZE)
    private val sorted = DoubleArray(ratios.size)
    private var ratioCount = 0
    private var nextRatio = 0

    private var framesSinceTones = TONE_GAP_FRAMES

    private var state = ChannelState(busy = false, bandLevelDb = SILENCE_DB, snrDb = 0f)

    /**
     * Analyses whole frames of 1024 samples. A call that completes none repeats the last state.
     * If a burst ends inside a multi-frame buffer, the returned [ChannelState.busy] is true while
     * internal hysteresis tracks the final frame's state.
     */
    override fun process(pcm: FloatArray, length: Int): ChannelState {
        require(length in 0..pcm.size) { "length $length exceeds buffer of ${pcm.size}" }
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
        val reference = spectrum.power(referenceBins)
        if (!signal.isFinite() || !reference.isFinite()) return state
        // Compare density per bin, because the bands differ in width.
        val ratio = (signal / signalBins.count() + TINY) / (reference / referenceBins.count() + TINY)
        if (!ratio.isFinite()) return state
        val snrDb = decibels(ratio / background())
        remember(ratio)

        val levelDb = decibels(signal + TINY)
        val threshold = if (state.busy) config.idleBelowDb else config.busyAboveDb
        val loud = snrDb >= threshold && levelDb >= config.minimumLevelDb
        framesSinceTones = if (loud && looksLikeModem()) 0 else framesSinceTones + 1
        return ChannelState(loud && framesSinceTones <= TONE_GAP_FRAMES, levelDb, snrDb)
    }

    /**
     * True if two thirds of the groups hold a clean tone each, of roughly similar strength. Not all of
     * them, because fading can hide some, and narrowband plays its two in turns.
     */
    private fun looksLikeModem(): Boolean {
        val strongest = toneGroups.maxOfOrNull { spectrum.power(it) } ?: return true
        val tones = toneGroups.count {
            spectrum.power(it) >= strongest * WEAKEST_TONE && hasCleanTone(it)
        }
        return tones >= maxOf(1, toneGroups.size * 2 / 3)
    }

    /** One tone, or two while two phones talk at once. */
    private fun hasCleanTone(group: IntRange): Boolean {
        val (first, second) = spectrum.toneShares(group)
        return first >= TONE_SHARE || first + second >= TWO_TONE_SHARE
    }

    private fun remember(ratio: Double) {
        if (ratioCount == ratios.size) {
            val old = ratios[nextRatio]
            removeSorted(old)
            ratios[nextRatio] = ratio
            insertSorted(ratio, ratioCount - 1)
        } else {
            ratios[nextRatio] = ratio
            insertSorted(ratio, ratioCount)
            ratioCount++
        }
        nextRatio = (nextRatio + 1) % ratios.size
    }

    private fun removeSorted(value: Double) {
        var idx = sorted.binarySearch(value, 0, ratioCount)
        if (idx < 0) idx = -(idx + 1)
        if (idx < ratioCount - 1) sorted.copyInto(sorted, idx, idx + 1, ratioCount)
    }

    private fun insertSorted(value: Double, size: Int) {
        var idx = sorted.binarySearch(value, 0, size)
        if (idx < 0) idx = -(idx + 1)
        if (idx < size) sorted.copyInto(sorted, idx + 1, idx, size)
        sorted[idx] = value
    }

    /** The usual signal-to-reference ratio when nobody is transmitting. */
    private fun background(): Double {
        if (ratioCount < MINIMUM_HISTORY) return 1.0
        val learned = sorted[ratioCount / 10].coerceAtLeast(LOWEST_BACKGROUND)
        return if (ratioCount == ratios.size) learned else minOf(1.0, learned)
    }

    private fun decibels(power: Double) = (10 * log10(power)).toFloat()

    private companion object {
        const val HISTORY_SECONDS = 4
        const val MINIMUM_HISTORY = 25 // About half a second.
        const val TINY = 1e-14
        const val TONE_BINS = 16
        const val TONE_SHARE = 0.6

        const val TWO_TONE_SHARE = 0.9

        /** 25 dB below the strongest. A loud ring leaks into other groups, but more weakly than that. */
        const val WEAKEST_TONE = 0.003

        /** Tones blur in a frame where one symbol ends and the next begins. */
        const val TONE_GAP_FRAMES = 2
        const val SILENCE_DB = -140f

        /** Stops loud treble, such as speech sibilants, from teaching an extreme background. */
        val LOWEST_BACKGROUND = 10.0.pow(-1.2)
    }
}
