package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.audio.internal.Spectrum
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.modem.ggwave.GgwaveModem
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Real ggwave bursts in simulated rooms. Levels are relative to full scale. */
class UltrasonicChannelSensorTest {
    private val random = Random(1)
    private val modem = GgwaveModem()

    // --- detection

    @Test
    fun `every profile is detected in a quiet room and nothing else is`() {
        for (profile in ModemProfile.entries) {
            val burst = burst(profile, gain = 0.05f)
            val room = quietRoom(seconds = 6.0).mix(burst, at = 1.0)
            val states = sense(room, UltrasonicChannelSensor(SensorConfig.forProfile(profile)))
            assertBurstVisible(states, 1.0, burst, "$profile")
        }
    }

    @Test
    fun `burst is detected in white noise as loud as itself`() {
        val burst = burst(gain = 0.05f)
        val room = white(6.0, burst.rms()).mix(burst, at = 1.0)
        assertBurstVisible(sense(room), 1.0, burst, "0 dB")
    }

    @Test
    fun `burst is detected under speech twenty decibels louder`() {
        val burst = burst(gain = 0.02f)
        val room = speechBand(6.0, burst.rms() * 10).mix(white(6.0, 1e-4)).mix(burst, at = 1.0)
        assertBurstVisible(sense(room), 1.0, burst, "speech")
    }

    @Test
    fun `two bursts at once still keep the channel busy`() {
        for ((name, gain) in mapOf("equal" to 0.05f, "weaker" to 0.02f)) {
            val first = burst(gain = 0.05f)
            val room = quietRoom(5.0).mix(first, at = 1.0).mix(burst(gain = gain), at = 1.03)
            assertBurstVisible(sense(room), 1.0, first, name)
        }
    }

    @Test
    fun `burst already under way when listening starts is busy at once`() {
        val pcm = quietRoom(3.0).mix(burst(gain = 0.05f), at = 0.0)
        val states = sense(pcm.copyOfRange(24_000, pcm.size))
        assertTrue(states[1].busy) // The first 20 ms buffer is shorter than one analysis frame.
    }

    @Test
    fun `continuous back to back exchanges never become background`() {
        val token = burst(gain = 0.05f)
        val ack = burst(gain = 0.05f, bytes = 12)
        var room = quietRoom(22.0)
        val starts = generateSequence(0.5) { it + 2.8 }.takeWhile { it < 18 }.toList()
        for (at in starts) room = room.mix(token, at).mix(ack, at + 1.65)
        val states = sense(room)
        for (at in starts) assertTrue(states.longestIdle(at, at + 1.4) < 0.1, "token at $at")
    }

    // --- things that are not bursts

    @Test
    fun `quiet white and speech-band noise are idle`() {
        for ((name, room) in mapOf(
            "digital silence" to FloatArray(480_000),
            "quiet" to quietRoom(10.0),
            "white" to white(60.0, 0.1),
            "speech" to speechBand(20.0, 0.2).mix(white(20.0, 1e-4)),
            "loud speech, noiseless room" to speechBand(20.0, 0.2),
        )) {
            assertEquals(0, sense(room).count { it.busy }, name)
        }
    }

    @Test
    fun `broadband clatter is idle`() {
        // Claps and keys: 5 ms to 50 ms bursts of loud white noise.
        val room = quietRoom(20.0)
        for (i in 0 until 40) {
            val length = 240 + random.nextInt(2_160)
            val start = i * 24_000 + random.nextInt(12_000)
            for (j in 0 until length) room[start + j] += (random.nextGaussian() * 0.2).toFloat()
        }
        val busy = sense(room).count { it.busy }
        assertTrue(busy <= 10, "$busy of 1000 buffers busy")
    }

    @Test
    fun `jingling keys leave gaps to send in`() {
        val pcm = quietRoom(20.0).mix(jingle(20.0, level = 0.05))
        val states = sense(pcm)
        for (from in 0 until 20 step 5) {
            assertTrue(states.longestIdle(from.toDouble(), from + 5.0) >= 0.5, "no gap after $from s")
        }
    }

    @Test
    fun `steady whine never blocks the channel and bursts above it are still seen`() {
        val whine = FloatArray(12 * 48_000) { (0.003 * sin(2 * PI * 17_000 * it / 48_000)).toFloat() }
        val burst = burst(gain = 0.05f)
        val states = sense(quietRoom(12.0).mix(whine).mix(burst, at = 8.0))
        assertTrue(states.between(0.0, 7.9).none { it.busy }, "whine")
        assertBurstVisible(states.drop(250), 3.0, burst, "over whine")
    }

    @Test
    fun `microphone with weak treble learns its background`() {
        // Noise falls off sharply above 13 kHz, so this burst is weaker than the reference band.
        val noise = white(8.0, 0.002).mix(noiseBelow(13_000.0, 8.0, 0.01))
        val burst = burst(gain = 0.012f)
        val spectrum = Spectrum().apply { load(noise.mix(burst, at = 5.0).copyOfRange(5 * 48_000 + 24_000, 5 * 48_000 + 25_024)) }
        assertTrue(spectrum.power(320..416) / 97 < spectrum.power(214..298) / 85)
        val states = sense(noise.mix(burst, at = 5.0))
        // Near the threshold, the fades between symbols dip below it.
        assertBurstVisible(states, 5.0, burst, "weak treble", coverage = 0.8)
    }

    /** Twelve strikes a second, each ringing at six random pitches from 4 to 20 kHz. */
    private fun jingle(seconds: Double, level: Double): FloatArray {
        val pcm = FloatArray((seconds * 48_000).toInt())
        repeat((seconds * 12).toInt()) {
            val start = random.nextInt(pcm.size)
            repeat(6) {
                val step = 2 * PI * (4_000 + random.nextDouble() * 16_000) / 48_000
                val decay = 48_000 * 0.03 * (0.5 + random.nextDouble())
                val loudness = random.nextDouble()
                for (i in start until minOf(pcm.size, start + (7 * decay).toInt())) {
                    pcm[i] += (loudness * exp(-(i - start) / decay) * sin(step * (i - start))).toFloat()
                }
            }
        }
        val scale = (level / pcm.rms()).toFloat()
        return FloatArray(pcm.size) { pcm[it] * scale }
    }

    // --- buffering and levels

    @Test
    fun `buffer size does not change what is detected`() {
        val burst = burst(gain = 0.05f)
        val room = quietRoom(4.0).mix(burst, at = 1.0)
        for (chunk in listOf(64, 480, 1024, 2048)) {
            assertBurstVisible(sense(room, chunk = chunk), 1.0, burst, "chunk $chunk", chunk)
        }
    }

    @Test
    fun `burst ending inside a long buffer still marks it busy`() {
        val burst = burst(ModemProfile.FAST, gain = 0.05f)
        assertTrue(UltrasonicChannelSensor().process(quietRoom(2.0).mix(burst, at = 0.2)).busy)
    }

    @Test
    fun `only the given length is read`() {
        val loud = burst(gain = 0.5f)
        assertFalse(UltrasonicChannelSensor().process(FloatArray(4096) { if (it < 2048) 0f else loud[it] }, 2048).busy)
    }

    @Test
    fun `spectrum puts calibrated energy at the right frequency`() {
        val spectrum = Spectrum()
        spectrum.load(FloatArray(1024) { cos(2 * PI * 340 * it / 1024).toFloat() })
        assertEquals(0.5, spectrum.power(338..342), 1e-3)
        assertTrue(spectrum.power(1..330) < 1e-9)
        val noise = white(1.0, 0.1)
        val mean = (0 until 40).map { spectrum.load(noise.copyOfRange(it * 1024, it * 1024 + 1024)); spectrum.power(1..511) }.average()
        assertEquals(0.01, mean, 0.001)
    }

    @Test
    fun `unusable bands are rejected`() {
        assertFailsWith<IllegalArgumentException> { SensorConfig(signalBandHz = 15_000..24_000) }
        assertFailsWith<IllegalArgumentException> { SensorConfig(busyAboveDb = 2f) }
    }

    // --- helpers

    private fun assertBurstVisible(
        states: List<ChannelState>, at: Double, burst: FloatArray, label: String, chunk: Int = CHUNK,
        coverage: Double = 0.9,
    ) {
        val end = at + burst.size / 48_000.0
        fun List<ChannelState>.window(a: Double, b: Double) =
            subList(kotlin.math.ceil(a * 48_000 / chunk).toInt(), minOf((b * 48_000 / chunk).toInt(), size))
        assertTrue(states.window(0.0, at - 0.03).none { it.busy }, "$label: busy before the burst")
        assertTrue(states.window(at + 0.05, end - 0.03).count { it.busy } >= coverage * states.window(at + 0.05, end - 0.03).size,
            "$label: mostly unseen")
        assertTrue(states.window(at, at + 0.07).any { it.busy }, "$label: seen late")
        assertTrue(states.window(end + 0.05, states.size * chunk / 48_000.0).none { it.busy }, "$label: busy after the burst")
        // What listen-before-talk relies on: no gap inside a burst comes near the 300 ms idle guard.
        assertTrue(states.window(at + 0.05, end).longestIdleRun() * chunk / 48_000.0 < 0.1, "$label: gap inside the burst")
    }

    private fun List<ChannelState>.between(from: Double, to: Double) = subList((from * 50).toInt(), (to * 50).toInt())
    private fun List<ChannelState>.longestIdle(from: Double, to: Double) = between(from + 0.05, to).longestIdleRun() / 50.0
    private fun List<ChannelState>.longestIdleRun(): Int {
        var longest = 0
        var run = 0
        for (state in this) {
            run = if (state.busy) 0 else run + 1
            longest = maxOf(longest, run)
        }
        return longest
    }

    private fun sense(pcm: FloatArray, sensor: UltrasonicChannelSensor = UltrasonicChannelSensor(), chunk: Int = CHUNK) =
        (0..pcm.size - chunk step chunk).map { sensor.process(pcm.copyOfRange(it, it + chunk)) }

    private fun burst(profile: ModemProfile = ModemProfile.BALANCED, gain: Float, bytes: Int = 24): FloatArray =
        modem.encode(ByteArray(bytes).also(random::nextBytes), profile).also { for (i in it.indices) it[i] *= gain }

    private fun white(seconds: Double, rms: Double) =
        FloatArray((seconds * 48_000).toInt()) { (random.nextGaussian() * rms).toFloat() }

    private fun quietRoom(seconds: Double) = white(seconds, 2e-4)

    /** Noise below 4 kHz: eighth-order low-pass at 3 kHz. */
    private fun speechBand(seconds: Double, rms: Double) = noiseBelow(3_000.0, seconds, rms)

    private fun noiseBelow(hz: Double, seconds: Double, rms: Double) = white(seconds, 1.0).also { noise ->
        for (q in listOf(0.51, 0.6, 0.9, 2.56)) noise.lowPass(hz, q)
        val scale = (rms / noise.rms()).toFloat()
        for (i in noise.indices) noise[i] *= scale
    }

    private fun FloatArray.lowPass(hz: Double, q: Double) {
        val w = 2 * PI * hz / 48_000
        val alpha = sin(w) / (2 * q)
        val a0 = 1 + alpha
        val b1 = (1 - cos(w)) / a0
        val a1 = -2 * cos(w) / a0
        val a2 = (1 - alpha) / a0
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in indices) {
            val x = this[i].toDouble()
            val y = b1 / 2 * x + b1 * x1 + b1 / 2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            this[i] = y.toFloat()
        }
    }

    private fun FloatArray.rms() = sqrt(sumOf { it.toDouble().pow(2) } / size)

    private fun FloatArray.mix(other: FloatArray, at: Double = 0.0): FloatArray = copyOf().also { out ->
        val start = (at * 48_000).toInt()
        for (i in other.indices) if (start + i < out.size) out[start + i] += other[i]
    }

    private companion object {
        const val CHUNK = 960
    }
}
