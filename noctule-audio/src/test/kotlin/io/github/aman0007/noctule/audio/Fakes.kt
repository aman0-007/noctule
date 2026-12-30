package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.audio.internal.BurstTrack
import io.github.aman0007.noctule.audio.internal.FocusControl
import io.github.aman0007.noctule.audio.internal.FrameTimestamp
import io.github.aman0007.noctule.audio.internal.RouteSource
import io.github.aman0007.noctule.audio.internal.VolumeControl

class FakeVolume : VolumeControl {
    private var speaker = 5
    var headset = 5
    var sets = 0
    var forbidden = false
    override var isFixed = false
    override val max = 15
    override var actsOnSpeaker = true
    override var current: Int
        get() = if (actsOnSpeaker) speaker else headset
        set(value) {
            if (forbidden) throw SecurityException("Do Not Disturb")
            sets++
            if (actsOnSpeaker) speaker = value else headset = value
        }
}

internal class FakeFocus : FocusControl {
    var granted = true
    var held = false
    var onLost: () -> Unit = {}
    override fun request(onLost: () -> Unit): Boolean {
        this.onLost = onLost
        held = granted
        return granted
    }

    override fun abandon() {
        held = false
    }
}

internal class FakeRoutes : RouteSource {
    var outputs = listOf(OutputDeviceType.BUILTIN_SPEAKER)
        set(value) {
            field = value
            watchers.removeAll { it() }
        }
    val watchers = mutableListOf<() -> Boolean>()
    override fun mediaOutputs() = outputs
    override fun watchUntil(onChange: () -> Boolean): () -> Unit {
        watchers += onChange
        return { watchers.remove(onChange) }
    }
}

/** Plays in virtual time, with a mixer that runs ahead of the speaker by [latencyMs]. */
internal class FakeTrack(private val nowMs: () -> Long, private val latencyMs: Long) : BurstTrack {
    var hasTimestamps = true
    var stuckAtFrame = Long.MAX_VALUE
    var releases = 0
    var silencedAtMs: Long? = null
    override var routedTo: OutputDeviceType? = OutputDeviceType.BUILTIN_SPEAKER
    private var startedAtMs: Long? = null

    override fun start() {
        startedAtMs = nowMs()
    }

    private fun elapsed() = startedAtMs?.let { nowMs() - it } ?: 0

    // Moves in 20 ms steps, as a real mixer does.
    override val headFrames get() = minOf((elapsed() / 20 + 1) * 960, stuckAtFrame)
    override val timestamp: FrameTimestamp?
        get() {
            val atMs = elapsed() / 20 * 20 - latencyMs
            return if (hasTimestamps && atMs > 0) FrameTimestamp(atMs * 48, (startedAtMs!! + elapsed() / 20 * 20) * 1_000_000) else null
        }

    override fun silence() {
        if (silencedAtMs == null) silencedAtMs = nowMs()
    }

    override fun release() {
        releases++
    }
}
