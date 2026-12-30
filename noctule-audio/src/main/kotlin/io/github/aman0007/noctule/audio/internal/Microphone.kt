package io.github.aman0007.noctule.audio.internal

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.MicrophoneSource
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmChunk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** The sources to try, best first. Later ones may filter out ultrasound but beat failing. */
internal fun microphoneCandidates(unprocessedSupported: Boolean): List<MicrophoneSource> =
    MicrophoneSource.entries.filter { it != MicrophoneSource.UNPROCESSED || unprocessedSupported }

/** Returns the first candidate that opens. [open] returns null to move on to the next. */
internal fun <T : Any> openFirst(
    candidates: List<MicrophoneSource>,
    open: (MicrophoneSource) -> T?,
): Pair<MicrophoneSource, T>? = candidates.firstNotNullOfOrNull { source -> open(source)?.let { source to it } }

/**
 * Captures 20 ms buffers. No audio effects are attached: noise suppression and echo cancellation
 * would remove the signal.
 */
internal class Microphone(
    private val audioManager: AudioManager,
    private val sampleRateHz: Int,
    private val clock: MonotonicClock,
    private val report: ((AudioDiagnostics) -> AudioDiagnostics) -> Unit,
) {
    suspend fun capture(onChunk: suspend (PcmChunk) -> Unit) {
        val unprocessed = audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val (source, record) = openFirst(microphoneCandidates(unprocessed), ::openRecord)
            ?: throw unavailable("No audio source could be opened")
        report { it.copy(microphoneSource = source, captureTimestamps = null, microphoneSilenced = null) }
        try {
            readLoop(record, onChunk)
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    // Reads without blocking: a blocking read on a stalled device could not be cancelled.
    private suspend fun readLoop(record: AudioRecord, onChunk: suspend (PcmChunk) -> Unit) {
        val captureClock = CaptureClock(sampleRateHz, framesToNanos(record.bufferSizeInFrames.toLong(), sampleRateHz))
        val scratch = AudioTimestamp()
        val chunkFrames = sampleRateHz / 50
        var chunk = FloatArray(chunkFrames)
        var filled = 0
        var deliveredFrames = 0L
        var chunks = 0L
        var lastDataAt = clock.nanos()
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = record.read(chunk, filled, chunkFrames - filled, AudioRecord.READ_NON_BLOCKING)
            val now = clock.nanos()
            when {
                read < 0 -> throw unavailable("AudioRecord.read returned $read")
                read == 0 -> {
                    if (now - lastDataAt > STALL_NANOS) throw unavailable("Microphone stalled")
                    delay(POLL_MS)
                    continue
                }
            }
            lastDataAt = now
            filled += read
            if (filled < chunkFrames) continue

            val timestamp = scratch
                .takeIf { record.getTimestamp(it, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS }
                ?.let { FrameTimestamp(it.framePosition, it.nanoTime) }
            if (chunks++ % CHUNKS_PER_REPORT == 1L) reportHealth(record, timestamp != null)
            deliveredFrames = captureClock.resyncStartFrame(deliveredFrames, chunkFrames, timestamp, now)
            onChunk(PcmChunk(chunk, captureClock.captureNanos(deliveredFrames, chunkFrames, timestamp, now)))
            deliveredFrames += chunkFrames
            chunk = FloatArray(chunkFrames) // The consumer keeps the old one.
            filled = 0
        }
    }

    private fun reportHealth(record: AudioRecord, hasTimestamp: Boolean) {
        val silenced = if (Build.VERSION.SDK_INT >= 29) record.activeRecordingConfiguration?.isClientSilenced else null
        report { it.copy(captureTimestamps = hasTimestamp, microphoneSilenced = silenced) }
    }

    @SuppressLint("MissingPermission") // Checked by the caller; revocation is still handled below.
    private fun openRecord(source: MicrophoneSource): AudioRecord? {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRateHz)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minimum = AudioRecord.getMinBufferSize(sampleRateHz, format.channelMask, format.encoding)
        if (minimum <= 0) return null
        val halfSecond = sampleRateHz / 2 * Float.SIZE_BYTES
        val record = try {
            AudioRecord.Builder()
                .setAudioSource(source.androidId)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum * 2, halfSecond))
                .build()
        } catch (e: SecurityException) {
            throw AudioProblemException(AudioProblem.MicrophonePermissionMissing, e)
        } catch (_: RuntimeException) {
            return null
        }
        val started = try {
            // A connected headset must not take over the microphone; prefer the bottom mic near the speaker.
            val builtInMics = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            (builtInMics.firstOrNull { Build.VERSION.SDK_INT >= 28 && it.address == "bottom" } ?: builtInMics.firstOrNull())
                ?.let { record.preferredDevice = it }
            record.startRecording()
            record.recordingState == AudioRecord.RECORDSTATE_RECORDING
        } catch (e: SecurityException) {
            record.release()
            throw AudioProblemException(AudioProblem.MicrophonePermissionMissing, e)
        } catch (_: RuntimeException) {
            false
        }
        if (started) return record
        record.release()
        return null
    }

    private val MicrophoneSource.androidId: Int
        get() = when (this) {
            MicrophoneSource.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
            MicrophoneSource.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            MicrophoneSource.MIC -> MediaRecorder.AudioSource.MIC
        }

    private fun unavailable(detail: String) = AudioProblemException(AudioProblem.MicrophoneUnavailable(detail))

    private companion object {
        const val POLL_MS = 5L
        const val STALL_NANOS = 2_000_000_000L
        const val CHUNKS_PER_REPORT = 50L
    }
}
