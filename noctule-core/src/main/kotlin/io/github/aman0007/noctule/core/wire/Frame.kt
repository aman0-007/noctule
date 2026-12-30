package io.github.aman0007.noctule.core.wire

/** Fixed on-air frame lengths. The modem runs in fixed-length mode, so these are the only sizes. */
public enum class FrameClass(public val bytes: Int) {
    /** ACK and challenge frames. */
    SHORT(12),

    /** Token and short text frames. */
    STANDARD(24),

    /** Longer text frames. */
    LONG(44),
    ;

    public val bodyBytes: Int get() = bytes - Frame.OVERHEAD_BYTES

    public companion object {
        public fun ofSize(bytes: Int): FrameClass? = entries.firstOrNull { it.bytes == bytes }
    }
}

/** The 4-bit type field. Codes 0 and 10-15 are reserved. */
public enum class FrameType(internal val code: Int, public val frameClass: FrameClass) {
    TOKEN(1, FrameClass.STANDARD),
    ACK(2, FrameClass.SHORT),
    CHALLENGE(3, FrameClass.SHORT),
    TEXT(4, FrameClass.STANDARD),
    TEXT_LONG(5, FrameClass.LONG),
    TEXT_ACK(6, FrameClass.SHORT),

    /** A gate asks one phone, or all of them, to answer. See [CallBody]. */
    CALL(7, FrameClass.SHORT),

    /** A phone's answer to a call for everyone. See [HelloBody]. */
    HELLO(8, FrameClass.SHORT),

    /** One piece of a text that is too long for a single frame. */
    TEXT_PART(9, FrameClass.LONG),
    ;

    internal companion object {
        fun ofCode(code: Int): FrameType? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One protocol frame. [body] is opaque here; see [TokenBody], [AckBody], [ChallengeBody] and [TextBody].
 * Immutable: byte arrays are copied on the way in and out.
 */
public class Frame private constructor(
    public val type: FrameType,
    public val domainId: Int,
    private val bodyBytes: ByteArray,
    public val flags: Int,
    @Suppress("UNUSED_PARAMETER") trustedCopy: Boolean,
) {
    public constructor(
        type: FrameType,
        domainId: Int,
        body: ByteArray,
        flags: Int = 0,
    ) : this(type, domainId, body.copyOf(), flags, trustedCopy = true)

    public val body: ByteArray get() = bodyBytes.copyOf()

    init {
        require(domainId in 0..0xFFFF) { "domainId must fit in 16 bits: $domainId" }
        require(flags in 0..0b11) { "flags must fit in 2 bits: $flags" }
        require(bodyBytes.size == type.frameClass.bodyBytes) {
            "$type body must be ${type.frameClass.bodyBytes} bytes, was ${bodyBytes.size}"
        }
    }

    /** Serialises to exactly `type.frameClass.bytes` bytes, CRC included. */
    public fun encode(): ByteArray {
        val out = ByteArray(type.frameClass.bytes)
        out[0] = ((VERSION shl 6) or (type.code shl 2) or flags).toByte()
        out.putBigEndian(1, domainId.toLong(), 2)
        bodyBytes.copyInto(out, HEADER_BYTES)
        val crcOffset = out.size - CRC_BYTES
        out.putBigEndian(crcOffset, Crc16.compute(out, crcOffset).toLong(), CRC_BYTES)
        return out
    }

    override fun equals(other: Any?): Boolean = other is Frame && type == other.type &&
        domainId == other.domainId && flags == other.flags && bodyBytes.contentEquals(other.bodyBytes)

    override fun hashCode(): Int =
        31 * (31 * (31 * type.hashCode() + domainId) + flags) + bodyBytes.contentHashCode()

    /** Leaves the body out, because it carries authentication material. */
    override fun toString(): String = "Frame(type=$type, domainId=$domainId, flags=$flags)"

    public companion object {
        /** Starts at 1 so that an all-zero buffer is never a valid header. */
        public const val VERSION: Int = 1
        internal const val HEADER_BYTES = 3
        internal const val CRC_BYTES = 2
        internal const val OVERHEAD_BYTES = HEADER_BYTES + CRC_BYTES

        /** Parses untrusted bytes. Never throws; a passing CRC says nothing about authenticity. */
        public fun decode(bytes: ByteArray): FrameDecodeResult {
            val frameClass = FrameClass.ofSize(bytes.size)
                ?: return FrameDecodeResult.Invalid(FrameError.BAD_LENGTH)
            val crcOffset = bytes.size - CRC_BYTES
            if (Crc16.compute(bytes, crcOffset).toLong() != bytes.getBigEndian(crcOffset, CRC_BYTES)) {
                return FrameDecodeResult.Invalid(FrameError.BAD_CRC)
            }
            val header = bytes[0].toInt() and 0xFF
            if (header ushr 6 != VERSION) return FrameDecodeResult.Invalid(FrameError.UNSUPPORTED_VERSION)
            val type = FrameType.ofCode((header ushr 2) and 0xF)
                ?: return FrameDecodeResult.Invalid(FrameError.UNKNOWN_TYPE)
            if (type.frameClass != frameClass) return FrameDecodeResult.Invalid(FrameError.BAD_LENGTH)
            return FrameDecodeResult.Valid(
                Frame(
                    type = type,
                    domainId = bytes.getBigEndian(1, 2).toInt(),
                    bodyBytes = bytes.copyOfRange(HEADER_BYTES, crcOffset),
                    flags = header and 0b11,
                    trustedCopy = true,
                ),
            )
        }
    }
}

public sealed interface FrameDecodeResult {
    public data class Valid(val frame: Frame) : FrameDecodeResult
    public data class Invalid(val error: FrameError) : FrameDecodeResult
}

public enum class FrameError { BAD_LENGTH, BAD_CRC, UNSUPPORTED_VERSION, UNKNOWN_TYPE }
