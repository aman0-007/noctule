package io.github.aman0007.noctule.audio.internal

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import io.github.aman0007.noctule.audio.AndroidPcmPort
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.OutputDeviceType

internal val burstAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
    .apply {
        // Bursts carry tokens, so do not let other apps record them digitally.
        if (Build.VERSION.SDK_INT >= 29) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
    }
    .build()

private class OpenedTrack(
    val track: AudioTrack,
    val spec: OutputSpec,
    val floatData: FloatArray?,
    val pcm16Data: ShortArray?,
    val totalSamples: Int,
    val bufferFrames: Int,
)

/**
 * Plays a burst, preferring a static track (the whole burst in memory before it starts) and
 * falling back across performance modes, encodings, and streaming mode when the device rejects it.
 */
internal class AndroidBurstTrack(pcm: FloatArray, preferredDevice: AudioDeviceInfo?) : BurstTrack {
    private val track: AudioTrack
    private val isStream: Boolean
    private val floatData: FloatArray?
    private val pcm16Data: ShortArray?
    private val totalSamples: Int
    private val bufferFrames: Int
    private val scratch = AudioTimestamp()
    private var streamOffset = 0
    private var writerThread: Thread? = null
    private var released = false

    init {
        // Trailing silence keeps the position moving until the last real sample is out.
        val padded = pcm.copyOf(pcm.size + AndroidPcmPort.SAMPLE_RATE_HZ / 5)
        var lazyPcm16: ShortArray? = null
        val failures = mutableListOf<String>()
        var opened: OpenedTrack? = null

        for (spec in outputCandidates()) {
            val pcm16 = if (spec.encoding == OutputEncoding.PCM_16BIT) {
                lazyPcm16 ?: floatsToPcm16(padded).also { lazyPcm16 = it }
            } else {
                null
            }
            val result = tryOpen(spec, padded, pcm16)
            opened = result.getOrElse { error ->
                failures.add("${spec.label}:${error.message ?: error::class.java.simpleName}")
                null
            }
            if (opened != null) break
        }

        val ready = opened ?: throw AudioProblemException(
            AudioProblem.SpeakerUnavailable(
                "AudioTrack failed to initialize (frames=${padded.size}, tried ${failures.joinToString("; ")})",
            ),
        )
        track = ready.track
        isStream = ready.spec.transfer == OutputTransfer.STREAM
        floatData = ready.floatData
        pcm16Data = ready.pcm16Data
        totalSamples = ready.totalSamples
        bufferFrames = ready.bufferFrames
        if (preferredDevice != null) track.preferredDevice = preferredDevice
    }

    private fun tryOpen(spec: OutputSpec, padded: FloatArray, pcm16: ShortArray?): Result<OpenedTrack> {
        val sampleRate = AndroidPcmPort.SAMPLE_RATE_HZ
        val encoding = if (spec.encoding == OutputEncoding.PCM_FLOAT) {
            AudioFormat.ENCODING_PCM_FLOAT
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        val bytesPerFrame = if (spec.encoding == OutputEncoding.PCM_FLOAT) Float.SIZE_BYTES else Short.SIZE_BYTES
        val transferMode = if (spec.transfer == OutputTransfer.STATIC) {
            AudioTrack.MODE_STATIC
        } else {
            AudioTrack.MODE_STREAM
        }
        val perfMode = if (spec.performance == OutputPerformance.LOW_LATENCY) {
            AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
        } else {
            AudioTrack.PERFORMANCE_MODE_NONE
        }
        val bufferBytes = if (spec.transfer == OutputTransfer.STATIC) {
            padded.size * bytesPerFrame
        } else {
            val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, encoding)
            if (minBytes <= 0) return Result.failure(IllegalStateException("minBuf=$minBytes"))
            val oneSecondBytes = sampleRate * bytesPerFrame
            val desired = maxOf(minBytes * 2, minOf(padded.size * bytesPerFrame, oneSecondBytes))
            desired - (desired % bytesPerFrame)
        }

        val candidate = try {
            AudioTrack.Builder()
                .setAudioAttributes(burstAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(encoding)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(transferMode)
                .setPerformanceMode(perfMode)
                .setBufferSizeInBytes(bufferBytes)
                .build()
        } catch (e: RuntimeException) {
            return Result.failure(IllegalStateException(e.message ?: e::class.java.simpleName))
        }

        // A static track is in STATE_NO_STATIC_DATA until its audio has been written.
        if (candidate.state == AudioTrack.STATE_UNINITIALIZED) {
            val state = candidate.state
            candidate.release()
            return Result.failure(IllegalStateException("state=$state,bytes=$bufferBytes"))
        }

        if (spec.transfer == OutputTransfer.STATIC) {
            val written = if (pcm16 != null) {
                candidate.write(pcm16, 0, pcm16.size, AudioTrack.WRITE_BLOCKING)
            } else {
                candidate.write(padded, 0, padded.size, AudioTrack.WRITE_BLOCKING)
            }
            if (written != padded.size || candidate.state != AudioTrack.STATE_INITIALIZED) {
                val state = candidate.state
                candidate.release()
                return Result.failure(IllegalStateException("wrote=$written/${padded.size},state=$state"))
            }
        }

        return Result.success(
            OpenedTrack(
                track = candidate,
                spec = spec,
                floatData = if (pcm16 == null) padded else null,
                pcm16Data = pcm16,
                totalSamples = padded.size,
                bufferFrames = bufferBytes / bytesPerFrame,
            ),
        )
    }

    @Synchronized
    override fun start() {
        if (released) return
        try {
            track.play()
        } catch (e: IllegalStateException) {
            throw AudioProblemException(AudioProblem.SpeakerUnavailable("AudioTrack could not start"), e)
        }
        if (isStream) {
            // Choosing a device makes Android rebuild the track on its next use, and a write that triggers
            // that is lost. So play first: a stream stays silent until its buffer has been filled anyway.
            val written = writeChunkLocked(minOf(totalSamples, bufferFrames))
            if (written > 0) streamOffset += written
        }
        if (isStream && streamOffset < totalSamples) {
            writerThread = Thread(::pumpStream, "noctule-audio-writer").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun pumpStream() {
        while (true) {
            val written = synchronized(this) {
                if (released || streamOffset >= totalSamples) return
                val count = minOf(STREAM_CHUNK_FRAMES, totalSamples - streamOffset)
                val result = writeChunkLocked(count)
                if (result > 0) streamOffset += result
                result
            }
            if (written < 0) return
            if (written == 0) {
                try {
                    Thread.sleep(STREAM_POLL_MS)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun writeChunkLocked(count: Int): Int = when {
        pcm16Data != null -> track.write(pcm16Data, streamOffset, count, AudioTrack.WRITE_NON_BLOCKING)
        floatData != null -> track.write(floatData, streamOffset, count, AudioTrack.WRITE_NON_BLOCKING)
        else -> 0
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
        if (!released) {
            runCatching {
                track.pause()
                if (isStream) track.flush()
            }
        }
    }

    @Synchronized
    override fun release() {
        if (released) return
        released = true
        writerThread?.interrupt()
        writerThread = null
        track.release()
    }

    private companion object {
        const val STREAM_CHUNK_FRAMES = 4096
        const val STREAM_POLL_MS = 5L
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
