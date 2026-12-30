package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.ListenBeforeTalk
import io.github.aman0007.noctule.core.internal.SlidingWindowCache
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TextBody
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** How a text message went. */
public sealed interface SendResult {
    /** A phone heard the message and replied. */
    public data object Delivered : SendResult

    /** Played without asking for a reply. Says nothing about whether anyone heard it. */
    public data object Sent : SendResult

    /** Nobody replied. Someone may still have heard the message. */
    public data object NoReply : SendResult

    /** Other sounds kept the channel busy, so nothing was played. */
    public data object ChannelBusy : SendResult

    /** The microphone, the speaker or the modem failed. */
    public data class Failed(val cause: Throwable) : SendResult
}

public data class MessageConfig(
    /** Phones hear only messages on their own channel. Not a secret: any app can pick the same one. */
    val channel: Int = 0,
    /** Must be the same on both phones. */
    val profile: ModemProfile = ModemProfile.DEFAULT,
    /** How long to wait for a reply after each attempt. */
    val replyWindow: Duration = 3.seconds,
    /** How long to keep repeating a message that gets no reply. The first attempt is always finished. */
    val tryFor: Duration = 20.seconds,
    /** A message repeated within this time of its last copy is answered, but not delivered again. */
    val duplicateWindow: Duration = 60.seconds,
    val session: SessionConfig = SessionConfig(),
) {
    init {
        require(channel in 0..0xFFFF) { "channel must fit in 16 bits: $channel" }
        require(replyWindow.isFinite() && replyWindow.isPositive()) { "replyWindow must be finite and positive" }
        require(tryFor.isFinite() && tryFor.isPositive()) { "tryFor must be finite and positive" }
        require(duplicateWindow.isFinite() && duplicateWindow.isPositive()) {
            "duplicateWindow must be finite and positive"
        }
    }
}

/**
 * Sends and receives short plain texts. Both can be used at the same time: listening pauses while a
 * message goes out, so a phone never hears itself, and resumes afterwards.
 *
 * Texts are not encrypted or signed. Use tokens for anything that must be trusted.
 */
public class MessageSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    sensor: ChannelSensor,
    private val config: MessageConfig = MessageConfig(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val timing = config.session.timing
    private val listenBeforeTalk =
        ListenBeforeTalk(sensor, config.session, modem.capabilities.sampleRateHz, random)
    private val answered = SlidingWindowCache<Frame, Unit>(config.duplicateWindow, MAX_REMEMBERED, clock)
    private val listening = Mutex()

    /** Held for a whole send, and by the listener while it replies, so neither cuts the other off. */
    private val speaking = Mutex()

    /** The microphone can be open only once. */
    private val microphone = Mutex()
    private val sending = MutableStateFlow(false)

    init {
        require(config.profile in modem.capabilities.profiles) { "Modem does not support ${config.profile}" }
        val minimum = timing.ackTurnaround + modem.capabilities.airtime(FrameClass.SHORT, config.profile)
        require(config.replyWindow > minimum) { "replyWindow must exceed $minimum for ${config.profile}" }
    }

    /**
     * Plays [text], repeating it until another phone replies or [tryFor] is over. Calls made while another send is running
     * wait their turn. Audio and modem failures are returned, not thrown.
     *
     * @param waitForReply false when many phones listen: they stay silent, and the result is
     *   [SendResult.Sent]
     * @param tryFor for example longer in a crowd. A send always gets one full attempt, so a very short
     *   time means that nothing is repeated.
     * @throws IllegalArgumentException if [text] is empty or over [TextBody.MAX_TEXT_BYTES] bytes
     */
    public suspend fun send(
        text: String,
        waitForReply: Boolean = true,
        tryFor: Duration = config.tryFor,
    ): SendResult {
        require(tryFor.isFinite() && tryFor.isPositive()) { "tryFor must be finite and positive" }
        val frame = TextBody(text, random.nextInt(0x10000), waitForReply).toFrame(config.channel)
        return speaking.withLock {
            sending.value = true
            try {
                microphone.withLock { withContext(dispatcher) { transmit(frame, waitForReply, tryFor) } }
            } finally {
                sending.value = false
            }
        }
    }

    /**
     * Texts heard on this channel, each delivered once, until cancelled. Replies by itself to senders
     * that ask for it. Fails with [NoctuleAudioException] if the microphone is lost. Only one collection
     * at a time.
     */
    public fun messages(): Flow<String> = channelFlow {
        check(listening.tryLock()) { "Already listening" }
        try {
            sending.collectLatest { busy ->
                if (!busy) microphone.withLock { hear { trySend(it) } }
            }
        } finally {
            listening.unlock()
        }
        // Unlimited, so that a slow collector neither loses a message nor delays a reply.
    }.buffer(Channel.UNLIMITED).flowOn(dispatcher)

    private suspend fun transmit(frame: Frame, waitForReply: Boolean, tryFor: Duration): SendResult = try {
        val startedAt = clock.nanos()
        val pcm = modem.encode(frame.encode(), config.profile)
        HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
            if (!waitForReply) {
                if (!awaitFreeChannel(link, attempt = 1, startedAt, lastStart = tryFor)) return@use SendResult.ChannelBusy
                link.transmit(pcm)
                return@use SendResult.Sent
            }
            val expected = TextBody.ackFor(frame)
            // A repeat only starts if it and its reply can finish in time.
            val lastStart = tryFor - config.replyWindow -
                modem.capabilities.airtime(frame.type.frameClass, config.profile)
            openDecoder(FrameClass.SHORT).use { decoder ->
                var attempt = 0
                while (awaitFreeChannel(link, attempt + 1, startedAt, lastStart)) {
                    attempt++
                    link.transmit(pcm)
                    decoder.reset()
                    val heard = withTimeoutOrNull(config.replyWindow) {
                        while (expected !in nextFrames(link, decoder)) Unit
                        true
                    }
                    if (heard == true) return@use SendResult.Delivered
                }
                if (attempt == 0) SendResult.ChannelBusy else SendResult.NoReply
            }
        }
    } catch (e: NoctuleAudioException) {
        SendResult.Failed(e)
    } catch (e: ModemException) {
        SendResult.Failed(e)
    }

    /** False once [lastStart] after [startedAt] has passed. The first wait may run over it. */
    private suspend fun awaitFreeChannel(
        link: HalfDuplexLink,
        attempt: Int,
        startedAt: Long,
        lastStart: Duration,
    ): Boolean {
        fun remaining() = lastStart - (clock.nanos() - startedAt).nanoseconds
        if (attempt == 1 && listenBeforeTalk.awaitFreeChannel(link, attempt)) return true
        while (remaining().isPositive()) {
            if (withTimeoutOrNull(remaining()) { listenBeforeTalk.awaitFreeChannel(link, attempt) } == true) return true
        }
        return false
    }

    private suspend fun hear(deliver: (String) -> Unit): Unit =
        HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
            openDecoder(FrameClass.STANDARD, FrameClass.LONG).use { decoder ->
                while (true) {
                    val frames = nextFrames(link, decoder)
                    val decodedAt = clock.nanos()
                    for (frame in frames) handle(frame, link, decoder, decodedAt, deliver)
                }
            }
        }

    private suspend fun handle(
        frame: Frame,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        decodedAt: Long,
        deliver: (String) -> Unit,
    ) {
        if (frame.type != FrameType.TEXT && frame.type != FrameType.TEXT_LONG) return
        if (frame.domainId != config.channel) return
        val body = TextBody.parse(frame) ?: return
        // Taken before delivery: the app may send at once on receiving, and must not cut the reply off.
        // If a send of our own is already waiting it goes first, and the other phone will try again.
        val mayReply = body.wantsReply && speaking.tryLock()
        try {
            val isNew = answered[frame] == null
            answered[frame] = Unit
            if (isNew) deliver(body.text)
            if (mayReply) reply(frame, isNew, link, decoder, decodedAt)
        } finally {
            if (mayReply) speaking.unlock()
        }
    }

    private suspend fun reply(
        frame: Frame,
        isFirst: Boolean,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        decodedAt: Long,
    ) {
        val pcm = modem.encode(TextBody.ackFor(frame).encode(), config.profile)
        val elapsed = (clock.nanos() - decodedAt).coerceAtLeast(0L).nanoseconds
        // Two listeners whose replies drowned each other out would do so again in the same way on every
        // repeat, so repeats are shifted at random. Stays inside the idle guard, which keeps senders quiet.
        val shift = if (isFirst) Duration.ZERO else (timing.idleGuard - timing.ackTurnaround) * random.nextDouble(0.8)
        delay(timing.ackTurnaround + shift - elapsed)
        try {
            link.transmit(pcm)
        } catch (_: NoctuleAudioException) {
            // The message arrived. Only the sender misses out, and it reports NoReply.
        }
        decoder.reset()
    }

    private fun openDecoder(vararg sizes: FrameClass) =
        modem.openDecoder(DecoderConfig(setOf(config.profile), sizes.toSet()))

    private suspend fun nextFrames(link: HalfDuplexLink, decoder: AcousticModem.Decoder): List<Frame> {
        val received = link.receiveTracked()
        if (received.discontinuous) decoder.reset()
        return decoder.decode(received.chunk.samples, received.chunk.length)
            .mapNotNull { (Frame.decode(it.bytes) as? FrameDecodeResult.Valid)?.frame }
            .distinct()
    }

    private companion object {
        const val MAX_REMEMBERED = 256
    }
}
