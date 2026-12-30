package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.audio.internal.BurstPlayer
import io.github.aman0007.noctule.audio.internal.CaptureClock
import io.github.aman0007.noctule.audio.internal.FrameTimestamp
import io.github.aman0007.noctule.audio.internal.PlaybackDrain
import io.github.aman0007.noctule.audio.internal.VolumeBooster
import io.github.aman0007.noctule.core.audio.MonotonicClock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BurstPlayerTest {
    private val pcm = FloatArray(48_000) // One second.

    private class Rig(scope: TestScope, policy: RoutePolicy = RoutePolicy.BlockOnHeadset, latencyMs: Long = 70) {
        val routes = FakeRoutes()
        val focus = FakeFocus()
        val volume = FakeVolume()
        var tracks = 0
        var latencyNanos: Long? = null
        var route: OutputDeviceType? = null
        val track = FakeTrack({ scope.testScheduler.currentTime }, latencyMs)
        val player = BurstPlayer(
            48_000, policy, 100_000_000, routes, focus, VolumeBooster(volume, 0.8f), volume,
            MonotonicClock { scope.testScheduler.currentTime * 1_000_000 }, { latency, routedTo -> latencyNanos = latency; route = routedTo },
        ) { tracks++; track }

        fun assertRestored() {
            assertEquals(5, volume.current)
            assertFalse(focus.held)
            assertEquals(tracks, track.releases)
            assertFalse(player.isPlaying)
        }
    }

    private suspend fun Rig.problemPlaying(pcm: FloatArray): AudioProblem {
        val error = assertFailsWith<AudioProblemException> { player.play(pcm) }
        player.stop() // As noctule-core always does.
        assertRestored()
        return error.problem
    }

    @Test
    fun `returns when sound has left the speaker and not when it was buffered`() = runTest {
        val rig = Rig(this, latencyMs = 70)
        val play = async { rig.player.play(pcm) }
        delay(500)
        assertEquals(12, rig.volume.current)
        assertTrue(rig.focus.held)
        play.await()
        assertTrue(currentTime in 1_070..1_080, "returned at $currentTime ms")
        assertTrue(rig.latencyNanos!! in 60_000_000..100_000_000)
        assertEquals(OutputDeviceType.BUILTIN_SPEAKER, rig.route)
        rig.player.stop()
        rig.assertRestored()
    }

    @Test
    fun `pads by the fallback latency when there are no timestamps`() = runTest {
        val rig = Rig(this).apply { track.hasTimestamps = false }
        rig.player.play(pcm)
        assertTrue(currentTime in 1_080..1_110, "returned at $currentTime ms")
        assertNull(rig.latencyNanos)
    }

    @Test
    fun `cancelling at any moment silences at once and restores everything`() {
        for (cancelAt in 0L..1_100L step 13) runTest {
            val rig = Rig(this)
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    rig.player.play(pcm)
                } finally {
                    rig.player.stop()
                }
            }
            delay(cancelAt)
            job.cancelAndJoin()
            assertTrue(rig.track.silencedAtMs!! <= cancelAt, "cancelled at $cancelAt")
            rig.assertRestored()
        }
    }

    @Test
    fun `stop from elsewhere interrupts the burst`() = runTest {
        val rig = Rig(this)
        val play = async { runCatching { rig.player.play(pcm) } }
        delay(300)
        rig.player.stop()
        assertEquals(300, rig.track.silencedAtMs)
        val error = assertIs<AudioProblemException>(play.await().exceptionOrNull())
        assertEquals(AudioProblem.PlaybackStopped, error.problem)
        assertTrue(currentTime <= 305)
        repeat(3) { rig.player.stop() }
        rig.assertRestored()
    }

    @Test
    fun `headset blocks before any sound volume or focus change`() = runTest {
        val rig = Rig(this)
        rig.routes.outputs = listOf(OutputDeviceType.BUILTIN_SPEAKER, OutputDeviceType.WIRED_HEADSET)
        assertEquals(AudioProblem.AudioRouteBlocked(OutputDeviceType.WIRED_HEADSET), rig.problemPlaying(pcm))
        assertEquals(0, rig.tracks)
        assertEquals(0, rig.volume.sets)
    }

    @Test
    fun `headset connected mid-burst stops it and speaker volume is restored after removal`() = runTest {
        val rig = Rig(this)
        val play = async { runCatching { rig.player.play(pcm) } }
        delay(300)
        rig.volume.actsOnSpeaker = false
        rig.volume.headset = 3
        rig.routes.outputs = listOf(OutputDeviceType.BLUETOOTH_A2DP)
        val error = assertIs<AudioProblemException>(play.await().exceptionOrNull())
        assertEquals(AudioProblem.AudioRouteBlocked(OutputDeviceType.BLUETOOTH_A2DP), error.problem)
        assertTrue(rig.track.silencedAtMs!! <= 360, "silenced at ${rig.track.silencedAtMs}")

        repeat(2) { rig.player.stop() }
        assertEquals(1, rig.routes.watchers.size)
        assertEquals(3, rig.volume.current)

        rig.volume.actsOnSpeaker = true
        rig.routes.outputs = listOf(OutputDeviceType.BUILTIN_SPEAKER)
        assertEquals(0, rig.routes.watchers.size)
        rig.assertRestored()
    }

    @Test
    fun `forcing the speaker plays past a headset but fails if the system refuses`() = runTest {
        val rig = Rig(this, RoutePolicy.ForceSpeaker)
        rig.routes.outputs = listOf(OutputDeviceType.WIRED_HEADPHONES)
        rig.player.play(pcm)
        rig.player.stop()
        rig.track.routedTo = OutputDeviceType.WIRED_HEADPHONES
        val error = assertFailsWith<AudioProblemException> { rig.player.play(pcm) }
        assertEquals(AudioProblem.AudioRouteBlocked(OutputDeviceType.WIRED_HEADPHONES), error.problem)
    }

    @Test
    fun `focus refusal and loss are reported`() = runTest {
        val refused = Rig(this).apply { focus.granted = false }
        assertEquals(AudioProblem.AudioFocusDenied, refused.problemPlaying(pcm))
        assertEquals(0, refused.tracks)

        val lost = Rig(this)
        launch { delay(200); lost.focus.onLost() }
        assertEquals(AudioProblem.AudioFocusLost, lost.problemPlaying(pcm))
    }

    @Test
    fun `muted phone that cannot be raised is reported`() = runTest {
        val rig = Rig(this)
        rig.volume.current = 0
        rig.volume.forbidden = true
        val error = assertFailsWith<AudioProblemException> { rig.player.play(pcm) }
        assertEquals(AudioProblem.SpeakerMuted, error.problem)
    }

    @Test
    fun `stalled output times out`() = runTest {
        val rig = Rig(this).apply { track.stuckAtFrame = 9_600; track.hasTimestamps = false }
        assertIs<AudioProblem.SpeakerUnavailable>(rig.problemPlaying(pcm))
        assertTrue(currentTime in 3_000..3_100)
    }

    @Test
    fun `overlapping bursts are refused and the player is reusable`() = runTest {
        val rig = Rig(this)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { rig.player.play(pcm) }
        assertFailsWith<IllegalStateException> { rig.player.play(pcm) }
        first.join()
        rig.player.play(pcm)
        rig.player.stop()
        rig.assertRestored()
    }

    // --- timestamps

    private fun ms(value: Long) = value * 1_000_000

    @Test
    fun `implausible playback timestamps are ignored`() {
        val now = ms(10_000)
        val head = 48_000L
        for ((label, bad) in mapOf(
            "zero" to FrameTimestamp(0, now),
            "stale" to FrameTimestamp(48_000, now - ms(5_000)),
            "future" to FrameTimestamp(48_000, now + ms(200)),
            "ahead of the mixer" to FrameTimestamp(96_000, now),
            "a different clock" to FrameTimestamp(48_000, 5),
        )) {
            val drain = PlaybackDrain(48_000, 48_000, ms(100))
            assertFalse(drain.isDrained(head, bad, now), label)
            assertFalse(drain.isDrained(head, bad, now + ms(99)), label)
            assertTrue(drain.isDrained(head, null, now + ms(100)), label)
            assertNull(drain.measuredLatencyNanos, label)
        }
    }

    @Test
    fun `measured latency is kept if timestamps vanish at the end`() {
        val drain = PlaybackDrain(48_000, 48_000, ms(500))
        assertFalse(drain.isDrained(47_000, FrameTimestamp(47_000 - 1_440, ms(1_000)), ms(1_000)))
        assertFalse(drain.isDrained(48_000, null, ms(1_020)))
        assertTrue(drain.isDrained(48_000, null, ms(1_050)))
    }

    @Test
    fun `capture time comes from the timestamp and is dated early without one`() {
        val clock = CaptureClock(48_000, ms(500))
        val now = ms(10_000)
        // Frame 9600 was captured at 9900 ms, so frame 4800 was captured at 9800 ms.
        assertEquals(ms(9_800), clock.captureNanos(4_800, 960, FrameTimestamp(9_600, ms(9_900)), now))
        val estimate = ms(10_000 - 20 - 40)
        assertEquals(estimate, clock.captureNanos(4_800, 960, null, now))
        assertEquals(estimate, clock.captureNanos(4_800, 960, FrameTimestamp(4_800, now + ms(100)), now))
        assertEquals(estimate, clock.captureNanos(4_800, 960, FrameTimestamp(4_800, ms(5_000)), now))
    }

    @Test
    fun `audio from an overfull buffer keeps its real age`() {
        // After a stall, the oldest audio is as old as the whole buffer plus the time to reach it.
        // Calling it fresh would let our own echo past the discard window.
        val clock = CaptureClock(48_000, ms(500))
        val now = ms(10_000)
        assertEquals(ms(9_465), clock.captureNanos(0, 960, FrameTimestamp(24_000, ms(9_965)), now))
    }
}
