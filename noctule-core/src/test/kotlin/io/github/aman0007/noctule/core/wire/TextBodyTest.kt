package io.github.aman0007.noctule.core.wire

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TextBodyTest {
    @Test
    fun `text layout is pinned byte for byte`() {
        val frame = TextBody("Hi", 0xABCD, wantsReply = true).toFrame(1)
        val bytes = frame.encode()
        assertEquals(24, bytes.size)
        assertContentEquals("50000182abcd4869".hexToByteArray(), bytes.copyOf(8))
        assertContentEquals(ByteArray(14), bytes.copyOfRange(8, 22))
        assertEquals("58000163bb29221de55a", TextBody.ackFor(frame).encode().copyOf(10).toHexString())
    }

    @Test
    fun `texts of every length and script round-trip in the shortest frame`() {
        val texts = (1..TextBody.MAX_TEXT_BYTES).map { "x".repeat(it) } + listOf("नमस्ते", "🦇🦇🦇🦇🦇🦇🦇🦇🦇", "a\u0000b", "\u0000")
        for (text in texts) for (reply in listOf(true, false)) {
            val frame = TextBody(text, 0xFFFF, reply).toFrame(0xFFFF)
            val body = TextBody.parse((Frame.decode(frame.encode()) as FrameDecodeResult.Valid).frame)!!
            assertEquals(text, body.text)
            assertEquals(0xFFFF, body.nonce)
            assertEquals(reply, body.wantsReply)
            assertEquals(if (text.encodeToByteArray().size <= 16) FrameType.TEXT else FrameType.TEXT_LONG, frame.type)
        }
    }

    @Test
    fun `empty, oversized and malformed texts are refused`() {
        for (text in listOf("", "x".repeat(37), "न".repeat(13))) {
            assertFailsWith<IllegalArgumentException> { TextBody(text, 0, true) }
        }
        fun parse(info: Int, text: ByteArray = ByteArray(0)) =
            TextBody.parse(Frame(FrameType.TEXT, 0, (byteArrayOf(info.toByte(), 0, 0) + text).copyOf(19)))
        assertNull(parse(0x80), "no length")
        assertNull(parse(0x80 or 17), "longer than the frame")
        assertNull(parse(2, byteArrayOf(-1, -1)), "not UTF-8")
        assertNull(parse(1, "न".encodeToByteArray()), "cut inside a character")
    }

    @Test
    fun `each message has its own reply`() {
        val replies = listOf(1, 2).map { TextBody.ackFor(TextBody("Hi", it, true).toFrame(1)) }
        assertNotEquals(replies[0], replies[1])
    }
}

class TextPartTest {
    @Test
    fun `parts survive the trip in any order and bad ones are refused`() {
        val text = "Noctule bats call at 20 kHz. 🦇 ".repeat(5)
        val frames = TextPart.split(text, nonce = 0xBEEF, wantsReply = true).map { it.toFrame(9) }
        val parts = frames.map { TextPart.parse(it)!! }
        assertEquals(text, TextPart.join(parts))
        assertEquals(parts.indices.toList(), parts.map { it.index })
        assertTrue(parts.all { it.nonce == 0xBEEF && it.wantsReply && it.count == parts.size })
        val cutCharacter = TextPart.split("🦇".repeat(9), nonce = 1, wantsReply = false).take(1)
        assertNull(TextPart.join(cutCharacter))

        fun damaged(at: Int, value: Int) =
            TextPart.parse(Frame(FrameType.TEXT_PART, 9, frames[0].body.also { it[at] = value.toByte() }))
        assertNull(damaged(0, 0)) // Empty.
        assertNull(damaged(0, 36)) // Longer than a part.
        assertNull(damaged(3, 0x00)) // No parts.
        assertNull(damaged(3, 0x22)) // Third of two.
        assertNull(damaged(3, 0x09)) // More than allowed.
    }
}
