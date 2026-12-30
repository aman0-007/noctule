package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.session.SessionConfig
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Waits for the channel to stay quiet for the idle guard plus a random backoff. The backoff range
 * doubles on each attempt and each time the channel turns busy while waiting.
 */
internal class ListenBeforeTalk(
    private val sensor: ChannelSensor,
    private val config: SessionConfig,
    private val sampleRateHz: Int,
    private val random: Random,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive: $sampleRateHz" }
    }

    /** The longest wait on a quiet channel. */
    val longestBackoff: Duration = config.timing.idleGuard + config.backoffSlot * config.maxBackoffSlots

    /**
     * Returns false if the channel never became free in time.
     * @throws NoctuleAudioException if the microphone delivered nothing, which is not a busy channel
     */
    suspend fun awaitFreeChannel(link: HalfDuplexLink, attempt: Int): Boolean {
        require(attempt >= 1) { "attempt must be at least 1: $attempt" }
        var heardAnything = false
        val free = withTimeoutOrNull(config.maxChannelWait) {
            var slots = config.initialBackoffSlots
            repeat(attempt - 1) { slots = widen(slots) }
            var required = quietTime(slots)
            var quietSamples = 0L
            var wasBusy = false
            while (quietDuration(quietSamples) < required) {
                val received = link.receiveTracked()
                val chunk = received.chunk
                heardAnything = true
                if (received.discontinuous) quietSamples = 0L
                val busy = sensor.process(chunk.samples, chunk.length).busy
                if (busy) {
                    quietSamples = 0L
                    if (!wasBusy) {
                        slots = widen(slots)
                        required = quietTime(slots)
                    }
                } else {
                    quietSamples += chunk.length
                }
                wasBusy = busy
            }
            true
        } ?: false
        if (!free && !heardAnything) throw NoctuleAudioException("Microphone delivered no audio")
        return free
    }

    private fun quietDuration(samples: Long): Duration {
        val seconds = samples / sampleRateHz
        val rem = samples % sampleRateHz
        return (seconds * 1_000_000_000L + rem * 1_000_000_000L / sampleRateHz).nanoseconds
    }

    private fun widen(slots: Int) = (slots.toLong() * 2L).coerceAtMost(config.maxBackoffSlots.toLong()).toInt()

    private fun quietTime(slots: Int) = config.timing.idleGuard + config.backoffSlot * random.nextInt(slots)
}
