package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TextBody
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PicturesTest {
    @Test
    fun aParcelIsTakenApartAsItWasPacked() {
        for ((text, size) in listOf("Hi" to 24, "x".repeat(16) to 24, "x".repeat(17) to 44, "नमस्ते 👋" to 44)) {
            val parcel = Parcel(TextBody(text, nonce = 0xBEEF, wantsReply = true).toFrame(0))
            assertEquals(size, parcel.bytes.size)
            assertEquals(0xBEEF, parcel.number)
            assertEquals(parcel.check, parcel.sum())
            val words = parcel.bytes.filterIndexed { i, _ -> parcel.partOf(i) == Parcel.Part.TEXT }
            assertEquals(text, words.toByteArray().decodeToString())
            assertEquals(2, parcel.bytes.indices.count { parcel.partOf(it) == Parcel.Part.NUMBER })
            assertEquals(2, parcel.bytes.indices.count { parcel.partOf(it) == Parcel.Part.CHECK })
        }
    }

    @Test
    fun aPieceOfALongTextHasItsPlaceInTheLabel() {
        val body = byteArrayOf(0x83.toByte(), 0x12, 0x34, 0x12) + "abc".encodeToByteArray() + ByteArray(32)
        val parcel = Parcel(Frame(FrameType.TEXT_PART, 0, body))
        assertEquals(0x1234, parcel.number)
        assertEquals(Parcel.Part.LABEL, parcel.partOf(6))
        assertEquals("abc", (7..9).joinToString("") { "${parcel.bytes[it].toInt().toChar()}" })
        assertEquals((7..9).toList(), parcel.bytes.indices.filter { parcel.partOf(it) == Parcel.Part.TEXT })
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
    fun detectorIgnoresLoudNoiseAndClicks() {
        val quiet = FloatArray(Notes.ROWS) { 1e-9f }
        val loud = FloatArray(Notes.ROWS) { 1e-5f }
        val ears = Detector()
        repeat(500) { assertNull(ears.process(loud, notes = false)) }
        repeat(3) { assertNull(ears.process(loud, notes = true)) }
        assertNull(ears.process(quiet, notes = false))
        assertEquals(1, (1..50).count { ears.process(loud, notes = true) == Detector.Change.STARTED })
        assertTrue(ears.hearing && ears.picture.isNotEmpty())
        // Ends although the noise goes on.
        assertEquals(1, (1..60).count { ears.process(loud, notes = false) == Detector.Change.ENDED })
    }
}
