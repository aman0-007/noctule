package io.github.aman0007.noctule.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import io.github.aman0007.noctule.audio.internal.AndroidBurstTrack
import io.github.aman0007.noctule.audio.internal.AndroidFocusControl
import io.github.aman0007.noctule.audio.internal.AndroidRouteSource
import io.github.aman0007.noctule.audio.internal.AndroidVolumeControl
import io.github.aman0007.noctule.audio.internal.BurstPlayer
import io.github.aman0007.noctule.audio.internal.Microphone
import io.github.aman0007.noctule.audio.internal.VolumeBooster
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.modem.ModemProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

public data class AudioConfig(
    val routePolicy: RoutePolicy = RoutePolicy.BlockOnHeadset,
    /** Media volume to raise to during a burst, from 0 to 1. Null leaves the volume alone. */
    val targetVolume: Float? = 0.8f,
    /**
     * Fail as soon as the microphone opens if [routePolicy] would block a burst. Set to false for
     * one-way listeners, which may wear earphones because they never play anything.
     */
    val needsSpeaker: Boolean = true,
    /** Band shown in [AndroidPcmPort.channel]. Does not affect sending or receiving. */
    val telemetryProfile: ModemProfile = ModemProfile.DEFAULT,
    /** Assumed time from mixer to speaker on devices that report no playback timestamps. */
    val fallbackOutputLatency: Duration = 100.milliseconds,
) {
    init {
        require(targetVolume == null || targetVolume in 0f..1f) { "targetVolume must be in 0..1" }
        require(fallbackOutputLatency.isFinite() && !fallbackOutputLatency.isNegative()) {
            "fallbackOutputLatency must be finite and non-negative"
        }
    }
}

public enum class MicrophoneSource { UNPROCESSED, VOICE_RECOGNITION, MIC }

/** What the hardware actually did. Fields are null until known. */
public data class AudioDiagnostics(
    val microphoneSource: MicrophoneSource? = null,
    /** False if the device gave no usable capture times, so they were estimated. */
    val captureTimestamps: Boolean? = null,
    /** True if Android is feeding us silence, for example in the background. Needs Android 10. */
    val microphoneSilenced: Boolean? = null,
    /** Mixer-to-speaker latency of the last completed burst. Null if the device reports none. */
    val outputLatency: Duration? = null,
    /** Where Android really sent the last completed burst. Null if it did not say. */
    val outputRoute: OutputDeviceType? = null,
    val completedBursts: Int = 0,
)

/**
 * [PcmPort] on `AudioRecord` and `AudioTrack`, at 48 kHz mono float. Use one per app and [close]
 * it when done so any deferred volume-restoration callback is unregistered.
 *
 * Failures are [AudioProblemException]s. `noctule-core` wraps them in `FailureReason.AudioUnavailable`,
 * from which [audioProblem] recovers the reason.
 */
public class AndroidPcmPort(context: Context, private val config: AudioConfig = AudioConfig()) : PcmPort, AutoCloseable {
    private val appContext = context.applicationContext
    private val audioManager = checkNotNull(appContext.getSystemService(AudioManager::class.java)) {
        "AudioManager system service unavailable"
    }
    private val clock = MonotonicClock.SYSTEM
    private val routes = AndroidRouteSource(appContext, audioManager)
    private val volumeControl = AndroidVolumeControl(audioManager, routes)
    private val _diagnostics = MutableStateFlow(AudioDiagnostics())
    private val _channel = MutableStateFlow<ChannelState?>(null)
    private val capturing = Mutex()

    private val player = BurstPlayer(
        sampleRateHz = SAMPLE_RATE_HZ,
        policy = config.routePolicy,
        fallbackLatencyNanos = config.fallbackOutputLatency.inWholeNanoseconds,
        routes = routes,
        focus = AndroidFocusControl(audioManager),
        volume = VolumeBooster(volumeControl, config.targetVolume),
        volumeControl = volumeControl,
        clock = clock,
        onDrained = { latency, route ->
            _diagnostics.update {
                it.copy(
                    outputLatency = latency?.let { nanos -> (nanos / 1_000_000).milliseconds },
                    outputRoute = route,
                    completedBursts = it.completedBursts + 1,
                )
            }
        },
        createTrack = { pcm ->
            AndroidBurstTrack(pcm, routes.speaker().takeIf { config.routePolicy == RoutePolicy.ForceSpeaker })
        },
    )

    public val diagnostics: StateFlow<AudioDiagnostics> = _diagnostics.asStateFlow()

    /**
     * What the microphone hears in the modem's band, for UI feedback. Updates while [input] is
     * collected and observed, and pauses during our own bursts and their echo tail.
     */
    public val channel: StateFlow<ChannelState?> = _channel.asStateFlow()

    /** The connected headset, or null. Emits at once and then on each change. */
    public val headset: Flow<OutputDeviceType?> =
        routes.changes().map { RouteGuard.headsetIn(routes.mediaOutputs()) }.distinctUntilChanged()

    /** Checks permission and routing without touching the hardware. Null means ready. */
    public fun preflight(): AudioProblem? = when {
        appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
            AudioProblem.MicrophonePermissionMissing
        config.needsSpeaker -> RouteGuard.beforePlayback(config.routePolicy, routes.mediaOutputs())
        else -> null
    }

    override val input: Flow<PcmChunk> = flow {
        check(capturing.tryLock()) { "Microphone is already being captured" }
        try {
            preflight()?.let { throw AudioProblemException(it) }
            val sensor = UltrasonicChannelSensor(SensorConfig.forProfile(config.telemetryProfile))
            val microphone = Microphone(audioManager, SAMPLE_RATE_HZ, clock) { change -> _diagnostics.update(change) }
            microphone.capture { chunk ->
                if (_channel.subscriptionCount.value > 0 && !player.isPlayingOrCoolingDown(ECHO_COOLDOWN_NANOS)) {
                    _channel.value = sensor.process(chunk.samples, chunk.length)
                }
                emit(chunk)
            }
        } finally {
            _channel.value = null
            capturing.unlock()
        }
    }.buffer(Channel.RENDEZVOUS).flowOn(Dispatchers.Default)

    override suspend fun play(pcm: FloatArray): Unit = player.play(pcm)

    override suspend fun stop(): Unit = player.stop()

    override fun close(): Unit = player.close()

    internal companion object {
        const val SAMPLE_RATE_HZ = 48_000
        const val ECHO_COOLDOWN_NANOS = 120_000_000L
    }
}
