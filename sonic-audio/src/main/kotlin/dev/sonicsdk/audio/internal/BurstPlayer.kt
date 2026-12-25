package dev.sonicsdk.audio.internal

import dev.sonicsdk.audio.AudioProblem
import dev.sonicsdk.audio.AudioProblemException
import dev.sonicsdk.audio.OutputDeviceType
import dev.sonicsdk.audio.RouteGuard
import dev.sonicsdk.audio.RoutePolicy
import dev.sonicsdk.core.audio.MonotonicClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex

/** One burst, fully loaded before it starts. Methods are safe after [release]. */
internal interface BurstTrack {
    fun start()

    /** Frames consumed by the mixer. */
    val headFrames: Long
    val timestamp: FrameTimestamp?
    val routedTo: OutputDeviceType?

    /** Stops sound at once, dropping whatever is buffered. */
    fun silence()
    fun release()
}

internal interface FocusControl {
    /** [onLost] is called at most once, from any thread. */
    fun request(onLost: () -> Unit): Boolean

    /** Idempotent. */
    fun abandon()
}

internal interface RouteSource {
    /** Outputs that media would play through. */
    fun mediaOutputs(): List<OutputDeviceType>

    /** Calls [onChange] on each device change until it returns true. */
    fun watchUntil(onChange: () -> Boolean)
}

/** Sequences one burst: route check, focus, volume, playback, drain. */
internal class BurstPlayer(
    private val sampleRateHz: Int,
    private val policy: RoutePolicy,
    private val fallbackLatencyNanos: Long,
    private val routes: RouteSource,
    private val focus: FocusControl,
    private val volume: VolumeBooster,
    private val volumeControl: VolumeControl,
    private val clock: MonotonicClock,
    private val onDrained: (measuredLatencyNanos: Long?, routedTo: OutputDeviceType?) -> Unit,
    private val createTrack: (FloatArray) -> BurstTrack,
) {
    private val playing = Mutex()

    @Volatile
    private var interruption: AudioProblem? = null

    @Volatile
    private var active: BurstTrack? = null

    @Volatile
    private var restorePending = false

    val isPlaying: Boolean get() = active != null

    suspend fun play(pcm: FloatArray) {
        check(playing.tryLock()) { "A burst is already playing" }
        try {
            interruption = null
            fail(RouteGuard.beforePlayback(policy, routes.mediaOutputs()))
            if (!focus.request { interruption = AudioProblem.AudioFocusLost }) fail(AudioProblem.AudioFocusDenied)
            volume.raise()
            if (volumeControl.current == 0) fail(AudioProblem.SpeakerMuted)

            val track = createTrack(pcm)
            try {
                active = track
                track.start()
                awaitDrain(track, pcm.size)
            } finally {
                active = null
                track.silence()
                track.release()
            }
        } finally {
            playing.unlock()
        }
    }

    fun stop() {
        interruption = AudioProblem.PlaybackStopped
        active?.silence()
        focus.abandon()
        if (!volume.restore() && !restorePending) {
            restorePending = true
            routes.watchUntil { volume.restore().also { done -> if (done) restorePending = false } }
        }
    }

    private suspend fun awaitDrain(track: BurstTrack, frames: Int) {
        val drain = PlaybackDrain(frames.toLong(), sampleRateHz, fallbackLatencyNanos)
        val startedAt = clock.nanos()
        val limit = framesToNanos(frames.toLong(), sampleRateHz) + STALL_ALLOWANCE_NANOS
        var polls = 0
        while (true) {
            fail(interruption)
            if (polls++ % POLLS_PER_ROUTE_CHECK == 0) {
                fail(RouteGuard.duringPlayback(policy, routes.mediaOutputs(), track.routedTo))
            }
            // Read the clock last, so that time spent in the calls above is not counted as latency.
            val head = track.headFrames
            val timestamp = track.timestamp
            val now = clock.nanos()
            if (drain.isDrained(head, timestamp, now)) break
            if (now - startedAt > limit) fail(AudioProblem.SpeakerUnavailable("Playback stalled at frame $head of $frames"))
            delay(POLL_MS)
        }
        onDrained(drain.measuredLatencyNanos, track.routedTo)
    }

    private fun fail(problem: AudioProblem?) {
        if (problem != null) throw AudioProblemException(problem)
    }

    private companion object {
        const val POLL_MS = 5L
        const val POLLS_PER_ROUTE_CHECK = 10
        const val STALL_ALLOWANCE_NANOS = 2_000_000_000L
    }
}
