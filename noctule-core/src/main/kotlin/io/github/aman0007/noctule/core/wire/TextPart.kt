package io.github.aman0007.noctule.core.wire

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * One piece of a text too long for a single frame. Body of a [FrameType.TEXT_PART]:
 * `info(1) nonce(2) position(1) bytes`, zero-padded. `info` is as in [TextBody]. The top half of
 * `position` is the index of this part, the bottom half the number of parts. All parts of a text share
 * its nonce. A character may be cut in two, so only the joined bytes are text.
 */
internal class TextPart(
    val bytes: ByteArray,
    val nonce: Int,
    val wantsReply: Boolean,
    val index: Int,
    val count: Int,
) {
    fun toFrame(domainId: Int): Frame {
        val body = ByteArray(FrameType.TEXT_PART.frameClass.bodyBytes)
        body[0] = ((if (wantsReply) REPLY_BIT else 0) or bytes.size).toByte()
        body.putBigEndian(1, nonce.toLong(), 2)
        body[3] = ((index shl 4) or count).toByte()
        bytes.copyInto(body, OFFSET)
        return Frame(FrameType.TEXT_PART, domainId, body)
    }

    companion object {
        private const val OFFSET = 4
        private const val REPLY_BIT = 0x80
        private const val LENGTH_MASK = 0x3F
        private const val MAX_PARTS = 8
        private val CAPACITY = FrameType.TEXT_PART.frameClass.bodyBytes - OFFSET

        const val MAX_TEXT_BYTES = MAX_PARTS * 35

        fun split(text: String, nonce: Int, wantsReply: Boolean): List<TextPart> {
            val bytes = text.encodeToByteArray()
            require(bytes.size in 1..MAX_TEXT_BYTES) {
                "Text must be 1 to $MAX_TEXT_BYTES bytes of UTF-8, was ${bytes.size}"
            }
            val count = (bytes.size + CAPACITY - 1) / CAPACITY
            return List(count) { index ->
                val from = index * CAPACITY
                TextPart(bytes.copyOfRange(from, minOf(from + CAPACITY, bytes.size)), nonce, wantsReply, index, count)
            }
        }

        /** Null if the length or the position is invalid. */
        fun parse(frame: Frame): TextPart? {
            require(frame.type == FrameType.TEXT_PART) { "Not a text part: ${frame.type}" }
            val body = frame.body
            val info = body[0].toInt()
            val length = info and LENGTH_MASK
            val index = body[3].toInt() and 0xFF ushr 4
            val count = body[3].toInt() and 0x0F
            if (length !in 1..CAPACITY || count !in 1..MAX_PARTS || index >= count) return null
            val bytes = body.copyOfRange(OFFSET, OFFSET + length)
            return TextPart(bytes, body.getBigEndian(1, 2).toInt(), info and REPLY_BIT != 0, index, count)
        }

        /** Null if the parts do not form valid text. */
        fun join(parts: List<TextPart>): String? {
            val bytes = parts.fold(ByteArray(0)) { joined, part -> joined + part.bytes }
            return try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                null
            }
        }
    }
}
