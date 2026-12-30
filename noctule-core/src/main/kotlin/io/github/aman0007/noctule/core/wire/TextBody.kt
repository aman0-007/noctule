package io.github.aman0007.noctule.core.wire

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest

/**
 * Body of a [FrameType.TEXT] or [FrameType.TEXT_LONG]: `info(1) nonce(2) text`, zero-padded. The
 * top bit of `info` asks for a reply and the low 6 bits hold the length of the UTF-8 text.
 *
 * Text is neither secret nor signed: anyone nearby can read it, send it or replay it.
 */
public class TextBody(
    public val text: String,
    /** Tells a repeat of a lost message apart from the same text sent again on purpose. */
    public val nonce: Int,
    /** False for messages to many phones, whose replies would drown each other out. */
    public val wantsReply: Boolean,
) {
    private val textBytes = text.encodeToByteArray()

    init {
        require(textBytes.size in 1..MAX_TEXT_BYTES) {
            "Text must be 1 to $MAX_TEXT_BYTES bytes of UTF-8, was ${textBytes.size}"
        }
        require(nonce in 0..0xFFFF) { "nonce must fit in 16 bits: $nonce" }
    }

    /** Uses the shortest frame that holds the text. */
    public fun toFrame(domainId: Int): Frame {
        val type = if (textBytes.size <= capacity(FrameType.TEXT)) FrameType.TEXT else FrameType.TEXT_LONG
        val body = ByteArray(type.frameClass.bodyBytes)
        body[0] = ((if (wantsReply) REPLY_BIT else 0) or textBytes.size).toByte()
        body.putBigEndian(1, nonce.toLong(), 2)
        textBytes.copyInto(body, TEXT_OFFSET)
        return Frame(type, domainId, body)
    }

    public companion object {
        private const val TEXT_OFFSET = 3
        private const val REPLY_BIT = 0x80
        private const val LENGTH_MASK = 0x3F

        /** Plain English takes one byte per character, Hindi three and most emoji four or more. */
        public const val MAX_TEXT_BYTES: Int = 36

        private fun capacity(type: FrameType) = type.frameClass.bodyBytes - TEXT_OFFSET

        /** Null if the length or the text is invalid. */
        public fun parse(frame: Frame): TextBody? {
            require(frame.type == FrameType.TEXT || frame.type == FrameType.TEXT_LONG) {
                "Not a text frame: ${frame.type}"
            }
            val body = frame.body
            val info = body[0].toInt()
            val length = info and LENGTH_MASK
            if (length !in 1..capacity(frame.type)) return null
            val text = try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body, TEXT_OFFSET, length)).toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            return TextBody(text, body.getBigEndian(1, 2).toInt(), info and REPLY_BIT != 0)
        }

        /**
         * The [FrameType.TEXT_ACK] for a received text frame: the first 7 bytes of its SHA-256. It shows
         * which message was heard, but proves nothing about who heard it.
         */
        public fun ackFor(textFrame: Frame): Frame {
            val digest = MessageDigest.getInstance("SHA-256").digest(textFrame.encode())
            return Frame(FrameType.TEXT_ACK, textFrame.domainId, digest.copyOf(FrameType.TEXT_ACK.frameClass.bodyBytes))
        }
    }
}
