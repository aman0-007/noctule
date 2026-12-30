package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.core.wire.FrameClass
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Eeko's own parcel for short texts. The SDK's v1 frames carry tickets, not text, so Eeko uses the
 * SDK's modem with a layout of its own. The top two bits hold version 3, which SDK validators ignore.
 *
 * Message: `[label][length][seal 8][text, zero-padded][check 2]` in 24 or 44 bytes.
 * Reply:   `[label][0][seal 8 of the message it answers][check 2]` in 12 bytes.
 */
class Packet private constructor(val bytes: ByteArray) {
    val isReply get() = bytes[0] == REPLY
    val textBytes get() = bytes.copyOfRange(TEXT_AT, TEXT_AT + textLength)
    val text get() = textBytes.decodeToString()
    val seal get() = bytes.copyOfRange(SEAL_AT, TEXT_AT)
    val check get() = readCheck(bytes)

    /** Bytes that ggwave adds so that the receiver can repair damage. */
    val spareBytes get() = maxOf(4, 2 * (bytes.size / 5))
    private val textLength get() = bytes[1].toInt()

    val checkOk get() = crc16(bytes, bytes.size - CHECK) == check
    val sealOk get() = seal.contentEquals(sealOf(textBytes))

    enum class Part { LABEL, SEAL, TEXT, EMPTY, CHECK }

    fun partOf(index: Int) = when {
        index < SEAL_AT -> Part.LABEL
        index < TEXT_AT -> Part.SEAL
        index >= bytes.size - CHECK -> Part.CHECK
        index < TEXT_AT + textLength -> Part.TEXT
        else -> Part.EMPTY
    }

    companion object {
        private const val MESSAGE: Byte = 0xE1.toByte()
        private const val REPLY: Byte = 0xE2.toByte()
        private const val SEAL_AT = 2
        private const val TEXT_AT = 10
        private const val CHECK = 2
        private const val OVERHEAD = TEXT_AT + CHECK
        val MAX_TEXT_BYTES = FrameClass.LONG.bytes - OVERHEAD

        /** Every copy of Eeko has this key, so the seal shows how sealing works and hides nothing. */
        private val key = SecretKeySpec("eeko demo key, not a secret".encodeToByteArray(), "HmacSHA256")

        fun message(text: String): Packet {
            val body = text.encodeToByteArray()
            require(body.size in 1..MAX_TEXT_BYTES) { "Text must be 1 to $MAX_TEXT_BYTES bytes" }
            val size = listOf(FrameClass.STANDARD, FrameClass.LONG).first { it.bytes - OVERHEAD >= body.size }.bytes
            return build(MESSAGE, body, sealOf(body), size)
        }

        fun replyTo(message: Packet) = build(REPLY, ByteArray(0), message.seal, FrameClass.SHORT.bytes)

        /** Null if this cannot be an Eeko parcel. The result still needs [checkOk] and [sealOk]. */
        fun parse(bytes: ByteArray): Packet? {
            val room = bytes.size - OVERHEAD
            if (room < 0) return null
            val length = bytes[1].toInt()
            return when (bytes[0]) {
                MESSAGE -> Packet(bytes.copyOf()).takeIf { length in 1..room }
                REPLY -> Packet(bytes.copyOf()).takeIf { length == 0 }
                else -> null
            }
        }

        private fun build(label: Byte, body: ByteArray, seal: ByteArray, size: Int): Packet {
            val out = ByteArray(size)
            out[0] = label
            out[1] = body.size.toByte()
            seal.copyInto(out, SEAL_AT)
            body.copyInto(out, TEXT_AT)
            val crc = crc16(out, size - CHECK)
            out[size - 2] = (crc shr 8).toByte()
            out[size - 1] = crc.toByte()
            return Packet(out)
        }

        private fun sealOf(body: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run { init(key); doFinal(body) }.copyOf(TEXT_AT - SEAL_AT)

        private fun readCheck(b: ByteArray) = (b[b.size - 2].toInt() and 0xFF shl 8) or (b[b.size - 1].toInt() and 0xFF)

        /** CRC-16/CCITT-FALSE. */
        fun crc16(data: ByteArray, length: Int): Int {
            var crc = 0xFFFF
            for (i in 0 until length) {
                crc = crc xor (data[i].toInt() and 0xFF shl 8)
                repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
                crc = crc and 0xFFFF
            }
            return crc
        }
    }
}
