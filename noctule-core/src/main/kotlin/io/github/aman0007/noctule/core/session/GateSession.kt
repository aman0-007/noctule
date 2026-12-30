package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.HeardFrame
import io.github.aman0007.noctule.core.internal.ListenBeforeTalk
import io.github.aman0007.noctule.core.internal.TokenDesk
import io.github.aman0007.noctule.core.internal.nextFrames
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.CallBody
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.HelloBody
import io.github.aman0007.noctule.core.wire.TokenBody
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

public sealed interface RollCallEvent {
    public val subjectId: Long

    /** The gate is calling this phone. [round] starts at 1. */
    public data class Calling(override val subjectId: Long, val round: Int) : RollCallEvent

    /** The phone answered with an authentic token. Present unless [status] says otherwise. */
    public data class Answered(override val subjectId: Long, val status: AckStatus) : RollCallEvent

    /** No answer in any round. */
    public data class Missing(override val subjectId: Long) : RollCallEvent
}

/**
 * A gate or a teacher's phone that calls phones one at a time, so that a crowd does not talk over
 * itself. The phones wait in a [CallSession]. Tokens and ACKs are the same as in [ResponderSession].
 *
 * @param config its first profile is used for calls, and the last round tries the slower one
 */
public class GateSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    private val sensor: ChannelSensor,
    authenticator: FrameAuthenticator,
    private val config: ResponderConfig,
    private val sessionConfig: SessionConfig = SessionConfig(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val timing = sessionConfig.timing
    private val profile = config.profiles.first()
    private val desk = TokenDesk(modem, authenticator, config, timing, clock)
    private val listenBeforeTalk =
        ListenBeforeTalk(sensor, sessionConfig, modem.capabilities.sampleRateHz, random)
    private val calling = Mutex()

    init {
        require(config.acknowledge) { "Called phones wait for an ACK, so acknowledge must be true" }
        require(modem.capabilities.profiles.containsAll(config.profiles)) {
            "Modem does not support all of ${config.profiles}"
        }
    }

    /**
     * Calls every one of [subjectIds] and ends with one [RollCallEvent.Answered] or
     * [RollCallEvent.Missing] for each. Those who do not answer are called again, up to [rounds] times.
     * Takes about 3.5 seconds for a phone that answers. Fails with [NoctuleAudioException] if the
     * microphone or the speaker is lost.
     */
    public fun rollCall(subjectIds: Collection<Long>, rounds: Int = 3): Flow<RollCallEvent> {
        require(rounds >= 1) { "rounds must be at least 1" }
        return session<RollCallEvent> { emit ->
            val waiting = subjectIds.toMutableSet()
            for (round in 1..rounds) {
                val roundProfile = if (round > 1 && round == rounds) config.profiles.last() else profile
                for (id in waiting.toList()) {
                    if (id !in waiting) continue // Answered while someone else was called.
                    emit(RollCallEvent.Calling(id, round))
                    awaitFreeChannel()
                    call(id, roundProfile) { event ->
                        val (token, status) = event.decision() ?: return@call
                        val answered = TokenBody.parse(token).subjectId
                        if (waiting.remove(answered)) emit(RollCallEvent.Answered(answered, status))
                    }
                }
            }
            waiting.forEach { emit(RollCallEvent.Missing(it)) }
        }
    }

    /**
     * Admits a crowd until cancelled, without knowing who is in it: asks who is waiting, then calls each
     * phone that says hello. Also accepts tokens from phones that send without being called.
     */
    public fun admit(): Flow<ResponderEvent> = session { emit ->
        var turns = FEWEST_TURNS
        while (true) {
            awaitFreeChannel()
            val crowd = askWhoIsWaiting(turns, emit)
            for (id in crowd.names) call(id, profile, emit)
            turns = crowd.stillWaiting.coerceIn(FEWEST_TURNS, CallBody.MAX_TURNS)
        }
    }

    private inner class Desk(private val link: HalfDuplexLink, private val decoder: AcousticModem.Decoder) {
        /** Waits for a gap between other phones' sounds. In constant noise, calling anyway is the best option. */
        suspend fun awaitFreeChannel() {
            listenBeforeTalk.awaitFreeChannel(link, attempt = 1)
        }

        /** Calls one phone and handles its token, if one comes in time. */
        suspend fun call(id: Long, profile: ModemProfile, emit: (ResponderEvent) -> Unit) {
            play(CallBody(id).toFrame(config.domainId), profile)
            val airtime = modem.capabilities.airtime(FrameClass.STANDARD, profile)
            var answered = false
            hear(timing.ackTurnaround + airtime + ANSWER_SLACK, until = { answered }) { heard ->
                desk.handle(heard, link, decoder) { event ->
                    answered = answered || event.token()?.let { TokenBody.parse(it).subjectId } == id
                    emit(event)
                }
            }
        }

        suspend fun askWhoIsWaiting(turns: Int, emit: (ResponderEvent) -> Unit): Crowd {
            play(CallBody(0, turns).toFrame(config.domainId), profile)
            val names = LinkedHashSet<Long>()
            var busy = 0
            var chunks = 0
            val window = timing.ackTurnaround + turnLength(modem, profile) * turns + ANSWER_SLACK
            hear(window, onChunk = { chunks++; if (sensor.process(it.samples, it.length).busy) busy++ }) { heard ->
                if (heard.frame.type == FrameType.HELLO && heard.frame.domainId == config.domainId) {
                    names += HelloBody.parse(heard.frame).subjectId
                } else {
                    desk.handle(heard, link, decoder, emit)
                }
            }
            return Crowd(names, estimate(turns, busy.toDouble() / maxOf(1, chunks)) - names.size)
        }

        private suspend fun play(frame: Frame, profile: ModemProfile) {
            link.transmit(modem.encode(frame.encode(), profile))
            decoder.reset()
        }

        private suspend fun hear(
            window: Duration,
            until: () -> Boolean = { false },
            onChunk: (PcmChunk) -> Unit = {},
            handle: suspend (HeardFrame) -> Unit,
        ) {
            val startedAt = clock.nanos()
            while (!until()) {
                val left = window - (clock.nanos() - startedAt).nanoseconds
                if (!left.isPositive()) return
                // Only waiting is limited: an ACK that has begun is always finished.
                withTimeoutOrNull(left) { nextFrames(link, decoder, onChunk) }?.forEach { handle(it) }
            }
        }
    }

    private class Crowd(val names: Set<Long>, val stillWaiting: Int)

    private fun <T> session(block: suspend Desk.(emit: (T) -> Unit) -> Unit): Flow<T> = channelFlow {
        check(calling.tryLock()) { "Already calling" }
        try {
            HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
                val listenFor = DecoderConfig(config.profiles, setOf(FrameClass.SHORT, FrameClass.STANDARD))
                modem.openDecoder(listenFor).use { decoder -> Desk(link, decoder).block { trySend(it) } }
            }
        } finally {
            calling.unlock()
        }
        // Unlimited, so that a slow collector neither loses an admission nor delays an ACK.
    }.buffer(Channel.UNLIMITED).flowOn(dispatcher)

    private fun ResponderEvent.token(): Frame? = when (this) {
        is ResponderEvent.Accepted -> token
        is ResponderEvent.Rejected -> token
        is ResponderEvent.DuplicateSuppressed -> token
        is ResponderEvent.AckFailed, is ResponderEvent.Dropped -> null
    }

    private fun ResponderEvent.decision(): Pair<Frame, AckStatus>? = when (this) {
        is ResponderEvent.Accepted -> token to AckStatus.VERIFIED
        is ResponderEvent.Rejected -> token to status
        else -> null
    }

    internal companion object {
        private const val FEWEST_TURNS = 4

        /** Covers slow speakers and microphones, and a phone that starts its answer late. */
        private val ANSWER_SLACK = 500.milliseconds
        private val TURN_GAP = 150.milliseconds

        fun turnLength(modem: AcousticModem, profile: ModemProfile): Duration =
            modem.capabilities.airtime(FrameClass.SHORT, profile) + TURN_GAP

        /**
         * How many phones spoke, from the share of time that was not silent. Turns picked at random by n
         * phones leave a share of e^(-n/turns) empty.
         */
        fun estimate(turns: Int, busyShare: Double): Int =
            ceil(-ln(1 - busyShare.coerceIn(0.0, 0.9)) * turns).toInt()
    }
}
