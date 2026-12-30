package io.github.aman0007.noctule.core.wire

internal fun ByteArray.putBigEndian(offset: Int, value: Long, byteCount: Int) {
    for (i in 0 until byteCount) {
        this[offset + i] = (value ushr (8 * (byteCount - 1 - i))).toByte()
    }
}

internal fun ByteArray.getBigEndian(offset: Int, byteCount: Int): Long {
    var value = 0L
    for (i in 0 until byteCount) value = (value shl 8) or (this[offset + i].toLong() and 0xFF)
    return value
}
