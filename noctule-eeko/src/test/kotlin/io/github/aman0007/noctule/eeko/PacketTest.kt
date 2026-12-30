package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PacketTest {
    @Test
    fun textSurvivesTheTrip() {
        for ((text, size) in listOf("Hi" to 24, "Hello world!" to 24, "Hello world!!" to 44, "नमस्ते 👋" to 44, "x".repeat(32) to 44)) {
            val sent = Packet.message(text)
            assertEquals(size, sent.bytes.size)
            val got = assertNotNull(Packet.parse(sent.bytes))
            assertTrue(got.checkOk && got.sealOk && !got.isReply)
            assertEquals(text, got.text)
        }
        assertFailsWith<IllegalArgumentException> { Packet.message("x".repeat(33)) }
        assertFailsWith<IllegalArgumentException> { Packet.message("") }
    }

    @Test
    fun anyFlippedBitIsNoticed() {
        val sent = Packet.message("Meet at 5").bytes
        for (bit in 0 until sent.size * 8) {
            val bad = sent.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl bit % 8)).toByte() }
            val got = Packet.parse(bad) ?: continue
            assertFalse(got.checkOk, "bit $bit")
        }
    }

    @Test
    fun changedWordsBreakTheSealEvenWithARepairedCheck() {
        val bad = Packet.message("Pay 10").bytes
        bad[14] = '9'.code.toByte()
        val crc = Packet.crc16(bad, bad.size - 2)
        bad[bad.size - 2] = (crc shr 8).toByte()
        bad[bad.size - 1] = crc.toByte()
        val got = assertNotNull(Packet.parse(bad))
        assertTrue(got.checkOk)
        assertFalse(got.sealOk)
    }

    @Test
    fun replyNamesItsMessage() {
        val message = Packet.message("Hi")
        val reply = assertNotNull(Packet.parse(Packet.replyTo(message).bytes))
        assertTrue(reply.isReply && reply.checkOk && reply.seal.contentEquals(message.seal))
        assertFalse(reply.seal.contentEquals(Packet.message("Ho").seal))
    }

    @Test
    fun strangersAreIgnoredBothWays() {
        for (size in listOf(0, 1, 11, 12, 24, 44)) assertNull(Packet.parse(ByteArray(size)))
        assertIs<FrameDecodeResult.Invalid>(Frame.decode(Packet.message("Hi").bytes))
    }

    @Test
    fun notesLandInTheRightRow() {
        val row = 20
        val hz = 15_000 + row * 2 * 46.875
        val tone = FloatArray(1_024) { (0.5 * sin(2 * PI * hz * it / 48_000)).toFloat() }
        val rows = Notes.measure(tone)
        assertEquals(row, rows.indices.maxBy { rows[it] })
        assertEquals(0.25f, rows[row], 0.02f)
        val glance = Notes.glance(tone, tone.size)
        assertEquals(row, glance.indices.maxBy { glance[it] })
    }

    @Test
    fun detectorIgnoresClicksAndSteadyNoise() {
        val quiet = FloatArray(Notes.ROWS) { 1e-9f }
        val loud = FloatArray(Notes.ROWS) { 1e-5f }
        val ears = Detector()
        repeat(50) { assertNull(ears.process(quiet)) }
        repeat(3) { assertNull(ears.process(loud)) }
        assertNull(ears.process(quiet))
        assertEquals(1, (1..50).count { ears.process(loud) == Detector.Change.STARTED })
        assertTrue(ears.hearing && ears.picture.isNotEmpty())
        assertEquals(1, (1..60).count { ears.process(quiet) == Detector.Change.ENDED })
        // Noise that never stops becomes the new background instead of being heard forever.
        val changes = (1..1_000).mapNotNull { ears.process(loud) }
        assertEquals(listOf(Detector.Change.STARTED, Detector.Change.ENDED), changes)
    }
}
