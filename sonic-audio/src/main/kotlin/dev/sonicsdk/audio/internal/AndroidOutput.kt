package dev.sonicsdk.audio.internal

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import dev.sonicsdk.audio.AndroidPcmPort
import dev.sonicsdk.audio.AudioProblem
import dev.sonicsdk.audio.AudioProblemException
import dev.sonicsdk.audio.OutputDeviceType

internal val burstAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
    .apply {
        // Bursts carry tokens, so do not let other apps record them digitally.
        if (Build.VERSION.SDK_INT >= 29) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
    }
    .build()

/**
 * A static track: the whole burst is in memory before it starts, so a scheduling hiccup in our
 * process cannot put a gap in it.
 */
internal class AndroidBurstTrack(pcm: FloatArray, preferredDevice: AudioDeviceInfo?) : BurstTrack {
    private val track: AudioTrack
    private val scratch = AudioTimestamp()
    private var released = false

    init {
        // Trailing silence keeps the position moving until the last real sample is out.
        val padded = pcm.copyOf(pcm.size + AndroidPcmPort.SAMPLE_RATE_HZ / 5)
        track = try {
            AudioTrack.Builder()
                .setAudioAttributes(burstAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(AndroidPcmPort.SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(padded.size * Float.SIZE_BYTES)
                .build()
        } catch (e: RuntimeException) {
            throw AudioProblemException(AudioProblem.SpeakerUnavailable("AudioTrack could not be created"), e)
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw AudioProblemException(AudioProblem.SpeakerUnavailable("AudioTrack failed to initialize"))
        }
        val written = track.write(padded, 0, padded.size, AudioTrack.WRITE_BLOCKING)
        if (written != padded.size) {
            track.release()
            throw AudioProblemException(AudioProblem.SpeakerUnavailable("AudioTrack accepted $written of ${padded.size}"))
        }
        if (preferredDevice != null) track.preferredDevice = preferredDevice
    }

    @Synchronized
    override fun start() {
        try {
            if (!released) track.play()
        } catch (e: IllegalStateException) {
            throw AudioProblemException(AudioProblem.SpeakerUnavailable("AudioTrack could not start"), e)
        }
    }

    override val headFrames: Long
        @Synchronized get() = if (released) 0 else track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL

    override val timestamp: FrameTimestamp?
        @Synchronized get() =
            if (!released && track.getTimestamp(scratch)) FrameTimestamp(scratch.framePosition, scratch.nanoTime) else null

    override val routedTo: OutputDeviceType?
        @Synchronized get() = if (released) null else track.routedDevice?.let { OutputDeviceType.of(it.type) }

    @Synchronized
    override fun silence() {
        // pause() cuts sound immediately; stop() would let some tracks play out.
        if (!released) runCatching { track.pause() }
    }

    @Synchronized
    override fun release() {
        if (released) return
        released = true
        track.release()
    }
}

internal class AndroidFocusControl(private val audioManager: AudioManager) : FocusControl {
    private var held: AudioFocusRequest? = null

    override fun request(onLost: () -> Unit): Boolean {
        abandon()
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(burstAttributes)
            // Without this, Android itself would duck the burst when a notification sounds.
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                if (change != AudioManager.AUDIOFOCUS_LOSS && change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) return@setOnAudioFocusChangeListener
                val notify = synchronized(this) {
                    if (held !== request) false else {
                        held = null
                        true
                    }
                }
                if (notify) onLost()
            }
            .build()
        val granted = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) synchronized(this) { held = request }
        return granted
    }

    @Synchronized
    override fun abandon() {
        held?.let { audioManager.abandonAudioFocusRequest(it) }
        held = null
    }
}

internal class AndroidVolumeControl(
    private val audioManager: AudioManager,
    private val routes: RouteSource,
) : VolumeControl {
    override val isFixed: Boolean get() = audioManager.isVolumeFixed
    override val max: Int get() = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    override var current: Int
        get() = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        set(value) = audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
    override val actsOnSpeaker: Boolean get() = routes.mediaOutputs().none { it.isHeadset }
}
