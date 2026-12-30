package io.github.aman0007.noctule.audio.internal

import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.OutputDeviceType
import io.github.aman0007.noctule.audio.RouteGuard
import io.github.aman0007.noctule.audio.RoutePolicy
import io.github.aman0007.noctule.core.audio.MonotonicClock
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

    /** Calls [onChange] on each device change until it returns true. Returns a handle to cancel watching. */
    fun watchUntil(onChange: () -> Boolean): () -> Unit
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
    private val stateLock = Any()

    @Volatile
    private var interruption: AudioProblem? = null

    @Volatile
    private var active: BurstTrack? = null

    @Volatile
    private var lastEndedAtNanos: Long? = null

    private var inFlight = false
    private var cancelWatcher: (() -> Unit)? = null

    val isPlaying: Boolean get() = active != null

    /** True while playing or within the brief self-echo cooldown immediately after a burst. */
    fun isPlayingOrCoolingDown(cooldownNanos: Long): Boolean {
        if (active != null) return true
        val ended = lastEndedAtNanos ?: return false
        return clock.nanos() - ended < cooldownNanos
    }

    suspend fun play(pcm: FloatArray) {
        check(playing.tryLock()) { "A burst is already playing" }
        var track: BurstTrack? = null
        var acquiredFocus = false
        try {
            synchronized(stateLock) {
                interruption = null
                inFlight = true
            }
            fail(RouteGuard.beforePlayback(policy, routes.mediaOutputs()))
            if (!focus.request { interrupt(AudioProblem.AudioFocusLost) }) fail(AudioProblem.AudioFocusDenied)
            acquiredFocus = true
            volume.raise()
            // Only enforce muted check when volumeControl actually addresses the speaker.
            if (volumeControl.actsOnSpeaker && volumeControl.current == 0) fail(AudioProblem.SpeakerMuted)

            val created = createTrack(pcm)
            track = created
            active = created
            created.start()
            awaitDrain(created, pcm.size)
        } finally {
            active = null
            lastEndedAtNanos = clock.nanos()
            synchronized(stateLock) { inFlight = false }
            track?.silence()
            track?.release()
            if (acquiredFocus) focus.abandon()
            restoreVolume()
            playing.unlock()
        }
    }

    fun stop() {
        val toSilence = synchronized(stateLock) {
            if (inFlight || active != null) interruption = AudioProblem.PlaybackStopped
            active
        }
        toSilence?.silence()
        focus.abandon()
        restoreVolume()
    }

    fun close() {
        stop()
        synchronized(stateLock) {
            cancelWatcher?.invoke()
            cancelWatcher = null
        }
    }

    private fun interrupt(problem: AudioProblem) {
        synchronized(stateLock) {
            interruption = problem
        }
    }

    private fun restoreVolume() {
        if (volume.restore()) {
            val cancel = synchronized(stateLock) { cancelWatcher.also { cancelWatcher = null } }
            cancel?.invoke()
            return
        }
        val shouldWatch = synchronized(stateLock) { cancelWatcher == null }
        if (!shouldWatch) return
        val cancel = routes.watchUntil {
            val done = volume.restore()
            if (done) synchronized(stateLock) { cancelWatcher = null }
            done
        }
        val redundant = synchronized(stateLock) {
            if (cancelWatcher == null) {
                cancelWatcher = cancel
                false
            } else {
                true
            }
        }
        if (redundant) cancel()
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
        const val POLLS_PER_ROUTE_CHECK = 2
        const val STALL_ALLOWANCE_NANOS = 2_000_000_000L
    }
}
