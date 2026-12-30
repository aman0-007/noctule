package io.github.aman0007.noctule.core.wire

/** CRC-16/CCITT-FALSE: poly 0x1021, init 0xFFFF, no reflection, xorOut 0x0000. */
internal object Crc16 {
    private val TABLE = IntArray(256) { index ->
        var crc = index shl 8
        repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
        crc and 0xFFFF
    }

    fun compute(bytes: ByteArray, length: Int = bytes.size): Int {
        var crc = 0xFFFF
        for (i in 0 until length) {
            crc = ((crc shl 8) xor TABLE[(crc ushr 8) xor (bytes[i].toInt() and 0xFF)]) and 0xFFFF
        }
        return crc
    }
}
