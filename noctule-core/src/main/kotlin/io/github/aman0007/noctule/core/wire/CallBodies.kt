package io.github.aman0007.noctule.core.wire

/**
 * Body of a [FrameType.CALL]: `turns(1) subject(6)`. With 0 turns, the gate calls [subjectId] alone,
 * which answers with its token. Otherwise everyone who still waits says [HelloBody] in one of the
 * [turns], picked at random, and [subjectId] is 0.
 */
public class CallBody(public val subjectId: Long, public val turns: Int = 0) {
    init {
        require(turns in 0..MAX_TURNS) { "turns must be in 0..$MAX_TURNS: $turns" }
        requireSubject(subjectId)
    }

    public fun toFrame(domainId: Int): Frame =
        Frame(FrameType.CALL, domainId, byteArrayOf(turns.toByte()) + subjectBytes(subjectId))

    public companion object {
        public const val MAX_TURNS: Int = 32

        /** Null if the number of turns is out of range. */
        public fun parse(frame: Frame): CallBody? {
            require(frame.type == FrameType.CALL) { "Not a call: ${frame.type}" }
            val turns = frame.body[0].toInt() and 0xFF
            return if (turns > MAX_TURNS) null else CallBody(subjectOf(frame), turns)
        }
    }
}

/** Body of a [FrameType.HELLO]: `reserved(1) subject(6)`. Unsigned, so it only earns a call. */
public class HelloBody(public val subjectId: Long) {
    init {
        requireSubject(subjectId)
    }

    public fun toFrame(domainId: Int): Frame = Frame(FrameType.HELLO, domainId, ByteArray(1) + subjectBytes(subjectId))

    public companion object {
        public fun parse(frame: Frame): HelloBody {
            require(frame.type == FrameType.HELLO) { "Not a hello: ${frame.type}" }
            return HelloBody(subjectOf(frame))
        }
    }
}

private const val SUBJECT_BYTES = 6

private fun requireSubject(subjectId: Long) =
    require(subjectId in 0..TokenBody.MAX_SUBJECT_ID) { "subjectId must fit in 48 bits" }

private fun subjectBytes(subjectId: Long) =
    ByteArray(SUBJECT_BYTES).also { it.putBigEndian(0, subjectId, SUBJECT_BYTES) }

private fun subjectOf(frame: Frame) = frame.body.getBigEndian(1, SUBJECT_BYTES)
