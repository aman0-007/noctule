package io.github.aman0007.noctule.modem.ggwave

import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.modem.RawPayload

/**
 * Owns one native decoder. The interface asks for single-threaded use, but every call is locked
 * anyway: a stray [close] from another thread must not free memory that [decode] is using.
 */
internal class GgwaveDecoder(private var handle: Long) : AcousticModem.Decoder {
    private val lock = Any()

    override fun decode(pcm: FloatArray, length: Int): List<RawPayload> {
        require(length in 0..pcm.size) { "length $length exceeds buffer of ${pcm.size}" }
        val records = synchronized(lock) {
            val open = openHandle()
            nativeCall { GgwaveNative.decode(open, pcm, length) }
        } ?: return emptyList()
        return parse(records)
    }

    override fun reset(): Unit = synchronized(lock) {
        val open = openHandle()
        nativeCall { GgwaveNative.resetDecoder(open) }
    }

    override fun close(): Unit = synchronized(lock) {
        val open = handle
        handle = CLOSED
        if (open != CLOSED) GgwaveNative.closeDecoder(open)
    }

    private fun openHandle(): Long = handle.also { check(it != CLOSED) { "Decoder is closed" } }

    private fun parse(records: ByteArray): List<RawPayload> = buildList {
        var offset = 0
        while (offset < records.size) {
            val profile = ModemProfile.entries.first { it.nativeId == records[offset].toInt() }
            val start = offset + 2
            val end = start + records[offset + 1]
            add(RawPayload(records.copyOfRange(start, end), profile))
            offset = end
        }
    }

    private companion object {
        const val CLOSED = 0L
    }
}
