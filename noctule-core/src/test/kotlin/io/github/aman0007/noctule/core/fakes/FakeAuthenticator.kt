package io.github.aman0007.noctule.core.fakes

import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Real HMACs with one fixed key and time bucket. Not the production key scheme. */
class FakeAuthenticator : FrameAuthenticator {
    val verified = mutableListOf<Frame>()
    var verifyDelayMs = 0L
    var ackFailure: Exception? = null
    private val redeemed = mutableSetOf<Pair<Long, Int>>()

    fun token(subjectId: Long, nonce: Int = 1, domainId: Int = 7, status: AckStatus = AckStatus.VERIFIED): Frame {
        // The status is smuggled through the window so tests can request a rejection.
        val window = status.ordinal
        return TokenBody(window, subjectId, nonce, tokenMac(domainId, window, subjectId, nonce)).toFrame(domainId)
    }

    override suspend fun verify(token: Frame): AuthResult {
        delay(verifyDelayMs)
        verified += token
        val body = TokenBody.parse(token)
        if (!body.mac.contentEquals(tokenMac(token.domainId, body.window, body.subjectId, body.nonce))) {
            return AuthResult.Unauthentic
        }
        val status = AckStatus.entries[body.window]
        if (status != AckStatus.VERIFIED) return AuthResult.Authentic(status)
        val fresh = redeemed.add(body.subjectId to body.nonce)
        return AuthResult.Authentic(if (fresh) AckStatus.VERIFIED else AckStatus.ALREADY_REDEEMED)
    }

    override suspend fun createAck(token: Frame, status: AckStatus): Frame {
        ackFailure?.let { throw it }
        return AckBody(status, ackMac(token, status)).toFrame(token.domainId)
    }

    override fun verifyAck(sentToken: Frame, ack: Frame): AckStatus? =
        AckBody.parse(ack)?.takeIf { it.mac.contentEquals(ackMac(sentToken, it.status)) }?.status

    private fun tokenMac(domainId: Int, window: Int, subjectId: Long, nonce: Int) = hmac(
        8, ByteBuffer.allocate(20).putInt(domainId).putInt(window).putLong(subjectId).putInt(nonce).array(),
    )

    private fun ackMac(token: Frame, status: AckStatus) = hmac(6, token.encode() + status.ordinal.toByte())

    private fun hmac(size: Int, input: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec("test".toByteArray(), "HmacSHA256"))
        doFinal(input).copyOf(size)
    }
}
