package dev.sonicsdk.core.session

import dev.sonicsdk.core.audio.MonotonicClock
import dev.sonicsdk.core.audio.PcmPort
import dev.sonicsdk.core.audio.SonicAudioException
import dev.sonicsdk.core.auth.AuthResult
import dev.sonicsdk.core.auth.FrameAuthenticator
import dev.sonicsdk.core.internal.HalfDuplexLink
import dev.sonicsdk.core.internal.SlidingWindowCache
import dev.sonicsdk.core.modem.AcousticModem
import dev.sonicsdk.core.modem.DecoderConfig
import dev.sonicsdk.core.modem.ModemProfile
import dev.sonicsdk.core.modem.RawPayload
import dev.sonicsdk.core.wire.AckStatus
import dev.sonicsdk.core.wire.Frame
import dev.sonicsdk.core.wire.FrameClass
import dev.sonicsdk.core.wire.FrameDecodeResult
import dev.sonicsdk.core.wire.FrameError
import dev.sonicsdk.core.wire.FrameType
import dev.sonicsdk.core.wire.TokenBody
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

public data class ResponderConfig(
    /** Tokens for any other domain are dropped before any cryptography. */
    val domainId: Int,
    /** False for one-way listeners, such as students' phones in a classroom. */
    val acknowledge: Boolean = true,
    val profiles: Set<ModemProfile> = setOf(ModemProfile.DEFAULT),
    /**
     * How long a repeated token gets the same ACK again instead of being verified as a replay. Must
     * outlast a sender's retries, or someone already admitted is told that the token was used.
     * Raise it if senders use a longer ACK window, more attempts or a longer `maxChannelWait`.
     */
    val duplicateWindow: Duration = 20.seconds,
    val maxRememberedTokens: Int = 256,
)

/** Receives tokens, for example at a validator, and answers with signed ACKs. */
public class ResponderSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    private val authenticator: FrameAuthenticator,
    private val config: ResponderConfig,
    private val timing: LinkTiming = LinkTiming(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private data class TokenKey(val domainId: Int, val subjectId: Long, val nonce: Int)
    private class Decision(val token: Frame, val ack: Frame?)

    private val recent =
        SlidingWindowCache<TokenKey, Decision>(config.duplicateWindow, config.maxRememberedTokens, clock)
    private val listening = Mutex()

    init {
        require(modem.capabilities.profiles.containsAll(config.profiles)) {
            "Modem does not support all of ${config.profiles}"
        }
    }

    /**
     * Listens until cancelled. Events are buffered, so a slow collector never delays an ACK.
     * Fails with [SonicAudioException] if the microphone is lost, and with whatever the modem or
     * authenticator throws. Only one collection at a time.
     */
    public fun listen(): Flow<ResponderEvent> = flow {
        check(listening.tryLock()) { "Already listening" }
        try {
            HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
                modem.openDecoder(DecoderConfig(config.profiles, setOf(FrameClass.STANDARD))).use { decoder ->
                    while (true) {
                        val chunk = link.receive()
                        val payloads = decoder.decode(chunk.samples, chunk.length)
                        for (raw in payloads.distinctBy { it.bytes.toList() }) {
                            handle(raw, link, decoder)
                        }
                    }
                }
            }
        } finally {
            listening.unlock()
        }
    }.buffer(Channel.UNLIMITED).flowOn(dispatcher)

    private suspend fun FlowCollector<ResponderEvent>.handle(
        raw: RawPayload,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
    ) {
        val decodedAt = clock.nanos()
        val token = when (val result = Frame.decode(raw.bytes)) {
            is FrameDecodeResult.Valid -> result.frame
            is FrameDecodeResult.Invalid -> return emit(ResponderEvent.Dropped(result.error.toDropReason()))
        }
        if (token.type != FrameType.TOKEN) return emit(ResponderEvent.Dropped(DropReason.UNSUPPORTED))
        if (token.domainId != config.domainId) return emit(ResponderEvent.Dropped(DropReason.OTHER_DOMAIN))

        val body = TokenBody.parse(token)
        val key = TokenKey(token.domainId, body.subjectId, body.nonce)
        val known = recent[key]
        // Compare the whole frame: a forgery that reuses a known key must still be verified.
        if (known != null && known.token == token) {
            emit(ResponderEvent.DuplicateSuppressed(token))
            known.ack?.let { sendAck(it, token, raw.profile, decodedAt, link, decoder) }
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
        recent[key] = Decision(token, ack)
        ack?.let { sendAck(it, token, raw.profile, decodedAt, link, decoder) }
    }

    /** Skips listen-before-talk: the idle guard already keeps other senders out of this gap. */
    private suspend fun FlowCollector<ResponderEvent>.sendAck(
        ack: Frame,
        token: Frame,
        profile: ModemProfile,
        decodedAt: Long,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
    ) {
        val pcm = modem.encode(ack.encode(), profile)
        delay(timing.ackTurnaround - (clock.nanos() - decodedAt).nanoseconds)
        try {
            link.transmit(pcm)
        } catch (e: SonicAudioException) {
            emit(ResponderEvent.AckFailed(token, e))
        }
        decoder.reset()
    }

    private fun FrameError.toDropReason(): DropReason = when (this) {
        FrameError.BAD_CRC, FrameError.BAD_LENGTH -> DropReason.CORRUPT
        FrameError.UNSUPPORTED_VERSION, FrameError.UNKNOWN_TYPE -> DropReason.UNSUPPORTED
    }
}
