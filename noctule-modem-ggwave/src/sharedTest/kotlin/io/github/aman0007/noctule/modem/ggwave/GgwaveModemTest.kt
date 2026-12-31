package io.github.aman0007.noctule.modem.ggwave

import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.modem.RawPayload
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import io.github.aman0007.noctule.core.wire.TokenBody
import org.junit.After
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.random.asJavaRandom
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs on the JVM against a host build, and on devices against the packaged library. */
class GgwaveModemTest {
    private val modem = GgwaveModem()
    private val classes = listOf(FrameClass.SHORT, FrameClass.STANDARD)
    private val profiles = ModemProfile.entries

    @After
    fun noDecoderIsLeaked() = assertEquals(0, GgwaveNative.liveDecoders())

    // --- round trips

    @Test
    fun everyProfileAndFrameClassRoundTripsExactlyOnce() = forEachMode { profile, frameClass ->
        repeat(5) { seed ->
            val payload = Random(seed).nextBytes(frameClass.bytes)
            val heard = listen(profile, frameClass, silence(100 + seed * 7) + modem.encode(payload, profile) + silence(500))
            val matches = heard.filter { it.bytes.contentEquals(payload) }
            assertEquals(1, matches.size, "$profile $frameClass seed $seed")
            assertEquals(profile, matches.single().profile)
        }
    }

    @Test
    fun realFramesSurviveNoiseAndEcho() = forEachMode { profile, frameClass ->
        val random = Random(42)
        val trials = 6
        val decoded = (1..trials).count {
            val frame = when (frameClass) {
                FrameClass.SHORT -> AckBody(AckStatus.VERIFIED, random.nextBytes(6)).toFrame(7)
                else -> TokenBody(9, 1234, random.nextInt(), random.nextBytes(8)).toFrame(7)
            }
            val clean = silence(random.nextInt(50, 150)) + modem.encode(frame.encode(), profile) + silence(700)
            val room = clean.withEcho(random).withNoise(random, signalSeconds(profile, frameClass))
            listen(profile, frameClass, room).any { Frame.decode(it.bytes) == FrameDecodeResult.Valid(frame) }
        }
        assertTrue(decoded >= trials - 1, "$profile $frameClass decoded $decoded/$trials")
    }

    @Test
    fun messagesSurviveJinglingKeysThreeDecibelsLouder() {
        val random = Random(7)
        val decoded = (1..12).count {
            val payload = random.nextBytes(24)
            val burst = modem.encode(payload, ModemProfile.BALANCED)
            val keys = jingle(random, burst.size + 48_000)
            val gain = (burst.rms() * 1.41 / keys.rms()).toFloat()
            val room = FloatArray(keys.size) { keys[it] * gain + (burst.getOrNull(it - 24_000) ?: 0f) }
            listen(ModemProfile.BALANCED, FrameClass.STANDARD, room).any { it.bytes.contentEquals(payload) }
        }
        assertTrue(decoded >= 11, "decoded $decoded of 12")
    }

    @Test
    fun faintBurstsAreHeard() {
        val random = Random(3)
        val decoded = (1..10).count {
            val frame = TokenBody(9, 1234, random.nextInt(), random.nextBytes(8)).toFrame(7)
            val room = (silence(random.nextInt(50, 150)) + modem.encode(frame.encode(), ModemProfile.BALANCED) + silence(300))
                .withNoise(random, signalSeconds(ModemProfile.BALANCED, FrameClass.STANDARD), louderDb = 15)
            listen(ModemProfile.BALANCED, FrameClass.STANDARD, room)
                .any { Frame.decode(it.bytes) == FrameDecodeResult.Valid(frame) }
        }
        assertTrue(decoded >= 9, "decoded $decoded of 10")
    }

    @Test
    fun repeatsThatAreTooFaintAloneAreHeardTogether() {
        val random = Random(4)
        var alone = 0
        val together = (1..8).count {
            val frame = TokenBody(9, 1234, random.nextInt(), random.nextBytes(8)).toFrame(7)
            val burst = modem.encode(frame.encode(), ModemProfile.BALANCED)
            open(ModemProfile.BALANCED, FrameClass.STANDARD).use { decoder ->
                val heardAt = (1..4).firstOrNull {
                    val room = (silence(random.nextInt(50, 150)) + burst + silence(300))
                        .withNoise(random, signalSeconds(ModemProfile.BALANCED, FrameClass.STANDARD), louderDb = 18)
                    decoder.reset()
                    decoder.decode(room).any { Frame.decode(it.bytes) == FrameDecodeResult.Valid(frame) }
                }
                if (heardAt == 1) alone++
                heardAt != null
            }
        }
        assertTrue(together >= 6 && alone <= 4, "$together of 8 after repeats, $alone at once")
    }

    @Test
    fun chunkSizeDoesNotMatter() {
        val payload = Random(1).nextBytes(24)
        val pcm = modem.encode(payload, ModemProfile.FAST) + silence(300)
        for (chunk in listOf(1, 160, 1023, 1024, 1025, 5000, pcm.size)) {
            val heard = listen(ModemProfile.FAST, FrameClass.STANDARD, pcm, chunk)
            assertEquals(1, heard.count { it.bytes.contentEquals(payload) }, "chunk $chunk")
        }
    }

    @Test
    fun onlyTheGivenLengthOfABufferIsRead() {
        val payload = Random(1).nextBytes(12)
        val pcm = modem.encode(payload, ModemProfile.FAST) + silence(300)
        open(ModemProfile.FAST, FrameClass.SHORT).use { decoder ->
            val buffer = FloatArray(2048) { 1f } // The second half is garbage that must be ignored.
            val heard = pcm.toList().chunked(1024).flatMap { part ->
                part.toFloatArray().copyInto(buffer)
                decoder.decode(buffer, part.size)
            }
            assertEquals(1, heard.count { it.bytes.contentEquals(payload) })
        }
    }

    @Test
    fun payloadIsDeliveredOnlyOnceTheBurstIsOver() = forEachMode { profile, frameClass ->
        // The validator times its ACK from delivery, so early delivery would clip the ACK.
        for (leadMs in 0..20 step 5) {
            val payload = Random(leadMs).nextBytes(frameClass.bytes)
            val lead = silence(leadMs)
            val burst = modem.encode(payload, profile)
            val pcm = lead + burst + silence(500)
            open(profile, frameClass).use { decoder ->
                var position = 0
                while (position + 48 <= pcm.size) {
                    val heard = decoder.decode(pcm.copyOfRange(position, position + 48))
                    position += 48
                    if (heard.any { it.bytes.contentEquals(payload) }) break
                }
                val delayMs = (position - lead.size - burst.size) / 48
                assertTrue(delayMs in 0..80, "$profile $frameClass delivered $delayMs ms after the end")
            }
        }
    }

    @Test
    fun anIdenticalResendIsDeliveredAgain() {
        val payload = Random(1).nextBytes(12)
        val burst = modem.encode(payload, ModemProfile.FAST)
        val heard = listen(ModemProfile.FAST, FrameClass.SHORT, burst + silence(200) + burst + silence(300))
        assertEquals(2, heard.count { it.bytes.contentEquals(payload) })
    }

    // --- scoping

    @Test
    fun decoderIgnoresOtherFrameClasses() {
        for ((sent, expected) in listOf(classes, classes.reversed()).map { it[0] to it[1] }) {
            val pcm = modem.encode(Random(1).nextBytes(sent.bytes), ModemProfile.BALANCED) + silence(300)
            val valid = listen(ModemProfile.BALANCED, expected, pcm).filter { Frame.decode(it.bytes) is FrameDecodeResult.Valid }
            assertEquals(emptyList(), valid)
        }
    }

    @Test
    fun oneDecoderCanListenForSeveralModes() {
        val config = DecoderConfig(profiles.toSet(), classes.toSet())
        modem.openDecoder(config).use { decoder ->
            forEachMode { profile, frameClass ->
                val payload = Random(3).nextBytes(frameClass.bytes)
                val heard = decoder.decode(modem.encode(payload, profile) + silence(500))
                assertEquals(listOf(profile), heard.filter { it.bytes.contentEquals(payload) }.map { it.profile })
            }
        }
    }

    // --- waveform

    @Test
    fun waveformMatchesCapabilitiesAndDoesNotClip() = forEachMode { profile, frameClass ->
        repeat(10) { seed ->
            val pcm = modem.encode(Random(seed).nextBytes(frameClass.bytes), profile)
            assertEquals(GgwaveCapabilities.sampleCount(frameClass, profile), pcm.size)
            val peak = pcm.maxOf { abs(it) }
            assertTrue(peak in 0.5f..1f, "$profile $frameClass peaks at $peak")
        }
    }

    @Test
    fun energyStaysInTheAdvertisedBand() = forEachMode { profile, frameClass ->
        val pcm = modem.encode(Random(1).nextBytes(frameClass.bytes), profile)
        val top = if (profile == ModemProfile.NARROWBAND) 16_500 else 19_500
        val inBand = (15_000..top step 47).sumOf { pcm.powerAt(it) }
        val audible = (500..14_500 step 47).sumOf { pcm.powerAt(it) }
        val above = (top + 500..23_500 step 47).sumOf { pcm.powerAt(it) }
        assertTrue(audible < inBand / 1_000, "$profile $frameClass leaks below the band: ${audible / inBand}")
        assertTrue(above < inBand / 1_000, "$profile $frameClass leaks above the band: ${above / inBand}")
    }

    // --- lifecycle

    @Test
    fun resetForgetsAPartialBurstAndThenDecodesNormally() = forEachMode { profile, frameClass ->
        val payload = Random(5).nextBytes(frameClass.bytes)
        val pcm = modem.encode(payload, profile)
        val tail = pcm.copyOfRange(pcm.size * 3 / 4, pcm.size) + silence(400)
        open(profile, frameClass).use { decoder ->
            decoder.decode(pcm.copyOfRange(0, pcm.size * 3 / 4))
            decoder.reset()
            assertTrue(decoder.decode(tail).none { it.bytes.contentEquals(payload) }, "$profile kept old audio")
            decoder.reset()
            assertEquals(1, decoder.decode(pcm + silence(400)).count { it.bytes.contentEquals(payload) })
        }
    }

    @Test
    fun resetDropsAMatchThatIsNotDeliveredYet() {
        val payload = Random(5).nextBytes(12)
        val pcm = modem.encode(payload, ModemProfile.ROBUST)
        open(ModemProfile.ROBUST, FrameClass.SHORT).use { decoder ->
            assertTrue(decoder.decode(pcm).isEmpty()) // Matched inside, but still held.
            decoder.reset()
            assertTrue(decoder.decode(silence(400)).isEmpty())
        }
    }

    @Test
    fun resetDropsAPartlyFilledFrame() {
        // Leftover samples would shift every later frame, and with it the delivery time.
        val pcm = modem.encode(Random(5).nextBytes(12), ModemProfile.FAST) + silence(300)
        fun deliveredAt(decoder: AcousticModem.Decoder): Int =
            (pcm.indices step 64).first { decoder.decode(pcm.copyOfRange(it, minOf(it + 64, pcm.size))).isNotEmpty() }

        val fresh = open(ModemProfile.FAST, FrameClass.SHORT).use(::deliveredAt)
        val afterReset = open(ModemProfile.FAST, FrameClass.SHORT).use {
            it.decode(FloatArray(700))
            it.reset()
            deliveredAt(it)
        }
        assertEquals(fresh, afterReset)
    }

    @Test
    fun closeIsIdempotentAndFinal() {
        val decoder = open(ModemProfile.FAST, FrameClass.SHORT)
        assertEquals(1, GgwaveNative.liveDecoders())
        repeat(3) { decoder.close() }
        assertEquals(0, GgwaveNative.liveDecoders())
        assertFailsWith<IllegalStateException> { decoder.decode(FloatArray(1024)) }
        assertFailsWith<IllegalStateException> { decoder.reset() }
    }

    @Test
    fun closedModemRefusesWorkButOpenDecodersSurvive() {
        val local = GgwaveModem()
        val payload = Random(1).nextBytes(12)
        val pcm = local.encode(payload, ModemProfile.FAST) + silence(300)
        local.openDecoder(DecoderConfig(setOf(ModemProfile.FAST), setOf(FrameClass.SHORT))).use { decoder ->
            repeat(2) { local.close() }
            assertFailsWith<IllegalStateException> { local.encode(payload, ModemProfile.FAST) }
            assertFailsWith<IllegalStateException> {
                local.openDecoder(DecoderConfig(setOf(ModemProfile.FAST), setOf(FrameClass.SHORT)))
            }
            assertEquals(1, decoder.decode(pcm).count { it.bytes.contentEquals(payload) })
        }
    }

    @Test
    fun repeatedOpenAndCloseLeavesNothingBehind() {
        val pcm = FloatArray(3000) { 0.1f }
        repeat(500) { i ->
            open(profiles[i % profiles.size], classes[i % 2]).use {
                it.decode(pcm)
                it.reset()
            }
        }
        repeat(50) { modem.encode(ByteArray(12), ModemProfile.FAST) }
        assertEquals(0, GgwaveNative.liveDecoders())
    }

    @Test
    fun concurrentInstancesDoNotDisturbEachOther() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (0 until 48).map { i ->
                Callable {
                    val profile = profiles[i % profiles.size]
                    val payload = Random(i).nextBytes(12)
                    val heard = listen(profile, FrameClass.SHORT, modem.encode(payload, profile) + silence(400))
                    heard.count { it.bytes.contentEquals(payload) }
                }
            }
            assertEquals(List(48) { 1 }, pool.invokeAll(jobs).map { it.get() })
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun closingFromAnotherThreadIsSafe() {
        repeat(50) {
            val decoder = open(ModemProfile.FAST, FrameClass.SHORT)
            var failure: Throwable? = null
            val worker = thread {
                failure = runCatching { while (true) decoder.decode(FloatArray(1024)) }.exceptionOrNull()
            }
            Thread.sleep(1)
            decoder.close()
            worker.join()
            assertEquals("Decoder is closed", assertNotNull(failure).message)
        }
    }

    // --- bad input

    @Test
    fun badArgumentsAreRejected() {
        assertFailsWith<IllegalArgumentException> { modem.encode(ByteArray(13), ModemProfile.FAST) }
        open(ModemProfile.FAST, FrameClass.SHORT).use { decoder ->
            assertFailsWith<IllegalArgumentException> { decoder.decode(FloatArray(10), 11) }
            assertFailsWith<IllegalArgumentException> { decoder.decode(FloatArray(10), -1) }
            assertTrue(decoder.decode(FloatArray(0)).isEmpty())
        }
    }

    @Test
    fun nativeErrorsBecomeModemExceptions() {
        val error = assertFailsWith<ModemException> { nativeCall { GgwaveNative.openDecoder(intArrayOf(99), intArrayOf(12)) } }
        assertEquals("The modem failed: unknown profile 99", error.message)
        assertFailsWith<ModemException> { nativeCall { GgwaveNative.encode(0, ByteArray(65)) } }
    }

    @Test
    fun noiseNeverYieldsAValidFrame() {
        val random = Random(9).asJavaRandom()
        modem.openDecoder(DecoderConfig(profiles.toSet(), classes.toSet())).use { decoder ->
            val valid = (1..20).flatMap {
                decoder.decode(FloatArray(48_000) { random.nextGaussian().toFloat() * 0.1f })
            }.filter { Frame.decode(it.bytes) is FrameDecodeResult.Valid }
            assertEquals(emptyList(), valid)
        }
    }

    @Test
    fun encodingIsDeterministic() {
        val payload = Random(1).nextBytes(24)
        assertContentEquals(modem.encode(payload, ModemProfile.BALANCED), modem.encode(payload, ModemProfile.BALANCED))
    }

    // --- helpers

    private fun forEachMode(block: (ModemProfile, FrameClass) -> Unit) {
        for (profile in profiles) for (frameClass in classes) block(profile, frameClass)
    }

    private fun open(profile: ModemProfile, frameClass: FrameClass): AcousticModem.Decoder =
        modem.openDecoder(DecoderConfig(setOf(profile), setOf(frameClass)))

    private fun listen(
        profile: ModemProfile,
        frameClass: FrameClass,
        pcm: FloatArray,
        chunk: Int = 960,
    ): List<RawPayload> = open(profile, frameClass).use { decoder ->
        (pcm.indices step chunk).flatMap { decoder.decode(pcm.copyOfRange(it, minOf(it + chunk, pcm.size))) }
    }

    private fun silence(ms: Int) = FloatArray(ms * 48)

    private fun signalSeconds(profile: ModemProfile, frameClass: FrameClass) =
        GgwaveCapabilities.sampleCount(frameClass, profile) / 48_000.0

    /** Sparse reverb: RT60 of 0.5 s, 6 dB below the direct sound. */
    private fun FloatArray.withEcho(random: Random): FloatArray {
        val gaussian = random.asJavaRandom()
        val taps = List(120) {
            val seconds = random.nextDouble() * 0.3
            48 + (seconds * 48_000).toInt() to 10.0.pow(-3 * seconds / 0.5) * gaussian.nextGaussian()
        }
        val scale = 10.0.pow(-6 / 20.0) / sqrt(taps.sumOf { it.second * it.second })
        val out = copyOf()
        for ((delay, gain) in taps) {
            val g = (gain * scale).toFloat()
            for (i in delay until size) out[i] += this[i - delay] * g
        }
        return out
    }

    /** White noise, across the full 24 kHz [louderDb] louder than the signal. */
    private fun FloatArray.withNoise(random: Random, signalSeconds: Double, louderDb: Int = 6): FloatArray {
        val gaussian = random.asJavaRandom()
        val rms = sqrt(sumOf { (it * it).toDouble() } / (signalSeconds * 48_000))
        return FloatArray(size) { this[it] + (gaussian.nextGaussian() * rms * 10.0.pow(louderDb / 20.0)).toFloat() }
    }

    /** Goertzel power over a window in the middle of the burst, tapered to limit leakage. */
    private fun FloatArray.rms() = sqrt(sumOf { it.toDouble() * it } / size)

    /** Twelve strikes a second, each ringing at six random pitches from 4 to 20 kHz. */
    private fun jingle(random: Random, size: Int) = FloatArray(size).also { pcm ->
        val strikes = List(size / 4_000) { random.nextInt(size) }
        for (start in List(6) { strikes }.flatten()) {
            val step = 2 * PI * random.nextDouble(4_000.0, 20_000.0) / 48_000
            val decay = 48_000 * random.nextDouble(0.015, 0.045)
            val loudness = random.nextDouble()
            for (i in start until minOf(size, start + (7 * decay).toInt())) {
                pcm[i] += (loudness * exp(-(i - start) / decay) * sin(step * (i - start))).toFloat()
            }
        }
    }

    private fun FloatArray.powerAt(hz: Int): Double {
        val n = 8192
        val start = (size - n) / 2
        val coefficient = 2 * kotlin.math.cos(2 * Math.PI * hz / 48_000)
        var s1 = 0.0
        var s2 = 0.0
        for (i in 0 until n) {
            val window = 0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * i / n)
            val s0 = this[start + i] * window + coefficient * s1 - s2
            s2 = s1
            s1 = s0
        }
        return s1 * s1 + s2 * s2 - coefficient * s1 * s2
    }
}
