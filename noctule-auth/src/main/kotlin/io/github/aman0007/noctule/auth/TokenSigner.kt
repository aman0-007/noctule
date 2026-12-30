package io.github.aman0007.noctule.auth

import io.github.aman0007.noctule.auth.internal.ackMac
import io.github.aman0007.noctule.auth.internal.challengeTokenMac
import io.github.aman0007.noctule.auth.internal.tokenMac
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.ChallengeResponder
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TimeWindow
import io.github.aman0007.noctule.core.wire.TokenBody
import java.security.MessageDigest
import java.security.SecureRandom

/** Wall-clock time. Signer and verifier must agree to within the verifier's allowed skew. */
public fun interface EpochClock {
    public fun seconds(): Long

    public companion object {
        public val SYSTEM: EpochClock = EpochClock { Math.floorDiv(System.currentTimeMillis(), 1000L) }
    }
}

/**
 * Makes tokens, and checks the ACKs that answer them. For a rider's ticket, or for a room's
 * broadcast sent with `AckMode.None`.
 */
public class TokenSigner(
    private val key: TokenKey,
    private val clock: EpochClock = EpochClock.SYSTEM,
) : FrameAuthenticator, ChallengeResponder {
    private val random = SecureRandom()

    /**
     * Makes a token for the current time with a new 32-bit random nonce. Call it for each
     * `SenderSession.send`: a token expires within about a minute, and each one is accepted once.
     */
    public fun newToken(): Frame = createToken { secret, unsigned, bucket -> tokenMac(secret, unsigned, bucket) }

    /** Makes a token cryptographically bound to [challenge] for the challenge-response flow. */
    override fun signChallengeResponse(challenge: Frame): Frame {
        require(challenge.type == FrameType.CHALLENGE) { "Expected CHALLENGE frame: ${challenge.type}" }
        require(challenge.domainId == key.domainId) {
            "Challenge domainId ${challenge.domainId} does not match key domainId ${key.domainId}"
        }
        return createToken { secret, unsigned, bucket -> challengeTokenMac(secret, challenge, unsigned, bucket) }
    }

    private fun createToken(computeMac: (ByteArray, Frame, Long) -> ByteArray): Frame {
        val bucket = TimeWindow.bucketAt(clock.seconds())
        val nonce = random.nextInt()
        fun frame(mac: ByteArray) =
            TokenBody(TimeWindow.toWire(bucket), key.subjectId, nonce, mac).toFrame(key.domainId)
        val unsigned = frame(ByteArray(TokenBody.MAC_BYTES))
        return frame(key.use { computeMac(it, unsigned, bucket) })
    }

    override fun verifyAck(sentToken: Frame, ack: Frame): AckStatus? {
        if (sentToken.type != FrameType.TOKEN || ack.domainId != sentToken.domainId) return null
        val body = AckBody.parse(ack) ?: return null
        val expected = key.use { ackMac(it, sentToken, body.status) }
        return body.status.takeIf { MessageDigest.isEqual(expected, body.mac) }
    }

    /** A signer has no ledger, so it cannot admit anyone. */
    override suspend fun verify(token: Frame): AuthResult = AuthResult.Unauthentic

    override suspend fun createAck(token: Frame, status: AckStatus): Frame =
        throw UnsupportedOperationException("Use TokenVerifier to answer tokens")
}
