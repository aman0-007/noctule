package io.github.aman0007.noctule.eeko

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aman0007.noctule.audio.AndroidPcmPort
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.AudioProblemException
import io.github.aman0007.noctule.audio.MicrophoneGuard
import io.github.aman0007.noctule.audio.UltrasonicChannelSensor
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.modem.AcousticModem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** The SDK's modem, speaker and microphone, plus a look at the sound for the pictures. */
class Radio(
    val modem: AcousticModem,
    private val guard: MicrophoneGuard,
    val preflight: () -> AudioProblem?,
    val newSensor: () -> ChannelSensor = { UltrasonicChannelSensor() },
    val clock: MonotonicClock = MonotonicClock.SYSTEM,
    val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    constructor(modem: AcousticModem, port: AndroidPcmPort) : this(modem, MicrophoneGuard(port), port::preflight)

    val interruption: Flow<AudioProblem?> = guard.interruption
    private val _sound = MutableSharedFlow<PcmChunk>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** What the microphone hears while a session is using it, without this phone's own sounds. */
    val sound: Flow<PcmChunk> = _sound

    @Volatile private var ownSoundUntil = Long.MIN_VALUE

    /** For the SDK's sessions. */
    val port: PcmPort = object : PcmPort by guard.port {
        override val input = guard.port.input.onEach { if (clock.nanos() > ownSoundUntil) _sound.tryEmit(it) }

        override suspend fun play(pcm: FloatArray, volume: Float) {
            ownSoundUntil = Long.MAX_VALUE
            try {
                guard.port.play(pcm, volume)
            } finally {
                ownSoundUntil = clock.nanos() + ECHO_NANOS
            }
        }
    }

    /** Listens again by itself after a phone call. */
    fun <T> resuming(flow: Flow<T>): Flow<T> = guard.resuming(flow)

    private companion object {
        const val ECHO_NANOS = 400_000_000L
    }
}

/** Runs one thing at a time, because there is only one microphone, and keeps what went wrong. */
class Stage(private val scope: CoroutineScope, private val radio: Radio) {
    var problem by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    /** Ends whatever is running and starts [block]. */
    fun start(needsSound: Boolean = true, block: suspend CoroutineScope.() -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            problem = null
            try {
                if (needsSound) radio.preflight()?.let { throw AudioProblemException(it) }
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.audioProblem?.advice ?: "Something went wrong: ${e.message}"
            }
        }
    }

    fun clearProblem() {
        problem = null
    }
}
