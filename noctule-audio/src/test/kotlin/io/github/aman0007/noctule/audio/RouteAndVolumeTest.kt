package io.github.aman0007.noctule.audio

import android.media.AudioDeviceInfo
import io.github.aman0007.noctule.audio.OutputDeviceType.BLUETOOTH_A2DP
import io.github.aman0007.noctule.audio.OutputDeviceType.BUILTIN_SPEAKER
import io.github.aman0007.noctule.audio.OutputDeviceType.OTHER
import io.github.aman0007.noctule.audio.internal.VolumeBooster
import io.github.aman0007.noctule.audio.internal.microphoneCandidates
import io.github.aman0007.noctule.audio.internal.openFirst
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.session.FailureReason
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteAndVolumeTest {
    @Test
    fun `advice names the device to disconnect`() {
        fun advice(type: OutputDeviceType) = AudioProblem.AudioRouteBlocked(type).advice
        assertTrue("headphones" in advice(OutputDeviceType.WIRED_HEADSET))
        assertTrue("Bluetooth" in advice(OutputDeviceType.BLUETOOTH_A2DP))
    }

    private val block = RoutePolicy.BlockOnHeadset
    private val force = RoutePolicy.ForceSpeaker

    @Test
    fun `every kind of headset is recognised and blocks by default`() {
        val headsets = mapOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES to OutputDeviceType.WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET to OutputDeviceType.WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET to OutputDeviceType.USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE to OutputDeviceType.USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO to OutputDeviceType.BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET to OutputDeviceType.BLE_AUDIO,
            AudioDeviceInfo.TYPE_BLE_SPEAKER to OutputDeviceType.BLE_AUDIO,
            AudioDeviceInfo.TYPE_HEARING_AID to OutputDeviceType.HEARING_AID,
        )
        for ((android, expected) in headsets) {
            assertEquals(expected, OutputDeviceType.of(android))
            assertEquals(
                AudioProblem.AudioRouteBlocked(expected),
                RouteGuard.beforePlayback(block, listOf(BUILTIN_SPEAKER, expected)),
            )
            assertNull(RouteGuard.beforePlayback(force, listOf(BUILTIN_SPEAKER, expected)))
        }
    }

    @Test
    fun `outputs every phone has do not block`() {
        val outputs = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_TELEPHONY,
        ).map(OutputDeviceType::of)
        assertNull(RouteGuard.beforePlayback(block, outputs))
        assertNull(RouteGuard.duringPlayback(block, outputs, routedTo = null))
        assertNull(RouteGuard.duringPlayback(block, outputs, routedTo = BUILTIN_SPEAKER))
    }

    @Test
    fun `the real route overrides both policies`() {
        val outputs = listOf(BUILTIN_SPEAKER)
        for (policy in RoutePolicy.entries) {
            assertEquals(AudioProblem.AudioRouteBlocked(OTHER), RouteGuard.duringPlayback(policy, outputs, OTHER))
            assertEquals(
                AudioProblem.AudioRouteBlocked(BLUETOOTH_A2DP), RouteGuard.duringPlayback(policy, outputs, BLUETOOTH_A2DP),
            )
        }
    }

    @Test
    fun `problems are recovered from wrapped session failures`() {
        val problem = AudioProblem.AudioRouteBlocked(BLUETOOTH_A2DP)
        val wrapped = NoctuleAudioException("Playback failed", AudioProblemException(problem))
        assertEquals(problem, FailureReason.AudioUnavailable(wrapped).audioProblem)
        assertNull(FailureReason.AudioUnavailable(NoctuleAudioException("other")).audioProblem)
        assertNull(FailureReason.ChannelBusy.audioProblem)
    }

    // --- volume

    private val volume = FakeVolume()

    @Test
    fun `raises to the target rounding up and restores exactly`() {
        val booster = VolumeBooster(volume, 0.75f)
        volume.current = 4
        booster.raise()
        assertEquals(12, volume.current) // 11.25 of 15
        assertTrue(booster.restore())
        assertEquals(4, volume.current)
    }

    @Test
    fun `never lowers and leaves the volume alone when there is nothing to do`() {
        for ((start, target) in listOf(15 to 0.8f, 12 to 0.8f, 3 to null)) {
            volume.current = start
            volume.sets = 0
            val booster = VolumeBooster(volume, target)
            booster.raise()
            assertTrue(booster.restore())
            assertEquals(start, volume.current)
            assertEquals(0, volume.sets)
        }
    }

    @Test
    fun `fixed and forbidden volume never throws`() {
        volume.current = 4
        volume.isFixed = true
        VolumeBooster(volume, 0.8f).run { raise(); assertTrue(restore()) }
        volume.isFixed = false
        volume.forbidden = true
        VolumeBooster(volume, 0.8f).run { raise(); assertTrue(restore()) }
        assertEquals(4, volume.current)
    }

    @Test
    fun `restore is retried if do not disturb starts during the burst`() {
        volume.current = 4
        val booster = VolumeBooster(volume, 0.8f)
        booster.raise()
        volume.forbidden = true
        assertFalse(booster.restore())
        volume.forbidden = false
        assertTrue(booster.restore())
        assertEquals(4, volume.current)
    }

    @Test
    fun `headset volume is never touched`() {
        volume.current = 4
        volume.headset = 3
        val booster = VolumeBooster(volume, 0.8f)
        booster.raise()
        volume.actsOnSpeaker = false // Plugged in during the burst.
        assertFalse(booster.restore())
        booster.raise()
        assertEquals(3, volume.current)
        volume.actsOnSpeaker = true
        assertEquals(12, volume.current)
        assertTrue(booster.restore())
        assertEquals(4, volume.current)
    }

    @Test
    fun `a second burst before a delayed restore keeps the first original`() {
        volume.current = 4
        val booster = VolumeBooster(volume, 0.8f)
        booster.raise()
        volume.forbidden = true
        booster.restore()
        volume.forbidden = false
        booster.raise()
        booster.restore()
        assertEquals(4, volume.current)
    }

    // --- microphone selection

    @Test
    fun `microphone sources fall back in order`() {
        val order = listOf(MicrophoneSource.UNPROCESSED, MicrophoneSource.VOICE_RECOGNITION, MicrophoneSource.MIC)
        assertEquals(order, microphoneCandidates(unprocessedSupported = true))
        assertEquals(order.drop(1), microphoneCandidates(unprocessedSupported = false))
        for (i in order.indices) {
            val tried = mutableListOf<MicrophoneSource>()
            val opened = openFirst(order) { source -> tried += source; "ok".takeIf { source == order[i] } }
            assertEquals(order[i], opened?.first)
            assertEquals(order.take(i + 1), tried)
        }
        assertNull(openFirst<String>(order) { null })
    }
}
