package io.github.aman0007.noctule.eeko

import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType

/** One of the SDK's text frames, taken apart to be drawn. The layout is in docs/WIRE_FORMAT.md. */
class Parcel(frame: Frame) {
    val bytes: ByteArray = frame.encode()
    private val textAt = NUMBER_AT + NUMBER + if (frame.type == FrameType.TEXT_PART) 1 else 0
    private val textLength = bytes[INFO_AT].toInt() and LENGTH_MASK

    /** Picked at random for each message, so that a repeat is not mistaken for a new one. */
    val number get() = pairAt(NUMBER_AT)

    /** The check sum written on the parcel. */
    val check get() = pairAt(bytes.size - CHECK)

    /** Bytes that ggwave adds so that the receiver can repair damage. */
    val spareBytes get() = maxOf(4, 2 * (bytes.size / 5))

    enum class Part { LABEL, NUMBER, TEXT, EMPTY, CHECK }

    fun partOf(index: Int) = when {
        index >= bytes.size - CHECK -> Part.CHECK
        index in NUMBER_AT until NUMBER_AT + NUMBER -> Part.NUMBER
        index < textAt -> Part.LABEL
        index < textAt + textLength -> Part.TEXT
        else -> Part.EMPTY
    }

    /** Adds the parcel up again: CRC-16/CCITT-FALSE. */
    fun sum(): Int {
        var crc = 0xFFFF
        for (i in 0 until bytes.size - CHECK) {
            crc = crc xor (bytes[i].toInt() and 0xFF shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
            crc = crc and 0xFFFF
        }
        return crc
    }

    private fun pairAt(i: Int) = (bytes[i].toInt() and 0xFF shl 8) or (bytes[i + 1].toInt() and 0xFF)

    private companion object {
        const val INFO_AT = 3
        const val NUMBER_AT = 4
        const val NUMBER = 2
        const val CHECK = 2
        const val LENGTH_MASK = 0x3F
    }
}
