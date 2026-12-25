package dev.sonicsdk.bench

import dev.sonicsdk.core.auth.AuthResult
import dev.sonicsdk.core.auth.FrameAuthenticator
import dev.sonicsdk.core.wire.AckBody
import dev.sonicsdk.core.wire.AckStatus
import dev.sonicsdk.core.wire.Frame
import dev.sonicsdk.core.wire.TokenBody
import java.security.MessageDigest
import kotlin.random.Random

/**
 * NO SECURITY. Accepts every token, and anyone can compute its ACKs. It only ties each ACK to its
 * token, so that a success on screen really is an answer to the last burst.
 */
object InsecureAuthenticator : FrameAuthenticator {
    const val DOMAIN_ID = 0x5B

    fun newToken(subjectId: Long): Frame =
        TokenBody(window = 0, subjectId, Random.nextInt(0, 1 shl 16), Random.nextBytes(TokenBody.MAC_BYTES))
            .toFrame(DOMAIN_ID)

    override suspend fun verify(token: Frame): AuthResult = AuthResult.Authentic(AckStatus.VERIFIED)

    override suspend fun createAck(token: Frame, status: AckStatus): Frame =
        AckBody(status, checksum(token)).toFrame(token.domainId)

    override fun verifyAck(sentToken: Frame, ack: Frame): AckStatus? =
        AckBody.parse(ack)?.takeIf { it.mac.contentEquals(checksum(sentToken)) }?.status

    private fun checksum(token: Frame) =
        MessageDigest.getInstance("SHA-256").digest(token.encode()).copyOf(AckBody.MAC_BYTES)
}
