package io.github.aman0007.noctule.core.wire

/** Body of a [FrameType.TOKEN]: `window(1) subjectId(6) nonce(4) mac(8)`. */
public class TokenBody(
    /** Low byte of the time bucket. Expand it with [TimeWindow.reconstruct] before checking the MAC. */
    public val window: Int,
    /** 48-bit ticket, user or session ID. */
    public val subjectId: Long,
    public val nonce: Int,
    mac: ByteArray,
) {
    private val macBytes = mac.copyOf()
    public val mac: ByteArray get() = macBytes.copyOf()

    init {
        require(window in 0..0xFF) { "window must fit in 8 bits: $window" }
        require(subjectId in 0..MAX_SUBJECT_ID) { "subjectId must fit in 48 bits" }
        require(mac.size == MAC_BYTES) { "Token MAC must be $MAC_BYTES bytes, was ${mac.size}" }
    }

    public fun toFrame(domainId: Int): Frame {
        val body = ByteArray(FrameType.TOKEN.frameClass.bodyBytes)
        body[0] = window.toByte()
        body.putBigEndian(1, subjectId, 6)
        body.putBigEndian(7, nonce.toLong(), 4)
        macBytes.copyInto(body, 11)
        return Frame(FrameType.TOKEN, domainId, body)
    }

    public companion object {
        public const val MAC_BYTES: Int = 8
        public const val MAX_SUBJECT_ID: Long = 0xFFFF_FFFF_FFFFL

        public fun parse(frame: Frame): TokenBody {
            require(frame.type == FrameType.TOKEN) { "Not a token frame: ${frame.type}" }
            val body = frame.body
            return TokenBody(
                window = body[0].toInt() and 0xFF,
                subjectId = body.getBigEndian(1, 6),
                nonce = body.getBigEndian(7, 4).toInt(),
                mac = body.copyOfRange(11, 19),
            )
        }
    }
}

/** What the verifier decided about an authentic token. */
public enum class AckStatus(internal val code: Int) {
    VERIFIED(1),
    ALREADY_REDEEMED(2),
    EXPIRED(3),
    DENIED(4),
    ;

    public companion object {
        internal fun ofCode(code: Int): AckStatus? = entries.firstOrNull { it.code == code }
    }
}

/** Body of a [FrameType.ACK]: `status(1) mac(6)`. */
public class AckBody(public val status: AckStatus, mac: ByteArray) {
    private val macBytes = mac.copyOf()
    public val mac: ByteArray get() = macBytes.copyOf()

    init {
        require(mac.size == MAC_BYTES) { "ACK MAC must be $MAC_BYTES bytes, was ${mac.size}" }
    }

    public fun toFrame(domainId: Int): Frame =
        Frame(FrameType.ACK, domainId, byteArrayOf(status.code.toByte()) + macBytes)

    public companion object {
        public const val MAC_BYTES: Int = 6

        /** Null if the status code is unknown, for example from a newer peer. */
        public fun parse(frame: Frame): AckBody? {
            require(frame.type == FrameType.ACK) { "Not an ACK frame: ${frame.type}" }
            val body = frame.body
            val status = AckStatus.ofCode(body[0].toInt() and 0xFF) ?: return null
            return AckBody(status, body.copyOfRange(1, 7))
        }
    }
}

/** Body of a [FrameType.CHALLENGE]: `nonce(7)`. */
public class ChallengeBody(nonce: ByteArray) {
    private val nonceBytes = nonce.copyOf()
    public val nonce: ByteArray get() = nonceBytes.copyOf()

    init {
        require(nonce.size == NONCE_BYTES) { "Challenge nonce must be $NONCE_BYTES bytes, was ${nonce.size}" }
    }

    public fun toFrame(domainId: Int): Frame = Frame(FrameType.CHALLENGE, domainId, nonceBytes)

    public companion object {
        public const val NONCE_BYTES: Int = 7

        public fun parse(frame: Frame): ChallengeBody {
            require(frame.type == FrameType.CHALLENGE) { "Not a challenge frame: ${frame.type}" }
            return ChallengeBody(frame.body)
        }
    }
}
