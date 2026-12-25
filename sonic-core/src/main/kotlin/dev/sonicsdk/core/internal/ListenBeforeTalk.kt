package dev.sonicsdk.core.internal

import dev.sonicsdk.core.audio.ChannelSensor
import dev.sonicsdk.core.audio.SonicAudioException
import dev.sonicsdk.core.session.SessionConfig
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
    /**
     * Returns false if the channel never became free in time.
     * @throws SonicAudioException if the microphone delivered nothing, which is not a busy channel
     */
    suspend fun awaitFreeChannel(link: HalfDuplexLink, attempt: Int): Boolean {
        var heardAnything = false
        val free = withTimeoutOrNull(config.maxChannelWait) {
            var slots = config.initialBackoffSlots
            repeat(attempt - 1) { slots = widen(slots) }
            var required = quietTime(slots)
            var quiet = Duration.ZERO
            var wasBusy = false
            while (quiet < required) {
                val chunk = link.receive()
                heardAnything = true
                val busy = sensor.process(chunk.samples, chunk.length).busy
                if (busy) {
                    quiet = Duration.ZERO
                    if (!wasBusy) {
                        slots = widen(slots)
                        required = quietTime(slots)
                    }
                } else {
                    quiet += (chunk.length * 1_000_000_000L / sampleRateHz).nanoseconds
                }
                wasBusy = busy
            }
            true
        } ?: false
        if (!free && !heardAnything) throw SonicAudioException("Microphone delivered no audio")
        return free
    }

    private fun widen(slots: Int) = (slots * 2).coerceAtMost(config.maxBackoffSlots)

    private fun quietTime(slots: Int) = config.timing.idleGuard + config.backoffSlot * random.nextInt(slots)
}
