package io.github.aman0007.noctule.android

import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlin.time.Duration.Companion.seconds

/** Keeps listening going when a phone call or another app takes the microphone away for a while. */
internal class Listening(source: PcmPort, private val preflight: () -> AudioProblem?) {
    private val _interruption = MutableStateFlow<AudioProblem?>(null)

    /** Why listening is waiting, or null. */
    val interruption: StateFlow<AudioProblem?> = _interruption.asStateFlow()

    /** Notices when the microphone works again. */
    val port: PcmPort = object : PcmPort by source {
        override val input: Flow<PcmChunk> = source.input.onEach { _interruption.value = null }
    }

    /**
     * Starts [flow] again whenever the microphone is taken away. Anything already wrong at the start,
     * such as a missing permission or headphones, still fails at once.
     */
    fun <T> resuming(flow: Flow<T>): Flow<T> = flow {
        val readyAtStart = preflight() == null
        emitAll(
            flow.retryWhen { cause, _ ->
                val problem = cause.audioProblem
                val passes = problem is AudioProblem.MicrophoneUnavailable ||
                    readyAtStart && problem is AudioProblem.AudioRouteBlocked
                if (passes) {
                    _interruption.value = problem
                    delay(RETRY_DELAY)
                }
                passes
            }.onCompletion { _interruption.value = null },
        )
    }

    private companion object {
        val RETRY_DELAY = 1.seconds
    }
}
