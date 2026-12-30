package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.HeardFrame
import io.github.aman0007.noctule.core.internal.Repeater
import io.github.aman0007.noctule.core.internal.SlidingWindowCache
import io.github.aman0007.noctule.core.internal.nextFrames
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TextBody
import io.github.aman0007.noctule.core.wire.TextPart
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
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

    /** Other sounds kept the channel busy, so the text, or the rest of a long one, was not played. */
    public data object ChannelBusy : SendResult

    /** The microphone, the speaker or the modem failed. */
    public data class Failed(val cause: Throwable) : SendResult
}

/** How a text is getting on, for example to show "Trying again (2)". */
public data class SendProgress(
    val step: SendStep,
    /** 1 for the first try, 2 for the first repeat, and so on. Starts again for each part. */
    val attempt: Int,
    /** From 1 to [parts]. Texts over [TextBody.MAX_TEXT_BYTES] bytes are sent in parts. */
    val part: Int = 1,
    val parts: Int = 1,
)

/**
 * A text and the exact frames that will carry it, from [MessageSession.prepare]. Sending the same one
 * again is a repeat: a phone that already heard it answers, but does not deliver it twice.
 */
public class OutgoingText internal constructor(
    public val text: String,
    public val waitForReply: Boolean,
    /** One, or several for a text over [TextBody.MAX_TEXT_BYTES] bytes. */
    public val frames: List<Frame>,
)

/** What a listener hears, for apps that show more than the text. */
public sealed interface TextEvent {
    /** A new piece of a long text that is not complete yet. [part] runs from 1 to [parts]. */
    public data class PartHeard(val frame: Frame, val part: Int, val parts: Int) : TextEvent

    /** A new text, whole, with the frames that carried it. */
    public data class TextHeard(val text: String, val frames: List<Frame>) : TextEvent

    /** A frame that was already heard. The sender may have missed the reply. */
    public data class Repeated(val frame: Frame) : TextEvent
}

public data class MessageConfig(
    /** Phones hear only messages on their own channel. Not a secret: any app can pick the same one. */
    val channel: Int = 0,
    /** Must be the same on both phones. Listeners also hear its [ModemProfile.slower] fallback. */
    val profile: ModemProfile = ModemProfile.DEFAULT,
    /** How long to wait for a reply after each attempt. */
    val replyWindow: Duration = 3.seconds,
    /**
     * How long to keep repeating a message that gets no reply. The first attempt is always finished.
     * Each part of a long message gets this time.
     */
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
    private val repeater = Repeater(modem, sensor, config.session, clock, random)
    private val answered = SlidingWindowCache<Frame, Unit>(config.duplicateWindow, MAX_REMEMBERED, clock)
    private val partial = SlidingWindowCache<Pair<Int, Int>, Array<TextPart?>>(config.duplicateWindow, MAX_PARTIAL, clock)
    private val listening = Mutex()

    /** Held for a whole send, and by the listener while it replies, so neither cuts the other off. */
    private val speaking = Mutex()

    /** The microphone can be open only once. */
    private val microphone = Mutex()
    private val sending = MutableStateFlow(false)
    private val listenFor = DecoderConfig(
        config.profile.withSlower intersect modem.capabilities.profiles,
        setOf(FrameClass.STANDARD, FrameClass.LONG),
    )

    init {
        repeater.requireUsable(config.profile, config.replyWindow)
    }

    /**
     * Plays [text], repeating it until another phone replies or [tryFor] is over. Long texts go out in
     * parts, one after the other. Calls made while another send is running wait their turn. Audio and
     * modem failures are returned, not thrown.
     *
     * @param waitForReply false when many phones listen: they stay silent, and the result is
     *   [SendResult.Sent]
     * @param tryFor for example longer in a crowd. A send always gets one full attempt, so a very short
     *   time means that nothing is repeated.
     * @param onProgress called on the session's dispatcher as each step begins
     * @throws IllegalArgumentException if [text] is empty or over [MAX_TEXT_BYTES] bytes
     */
    public suspend fun send(
        text: String,
        waitForReply: Boolean = true,
        tryFor: Duration = config.tryFor,
        onProgress: (SendProgress) -> Unit = {},
    ): SendResult = send(prepare(text, waitForReply), tryFor, onProgress)

    /** Works out the frames for [text] without sending them. The parameters are those of [send]. */
    public fun prepare(text: String, waitForReply: Boolean = true): OutgoingText =
        OutgoingText(text, waitForReply, toFrames(text, waitForReply))

    /** Sends a [prepare]d text. */
    public suspend fun send(
        message: OutgoingText,
        tryFor: Duration = config.tryFor,
        onProgress: (SendProgress) -> Unit = {},
    ): SendResult {
        require(tryFor.isFinite() && tryFor.isPositive()) { "tryFor must be finite and positive" }
        return speaking.withLock {
            sending.value = true
            try {
                microphone.withLock { withContext(dispatcher) { transmit(message, tryFor, onProgress) } }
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
    public fun messages(): Flow<String> = events().mapNotNull { (it as? TextEvent.TextHeard)?.text }

    /** Like [messages], but also tells about pieces and repeats. Use one or the other. */
    public fun events(): Flow<TextEvent> = channelFlow {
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

    private fun toFrames(text: String, waitForReply: Boolean): List<Frame> {
        val nonce = random.nextInt(0x10000)
        if (text.isNotEmpty() && text.encodeToByteArray().size <= TextBody.MAX_TEXT_BYTES) {
            return listOf(TextBody(text, nonce, waitForReply).toFrame(config.channel))
        }
        return TextPart.split(text, nonce, waitForReply).map { it.toFrame(config.channel) }
    }

    private suspend fun transmit(
        message: OutgoingText,
        tryFor: Duration,
        onProgress: (SendProgress) -> Unit,
    ): SendResult = try {
        HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
            for ((index, frame) in message.frames.withIndex()) {
                val report = { step: SendStep, attempt: Int ->
                    onProgress(SendProgress(step, attempt, index + 1, message.frames.size))
                }
                if (message.waitForReply) {
                    val attempts = attemptsWithoutReply(link, frame, tryFor, report) ?: continue
                    return@use if (attempts == 0) SendResult.ChannelBusy else SendResult.NoReply
                } else if (!repeater.playOnce(link, frame, config.profile, report = report)) {
                    return@use SendResult.ChannelBusy
                }
            }
            if (message.waitForReply) SendResult.Delivered else SendResult.Sent
        }
    } catch (e: NoctuleAudioException) {
        SendResult.Failed(e)
    } catch (e: ModemException) {
        SendResult.Failed(e)
    }

    /** Null once somebody has replied. Otherwise the number of attempts that nobody replied to. */
    private suspend fun attemptsWithoutReply(
        link: HalfDuplexLink,
        frame: Frame,
        tryFor: Duration,
        report: (SendStep, Int) -> Unit,
    ): Int? {
        val expected = TextBody.ackFor(frame)
        val plan = Repeater.Plan(config.profile, config.replyWindow, tryFor)
        val outcome = repeater.untilAnswered(link, frame, plan, report) { reply -> reply.takeIf { it == expected } }
        return (outcome as? Repeater.Outcome.Unanswered)?.attempts
    }

    private suspend fun hear(deliver: (TextEvent) -> Unit): Unit =
        HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
            modem.openDecoder(listenFor).use { decoder ->
                while (true) {
                    val frames = nextFrames(link, decoder)
                    val decodedAt = clock.nanos()
                    for (heard in frames) handle(heard, link, decoder, decodedAt, deliver)
                }
            }
        }

    private suspend fun handle(
        heard: HeardFrame,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        decodedAt: Long,
        deliver: (TextEvent) -> Unit,
    ) {
        val frame = heard.frame
        if (frame.domainId != config.channel) return
        val whole = if (frame.type == FrameType.TEXT || frame.type == FrameType.TEXT_LONG) TextBody.parse(frame) else null
        val part = if (frame.type == FrameType.TEXT_PART) TextPart.parse(frame) else null
        val wantsReply = whole?.wantsReply ?: part?.wantsReply ?: return
        // Taken before delivery: the app may send at once on receiving, and must not cut the reply off.
        // If a send of our own is already waiting it goes first, and the other phone will try again.
        val mayReply = wantsReply && speaking.tryLock()
        try {
            val isNew = answered[frame] == null
            answered[frame] = Unit
            deliver(
                when {
                    !isNew -> TextEvent.Repeated(frame)
                    whole != null -> TextEvent.TextHeard(whole.text, listOf(frame))
                    else -> join(checkNotNull(part)) ?: TextEvent.PartHeard(frame, part.index + 1, part.count)
                },
            )
            if (mayReply) reply(heard, isNew, link, decoder, decodedAt)
        } finally {
            if (mayReply) speaking.unlock()
        }
    }

    /** Keeps [part], and returns the whole text once no part is missing. */
    private fun join(part: TextPart): TextEvent.TextHeard? {
        val key = part.nonce to part.count
        val parts = partial[key] ?: arrayOfNulls(part.count)
        parts[part.index] = part
        val complete = parts.filterNotNull()
        if (complete.size < part.count) {
            partial[key] = parts
            return null
        }
        partial.remove(key)
        val text = TextPart.join(complete) ?: return null
        return TextEvent.TextHeard(text, complete.map { it.toFrame(config.channel) })
    }

    private suspend fun reply(
        heard: HeardFrame,
        isFirst: Boolean,
        link: HalfDuplexLink,
        decoder: AcousticModem.Decoder,
        decodedAt: Long,
    ) {
        val pcm = modem.encode(TextBody.ackFor(heard.frame).encode(), heard.profile)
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

    public companion object {
        /** The longest text [send] accepts, in bytes of UTF-8. */
        public const val MAX_TEXT_BYTES: Int = TextPart.MAX_TEXT_BYTES
        private const val MAX_REMEMBERED = 256
        private const val MAX_PARTIAL = 16
    }
}
