package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.DropReason
import io.github.aman0007.noctule.core.session.LinkTiming
import io.github.aman0007.noctule.core.session.ResponderConfig
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.nanoseconds

/** Checks tokens and plays the ACKs. Remembers recent answers, so that a retry is not a replay. */
internal class TokenDesk(
    private val modem: AcousticModem,
    private val authenticator: FrameAuthenticator,
    private val config: ResponderConfig,
    private val timing: LinkTiming,
    private val clock: MonotonicClock,
) {
    private data class TokenKey(val domainId: Int, val subjectId: Long, val nonce: Int)
    private class Decision(val token: Frame, val ack: Frame?)

    // Separate caches so expired or already-redeemed spam cannot evict live VERIFIED tokens.
    private val recentVerified =
        SlidingWindowCache<TokenKey, Decision>(config.duplicateWindow, config.maxRememberedTokens, clock)
    private val recentRejected =
        SlidingWindowCache<TokenKey, Decision>(config.duplicateWindow, config.maxRememberedTokens, clock)

    suspend fun handle(
        heard: HeardFrame,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        emit: (ResponderEvent) -> Unit,
    ) {
        val decodedAt = clock.nanos()
        val token = heard.frame
        if (token.type != FrameType.TOKEN) return emit(ResponderEvent.Dropped(DropReason.UNSUPPORTED))
        if (token.domainId != config.domainId) return emit(ResponderEvent.Dropped(DropReason.OTHER_DOMAIN))

        val body = TokenBody.parse(token)
        val key = TokenKey(token.domainId, body.subjectId, body.nonce)
        val known = recentVerified[key]?.takeIf { it.token == token }
            ?: recentRejected[key]?.takeIf { it.token == token }
        // Compare the whole frame: a forgery that reuses a known key must still be verified.
        if (known != null) {
            emit(ResponderEvent.DuplicateSuppressed(token))
            known.ack?.let { sendAck(it, token, heard.profile, decodedAt, link, decoder, emit) }
            return
        }

        val status = when (val result = authenticator.verify(token)) {
            is AuthResult.Authentic -> result.status
            AuthResult.Unauthentic -> return emit(ResponderEvent.Dropped(DropReason.UNAUTHENTIC))
        }
        // Emitted first: the token is already redeemed, so a failure below must not lose the admission.
        emit(
            if (status == AckStatus.VERIFIED) ResponderEvent.Accepted(token)
            else ResponderEvent.Rejected(token, status),
        )
        val ack = if (config.acknowledge) authenticator.createAck(token, status) else null
        val target = if (status == AckStatus.VERIFIED) recentVerified else recentRejected
        target[key] = Decision(token, ack)
        ack?.let { sendAck(it, token, heard.profile, decodedAt, link, decoder, emit) }
    }

    /** Skips listen-before-talk: the idle guard already keeps other senders out of this gap. */
    private suspend fun sendAck(
        ack: Frame,
        token: Frame,
        profile: ModemProfile,
        decodedAt: Long,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        emit: (ResponderEvent) -> Unit,
    ) {
        val pcm = try {
            modem.encode(ack.encode(), profile)
        } catch (e: ModemException) {
            emit(ResponderEvent.AckFailed(token, e))
            return
        }
        val elapsedNanos = (clock.nanos() - decodedAt).coerceAtLeast(0L)
        delay(timing.ackTurnaround - elapsedNanos.nanoseconds)
        try {
            link.transmit(pcm)
        } catch (e: NoctuleAudioException) {
            emit(ResponderEvent.AckFailed(token, e))
        }
        decoder.reset()
    }
}
