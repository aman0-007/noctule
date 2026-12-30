package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.SlidingWindowCache
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.modem.RawPayload
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import io.github.aman0007.noctule.core.wire.FrameError
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.ArrayDeque
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

public data class ResponderConfig(
    /** Tokens for any other domain are dropped before any cryptography. */
    val domainId: Int,
    /** False for one-way listeners, such as students' phones in a classroom. */
    val acknowledge: Boolean = true,
    /** Includes the slower fallback by default. See [ModemProfile.withSlower]. */
    val profiles: Set<ModemProfile> = ModemProfile.DEFAULT.withSlower,
    /**
     * How long a repeated token gets the same ACK again instead of being verified as a replay. Must
     * outlast a sender's retries, or someone already admitted is told that the token was used.
     * Raise it if senders use a longer [AckMode.AcousticOffline.tryFor].
     */
    val duplicateWindow: Duration = 60.seconds,
    val maxRememberedTokens: Int = 256,
) {
    init {
        require(domainId in 0..0xFFFF) { "domainId must fit in 16 bits: $domainId" }
        require(duplicateWindow.isFinite() && duplicateWindow.isPositive()) {
            "duplicateWindow must be finite and positive"
        }
        require(maxRememberedTokens > 0) { "maxRememberedTokens must be positive" }
    }
}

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
    private class ByteKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is ByteKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    /**
     * Bounded queue that never stalls the listening loop for spam (`Dropped` events are capped at
     * [MAX_BUFFERED_DROPS]) while never discarding admission or rejection events up to
     * [MAX_BUFFERED_EVENTS].
     */
    private class EventBuffer {
        private val lock = Any()
        private val queue = ArrayDeque<ResponderEvent>()
        private var droppedCount = 0
        private val signal = Channel<Unit>(Channel.CONFLATED)

        fun offer(event: ResponderEvent) {
            synchronized(lock) {
                if (event is ResponderEvent.Dropped) {
                    if (droppedCount >= MAX_BUFFERED_DROPS) return
                    droppedCount++
                } else if (queue.size >= MAX_BUFFERED_EVENTS) {
                    val it = queue.iterator()
                    while (it.hasNext()) {
                        if (it.next() is ResponderEvent.Dropped) {
                            it.remove()
                            droppedCount--
                            break
                        }
                    }
                    if (queue.size >= MAX_BUFFERED_EVENTS) return
                }
                queue.addLast(event)
            }
            signal.trySend(Unit)
        }

        suspend fun drainTo(emit: suspend (ResponderEvent) -> Unit) {
            while (true) {
                val closed = signal.receiveCatching().isClosed
                while (true) {
                    val next = synchronized(lock) {
                        queue.pollFirst()?.also { if (it is ResponderEvent.Dropped) droppedCount-- }
                    } ?: break
                    emit(next)
                }
                if (closed) return
            }
        }

        fun close() {
            signal.close()
        }
    }

    // Separate caches so expired or already-redeemed spam cannot evict live VERIFIED tokens.
    private val recentVerified =
        SlidingWindowCache<TokenKey, Decision>(config.duplicateWindow, config.maxRememberedTokens, clock)
    private val recentRejected =
        SlidingWindowCache<TokenKey, Decision>(config.duplicateWindow, config.maxRememberedTokens, clock)
    private val listening = Mutex()

    init {
        require(modem.capabilities.profiles.containsAll(config.profiles)) {
            "Modem does not support all of ${config.profiles}"
        }
    }

    /**
     * Listens until cancelled. Events are buffered so a slow collector never delays an ACK;
     * [ResponderEvent.Dropped] events are capped under backpressure so spam cannot exhaust memory.
     * Fails with [NoctuleAudioException] if the microphone is lost, and with whatever the modem or
     * authenticator throws. Only one collection at a time.
     */
    public fun listen(): Flow<ResponderEvent> = channelFlow {
        check(listening.tryLock()) { "Already listening" }
        val buffer = EventBuffer()
        val emitter = launch {
            buffer.drainTo { send(it) }
        }
        var cancelled = false
        try {
            HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
                modem.openDecoder(DecoderConfig(config.profiles, setOf(FrameClass.STANDARD))).use { decoder ->
                    while (true) {
                        val received = link.receiveTracked()
                        if (received.discontinuous) decoder.reset()
                        val payloads = decoder.decode(received.chunk.samples, received.chunk.length)
                        if (payloads.isEmpty()) continue
                        val seen = if (payloads.size > 1) HashSet<ByteKey>(payloads.size * 2) else null
                        for (raw in payloads) {
                            if (seen != null && !seen.add(ByteKey(raw.bytes))) continue
                            handle(raw, link, decoder, buffer::offer)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            buffer.close()
            if (cancelled) emitter.cancel() else emitter.join()
            listening.unlock()
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(dispatcher)

    private suspend fun handle(
        raw: RawPayload,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        emit: (ResponderEvent) -> Unit,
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
        val known = recentVerified[key]?.takeIf { it.token == token }
            ?: recentRejected[key]?.takeIf { it.token == token }
        // Compare the whole frame: a forgery that reuses a known key must still be verified.
        if (known != null) {
            emit(ResponderEvent.DuplicateSuppressed(token))
            known.ack?.let { sendAck(it, token, raw.profile, decodedAt, link, decoder, emit) }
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
        ack?.let { sendAck(it, token, raw.profile, decodedAt, link, decoder, emit) }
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

    private fun FrameError.toDropReason(): DropReason = when (this) {
        FrameError.BAD_CRC, FrameError.BAD_LENGTH -> DropReason.CORRUPT
        FrameError.UNSUPPORTED_VERSION, FrameError.UNKNOWN_TYPE -> DropReason.UNSUPPORTED
    }

    private companion object {
        const val MAX_BUFFERED_EVENTS = 1024
        const val MAX_BUFFERED_DROPS = 128
    }
}
