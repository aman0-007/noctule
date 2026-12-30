package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.ChallengeAuthenticator
import io.github.aman0007.noctule.core.auth.ChallengeResponder
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.ListenBeforeTalk
import io.github.aman0007.noctule.core.internal.SlidingWindowCache
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.modem.RawPayload
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.ChallengeBody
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.ArrayDeque
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

public data class ChallengeResponderConfig(
    /** Tokens and challenges for any other domain are ignored before cryptography. */
    val domainId: Int,
    /** False for one-way challenge listeners that do not play ACKs back. */
    val acknowledge: Boolean = true,
    val profiles: Set<ModemProfile> = setOf(ModemProfile.DEFAULT),
    /** Profile used when transmitting [FrameType.CHALLENGE] frames. */
    val challengeProfile: ModemProfile = profiles.firstOrNull() ?: ModemProfile.DEFAULT,
    /** How long an issued challenge stays valid for a response. */
    val challengeTtl: Duration = 15.seconds,
    val maxActiveChallenges: Int = 16,
    /** How long a repeated response token gets its cached ACK without re-checking the ledger. */
    val duplicateWindow: Duration = 20.seconds,
    val maxRememberedTokens: Int = 256,
    val sessionConfig: SessionConfig = SessionConfig(),
) {
    init {
        require(domainId in 0..0xFFFF) { "domainId must fit in 16 bits: $domainId" }
        require(profiles.isNotEmpty()) { "At least one profile is required" }
        require(challengeProfile in profiles) { "challengeProfile must be included in profiles" }
        require(challengeTtl.isFinite() && challengeTtl.isPositive()) { "challengeTtl must be finite and positive" }
        require(maxActiveChallenges > 0) { "maxActiveChallenges must be positive" }
        require(duplicateWindow.isFinite() && duplicateWindow.isPositive()) {
            "duplicateWindow must be finite and positive"
        }
        require(maxRememberedTokens > 0) { "maxRememberedTokens must be positive" }
    }
}

public sealed interface ChallengeEvent {
    public data class Issued(val challenge: Frame) : ChallengeEvent
    public data class Accepted(val challenge: Frame, val token: Frame) : ChallengeEvent {
        /** Whose ticket it is: the `subjectId` its key was derived for. */
        val subjectId: Long get() = TokenBody.parse(token).subjectId
    }
    public data class Rejected(val challenge: Frame, val token: Frame, val status: AckStatus) : ChallengeEvent {
        /** Whose ticket it is: the `subjectId` its key was derived for. */
        val subjectId: Long get() = TokenBody.parse(token).subjectId
    }
    public data class DuplicateSuppressed(val token: Frame) : ChallengeEvent
    public data class Dropped(val reason: DropReason) : ChallengeEvent
    public data class ChallengeFailed(val challenge: Frame?, val cause: Throwable) : ChallengeEvent
    public data class AckFailed(val token: Frame, val cause: Throwable) : ChallengeEvent
}

public data class ChallengeSenderConfig(
    val domainId: Int,
    /** Maximum time to wait for a matching [FrameType.CHALLENGE] frame. */
    val challengeTimeout: Duration = 5.seconds,
    val ackWindow: Duration = 2.seconds,
    val maxAttempts: Int = 2,
    val sessionConfig: SessionConfig = SessionConfig(),
) {
    init {
        require(domainId in 0..0xFFFF) { "domainId must fit in 16 bits: $domainId" }
        require(challengeTimeout.isFinite() && challengeTimeout.isPositive()) {
            "challengeTimeout must be finite and positive"
        }
        require(ackWindow.isFinite() && ackWindow.isPositive()) { "ackWindow must be finite and positive" }
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
    }
}

public sealed interface ChallengeOutcome {
    public data class Verified(val challenge: Frame, val token: Frame) : ChallengeOutcome
    public data class Failed(val reason: ChallengeFailureReason) : ChallengeOutcome
}

public sealed interface ChallengeFailureReason {
    public data object ChallengeTimeout : ChallengeFailureReason
    public data object ChannelBusy : ChallengeFailureReason
    public data class AckTimeout(val attempts: Int) : ChallengeFailureReason
    public data class Rejected(val status: AckStatus) : ChallengeFailureReason
    public data class AudioUnavailable(val cause: Throwable) : ChallengeFailureReason
    public data class ModemError(val cause: Throwable) : ChallengeFailureReason
}

/**
 * Validator side of the optional challenge-response flow:
 * `Responder --CHALLENGE--> Sender --TOKEN(challenge)--> Responder --ACK--> Sender`.
 *
 * Existing one-round [ResponderSession] behaviour is unchanged.
 */
public class ChallengeResponderSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    sensor: ChannelSensor,
    private val authenticator: ChallengeAuthenticator,
    private val config: ChallengeResponderConfig,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private data class TokenKey(val domainId: Int, val subjectId: Long, val nonce: Int)
    private class Decision(val token: Frame, val ack: Frame?)
    private class ByteKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is ByteKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    private class EventBuffer {
        private val lock = Any()
        private val queue = ArrayDeque<ChallengeEvent>()
        private var droppedCount = 0
        private val signal = Channel<Unit>(Channel.CONFLATED)

        fun offer(event: ChallengeEvent) {
            synchronized(lock) {
                if (event is ChallengeEvent.Dropped) {
                    if (droppedCount >= MAX_BUFFERED_DROPS) return
                    droppedCount++
                } else if (queue.size >= MAX_BUFFERED_EVENTS) {
                    val it = queue.iterator()
                    while (it.hasNext()) {
                        if (it.next() is ChallengeEvent.Dropped) {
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

        suspend fun drainTo(emit: suspend (ChallengeEvent) -> Unit) {
            while (true) {
                val closed = signal.receiveCatching().isClosed
                while (true) {
                    val next = synchronized(lock) {
                        queue.pollFirst()?.also { if (it is ChallengeEvent.Dropped) droppedCount-- }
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

    private val timing = config.sessionConfig.timing
    private val listenBeforeTalk =
        ListenBeforeTalk(sensor, config.sessionConfig, modem.capabilities.sampleRateHz, random)
    private val nonceRandom = SecureRandom()
    private val activeChallenges =
        SlidingWindowCache<ByteKey, Frame>(config.challengeTtl, config.maxActiveChallenges, clock)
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
     * Listens for challenge-bound tokens and issues a fresh [FrameType.CHALLENGE] each time
     * [challengeTriggers] emits. Only one collection at a time.
     */
    public fun listen(challengeTriggers: Flow<Unit> = emptyFlow()): Flow<ChallengeEvent> = channelFlow {
        check(listening.tryLock()) { "Already listening" }
        val buffer = EventBuffer()
        val emitter = launch { buffer.drainTo { send(it) } }
        val pendingChallenge = Channel<Unit>(Channel.CONFLATED)
        val triggerJob = launch { challengeTriggers.collect { pendingChallenge.trySend(Unit) } }
        var cancelled = false
        try {
            HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
                modem.openDecoder(DecoderConfig(config.profiles, setOf(FrameClass.STANDARD))).use { decoder ->
                    while (true) {
                        val action = select {
                            pendingChallenge.onReceive { Action.Issue }
                            link.onRawReceive { Action.RawAudio(it) }
                        }
                        when (action) {
                            Action.Issue -> {
                                currentCoroutineContext().ensureActive()
                                issueChallenge(link, decoder, buffer::offer)
                            }
                            is Action.RawAudio -> {
                                currentCoroutineContext().ensureActive()
                                val received = link.filterClean(action.chunk) ?: continue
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
                }
            }
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            triggerJob.cancel()
            pendingChallenge.close()
            buffer.close()
            if (cancelled) emitter.cancel() else emitter.join()
            listening.unlock()
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(dispatcher)

    private sealed interface Action {
        data object Issue : Action
        data class RawAudio(val chunk: io.github.aman0007.noctule.core.audio.PcmChunk) : Action
    }

    private suspend fun issueChallenge(
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        emit: (ChallengeEvent) -> Unit,
    ) {
        if (!listenBeforeTalk.awaitFreeChannel(link, attempt = 1)) {
            emit(ChallengeEvent.ChallengeFailed(null, NoctuleAudioException("Channel busy")))
            return
        }
        val nonce = ByteArray(ChallengeBody.NONCE_BYTES).also(nonceRandom::nextBytes)
        val challenge = ChallengeBody(nonce).toFrame(config.domainId)
        val key = ByteKey(nonce)
        val pcm = try {
            modem.encode(challenge.encode(), config.challengeProfile)
        } catch (e: ModemException) {
            emit(ChallengeEvent.ChallengeFailed(challenge, e))
            return
        }
        activeChallenges[key] = challenge
        try {
            link.transmit(pcm)
            emit(ChallengeEvent.Issued(challenge))
        } catch (e: NoctuleAudioException) {
            activeChallenges.remove(key)
            emit(ChallengeEvent.ChallengeFailed(challenge, e))
        }
        decoder.reset()
    }

    private suspend fun handle(
        raw: RawPayload,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        emit: (ChallengeEvent) -> Unit,
    ) {
        val decodedAt = clock.nanos()
        val token = when (val result = Frame.decode(raw.bytes)) {
            is FrameDecodeResult.Valid -> result.frame
            is FrameDecodeResult.Invalid -> return emit(ChallengeEvent.Dropped(result.error.toDropReason()))
        }
        if (token.type != FrameType.TOKEN) return emit(ChallengeEvent.Dropped(DropReason.UNSUPPORTED))
        if (token.domainId != config.domainId) return emit(ChallengeEvent.Dropped(DropReason.OTHER_DOMAIN))

        val body = TokenBody.parse(token)
        val tokenKey = TokenKey(token.domainId, body.subjectId, body.nonce)
        val known = recentVerified[tokenKey]?.takeIf { it.token == token }
            ?: recentRejected[tokenKey]?.takeIf { it.token == token }
        if (known != null) {
            emit(ChallengeEvent.DuplicateSuppressed(token))
            known.ack?.let { sendAck(it, token, raw.profile, decodedAt, link, decoder, emit) }
            return
        }

        var matchedChallenge: Frame? = null
        var status: AckStatus? = null
        for (challenge in activeChallenges.valuesSnapshot()) {
            val result = authenticator.verifyChallengeResponse(challenge, token)
            if (result is AuthResult.Authentic) {
                matchedChallenge = challenge
                status = result.status
                break
            }
        }
        if (matchedChallenge == null || status == null) {
            return emit(ChallengeEvent.Dropped(DropReason.UNAUTHENTIC))
        }
        if (status == AckStatus.VERIFIED) {
            activeChallenges.remove(ByteKey(ChallengeBody.parse(matchedChallenge).nonce))
        }
        emit(
            if (status == AckStatus.VERIFIED) ChallengeEvent.Accepted(matchedChallenge, token)
            else ChallengeEvent.Rejected(matchedChallenge, token, status),
        )
        val ack = if (config.acknowledge) authenticator.createAck(token, status) else null
        val target = if (status == AckStatus.VERIFIED) recentVerified else recentRejected
        target[tokenKey] = Decision(token, ack)
        ack?.let { sendAck(it, token, raw.profile, decodedAt, link, decoder, emit) }
    }

    private suspend fun sendAck(
        ack: Frame,
        token: Frame,
        profile: ModemProfile,
        decodedAt: Long,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        emit: (ChallengeEvent) -> Unit,
    ) {
        val pcm = try {
            modem.encode(ack.encode(), profile)
        } catch (e: ModemException) {
            emit(ChallengeEvent.AckFailed(token, e))
            return
        }
        val elapsedNanos = (clock.nanos() - decodedAt).coerceAtLeast(0L)
        delay(timing.ackTurnaround - elapsedNanos.nanoseconds)
        try {
            link.transmit(pcm)
        } catch (e: NoctuleAudioException) {
            emit(ChallengeEvent.AckFailed(token, e))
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

/**
 * Sender side of the optional challenge-response flow: waits for a [FrameType.CHALLENGE] from the
 * validator, answers with a challenge-bound [FrameType.TOKEN], and awaits the signed [FrameType.ACK].
 */
public class ChallengeSenderSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    sensor: ChannelSensor,
    private val authenticator: FrameAuthenticator,
    private val responder: ChallengeResponder,
    private val config: ChallengeSenderConfig,
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val timing = config.sessionConfig.timing
    private val listenBeforeTalk =
        ListenBeforeTalk(sensor, config.sessionConfig, modem.capabilities.sampleRateHz, random)
    private val responding = Mutex()

    /**
     * Waits for a valid challenge in [config.domainId], answers it, and suspends until verified,
     * rejected, or timed out. Audio and modem errors are returned, not thrown.
     */
    public suspend fun respond(profile: ModemProfile = ModemProfile.DEFAULT): ChallengeOutcome {
        require(profile in modem.capabilities.profiles) { "Modem does not support $profile" }
        val minimumAckWindow = timing.ackTurnaround + modem.capabilities.airtime(FrameClass.SHORT, profile)
        require(config.ackWindow > minimumAckWindow) { "ACK window must exceed $minimumAckWindow for $profile" }
        check(responding.tryLock()) { "Already responding to a challenge" }
        try {
            return withContext(dispatcher) { run(profile) }
        } finally {
            responding.unlock()
        }
    }

    private suspend fun run(profile: ModemProfile): ChallengeOutcome = try {
        HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
            modem.openDecoder(DecoderConfig(setOf(profile), setOf(FrameClass.SHORT))).use { decoder ->
                val received = withTimeoutOrNull(config.challengeTimeout) { awaitChallenge(link, decoder) }
                    ?: return@use ChallengeOutcome.Failed(ChallengeFailureReason.ChallengeTimeout)
                val (challenge, receivedAt) = received
                val token = responder.signChallengeResponse(challenge)
                val pcm = modem.encode(token.encode(), profile)

                val elapsedNanos = (clock.nanos() - receivedAt).coerceAtLeast(0L)
                delay(timing.ackTurnaround - elapsedNanos.nanoseconds)
                link.transmit(pcm)
                decoder.reset()

                val firstAck = withTimeoutOrNull(config.ackWindow) { awaitAck(link, decoder, token) }
                if (firstAck != null) return@use firstAck.toOutcome(challenge, token)

                for (attempt in 2..config.maxAttempts) {
                    if (!listenBeforeTalk.awaitFreeChannel(link, attempt)) {
                        return@use ChallengeOutcome.Failed(ChallengeFailureReason.AckTimeout(attempt - 1))
                    }
                    link.transmit(pcm)
                    decoder.reset()
                    val ack = withTimeoutOrNull(config.ackWindow) { awaitAck(link, decoder, token) }
                    if (ack != null) return@use ack.toOutcome(challenge, token)
                }
                ChallengeOutcome.Failed(ChallengeFailureReason.AckTimeout(config.maxAttempts))
            }
        }
    } catch (e: NoctuleAudioException) {
        ChallengeOutcome.Failed(ChallengeFailureReason.AudioUnavailable(e))
    } catch (e: ModemException) {
        ChallengeOutcome.Failed(ChallengeFailureReason.ModemError(e))
    }

    private suspend fun awaitChallenge(link: HalfDuplexLink, decoder: AcousticModem.Decoder): Pair<Frame, Long> {
        while (true) {
            val received = link.receiveTracked()
            if (received.discontinuous) decoder.reset()
            for (raw in decoder.decode(received.chunk.samples, received.chunk.length)) {
                val frame = (Frame.decode(raw.bytes) as? FrameDecodeResult.Valid)?.frame ?: continue
                if (frame.type == FrameType.CHALLENGE && frame.domainId == config.domainId) {
                    return frame to clock.nanos()
                }
            }
        }
    }

    private suspend fun awaitAck(link: HalfDuplexLink, decoder: AcousticModem.Decoder, token: Frame): AckStatus {
        while (true) {
            val received = link.receiveTracked()
            if (received.discontinuous) decoder.reset()
            for (raw in decoder.decode(received.chunk.samples, received.chunk.length)) {
                val ack = (Frame.decode(raw.bytes) as? FrameDecodeResult.Valid)?.frame ?: continue
                if (ack.type != FrameType.ACK || ack.domainId != token.domainId) continue
                authenticator.verifyAck(token, ack)?.let { return it }
            }
        }
    }

    private fun AckStatus.toOutcome(challenge: Frame, token: Frame): ChallengeOutcome =
        if (this == AckStatus.VERIFIED) ChallengeOutcome.Verified(challenge, token)
        else ChallengeOutcome.Failed(ChallengeFailureReason.Rejected(this))
}
