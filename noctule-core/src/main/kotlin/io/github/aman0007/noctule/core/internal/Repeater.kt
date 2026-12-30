package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.SendStep
import io.github.aman0007.noctule.core.session.SessionConfig
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Plays a frame until somebody answers it or time is up. Shared by texts and tokens.
 *
 * Each repeat is louder than the last, up to full volume. From the third attempt on, every other one
 * uses the next slower profile, which copes better with echo. The others keep the normal speed, for
 * listeners that know only that one.
 */
internal class Repeater(
    private val modem: AcousticModem,
    sensor: ChannelSensor,
    private val config: SessionConfig,
    private val clock: MonotonicClock,
    random: Random,
) {
    class Plan(
        val profile: ModemProfile,
        /** How long to listen for an answer after each attempt at [profile]. */
        val replyWindow: Duration,
        /** A repeat starts only if it and its answer fit in this time. The first attempt always finishes. */
        val tryFor: Duration,
        val maxAttempts: Int = Int.MAX_VALUE,
    )

    sealed interface Outcome<out T> {
        class Answered<T>(val answer: T) : Outcome<T>

        /** [attempts] is 0 if the channel never became free. */
        class Unanswered(val attempts: Int) : Outcome<Nothing>
    }

    private val timing = config.timing
    private val listenBeforeTalk =
        ListenBeforeTalk(sensor, config, modem.capabilities.sampleRateHz, random)

    /** What worked last. Kept for a minute, so that a chat does not start too quietly every time. */
    private var known: KnownVolume? = null

    private class KnownVolume(val volume: Float, val at: Long)

    /** @throws IllegalArgumentException if no answer could arrive within [replyWindow] */
    fun requireUsable(profile: ModemProfile, replyWindow: Duration) {
        require(profile in modem.capabilities.profiles) { "Modem does not support $profile" }
        val minimum = timing.ackTurnaround + replyAirtime(profile)
        require(replyWindow > minimum) { "The reply window must exceed $minimum for $profile" }
    }

    /** Plays [frame] once at full volume, without asking for an answer. False if the channel stayed busy. */
    suspend fun playOnce(
        link: HalfDuplexLink,
        frame: Frame,
        profile: ModemProfile,
        beforePlay: () -> Unit = {},
        report: (SendStep, Int) -> Unit,
    ): Boolean {
        val pcm = modem.encode(frame.encode(), profile)
        report(SendStep.WAITING, 1)
        if (!listenBeforeTalk.awaitFreeChannel(link, attempt = 1)) return false
        beforePlay()
        report(SendStep.PLAYING, 1)
        link.transmit(pcm)
        return true
    }

    /** [read] returns the answer if the given frame is one, and null if it is meant for someone else. */
    suspend fun <T : Any> untilAnswered(
        link: HalfDuplexLink,
        frame: Frame,
        plan: Plan,
        report: (SendStep, Int) -> Unit,
        read: (Frame) -> T?,
    ): Outcome<T> {
        val startedAt = clock.nanos()
        val startVolume = startVolume()
        val slower = plan.profile.slower
            ?.takeIf { config.slowDown && it in modem.capabilities.profiles }
        val bursts = HashMap<ModemProfile, FloatArray>()
        fun burst(profile: ModemProfile) = bursts.getOrPut(profile) { modem.encode(frame.encode(), profile) }
        fun replyWindow(profile: ModemProfile) =
            plan.replyWindow + replyAirtime(profile) - replyAirtime(plan.profile)
        fun timeToStart(profile: ModemProfile) = plan.tryFor - (clock.nanos() - startedAt).nanoseconds -
            replyWindow(profile) - modem.capabilities.airtime(frame.type.frameClass, profile)

        burst(plan.profile) // Fail before opening a decoder if the frame cannot be encoded.
        val decoderConfig = DecoderConfig(setOfNotNull(plan.profile, slower), setOf(FrameClass.SHORT))
        modem.openDecoder(decoderConfig).use { decoder ->
            for (attempt in 1..plan.maxAttempts) {
                val profile = slower
                    ?.takeIf { attempt >= 3 && attempt % 2 == 1 && timeToStart(it) > listenBeforeTalk.longestBackoff }
                    ?: plan.profile
                if (attempt > 1 && !timeToStart(profile).isPositive()) return Outcome.Unanswered(attempt - 1)
                report(SendStep.WAITING, attempt)
                if (!awaitFreeChannel(link, attempt) { timeToStart(profile) }) return Outcome.Unanswered(attempt - 1)
                report(SendStep.PLAYING, attempt)
                val volume = louder(startVolume, attempt)
                link.transmit(burst(profile), volume)
                report(SendStep.LISTENING, attempt)
                decoder.reset()
                withTimeoutOrNull(replyWindow(profile)) {
                    var answer: T? = null
                    while (answer == null) answer = nextFrames(link, decoder).firstNotNullOfOrNull { read(it.frame) }
                    answer
                }?.let {
                    known = KnownVolume(volume, clock.nanos())
                    return Outcome.Answered(it)
                }
            }
        }
        return Outcome.Unanswered(plan.maxAttempts)
    }

    /** Waits until [timeLeft] runs out. The first wait may run over it. */
    private suspend fun awaitFreeChannel(link: HalfDuplexLink, attempt: Int, timeLeft: () -> Duration): Boolean {
        if (attempt == 1 && listenBeforeTalk.awaitFreeChannel(link, attempt)) return true
        while (true) {
            val left = timeLeft()
            if (!left.isPositive()) return false
            if (withTimeoutOrNull(left) { listenBeforeTalk.awaitFreeChannel(link, attempt) } == true) return true
        }
    }

    private fun startVolume() =
        known?.takeIf { clock.nanos() - it.at < REMEMBER_VOLUME_NANOS }?.volume ?: config.startVolume

    /** Four decibels more on each attempt. */
    private fun louder(start: Float, attempt: Int) = (start * VOLUME_STEP.pow(attempt - 1)).coerceAtMost(1f)

    private fun replyAirtime(profile: ModemProfile) = modem.capabilities.airtime(FrameClass.SHORT, profile)

    private companion object {
        const val VOLUME_STEP = 1.6f
        const val REMEMBER_VOLUME_NANOS = 60_000_000_000L
    }
}
