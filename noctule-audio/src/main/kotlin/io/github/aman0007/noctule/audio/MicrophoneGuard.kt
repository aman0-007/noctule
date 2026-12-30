package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps listening going when a phone call or another app takes the microphone away for a while. Give
 * [port] to the sessions, and wrap their listening flows in [resuming].
 *
 * @param silenced whether Android delivers silence instead of the microphone, as Android 10 and later
 *   do while another app has it
 */
public class MicrophoneGuard(
    source: PcmPort,
    silenced: Flow<Boolean>,
    private val preflight: () -> AudioProblem?,
) {
    public constructor(port: AndroidPcmPort) :
        this(port, port.diagnostics.map { it.microphoneSilenced == true }, port::preflight)

    private val lost = MutableStateFlow<AudioProblem?>(null)

    /** Why listening is on hold, or null while it works. Show [AudioProblem.advice]. */
    public val interruption: Flow<AudioProblem?> = combine(lost, silenced) { problem, silent ->
        problem ?: AudioProblem.MicrophoneUnavailable("Silenced by Android").takeIf { silent }
    }.distinctUntilChanged()

    /** The guarded port, which notices when the microphone works again. */
    public val port: PcmPort = object : PcmPort by source {
        override val input: Flow<PcmChunk> = source.input.onEach { lost.value = null }
    }

    /**
     * Starts [flow] again whenever the microphone is taken away. Anything already wrong at the start,
     * such as a missing permission or headphones, still fails at once.
     */
    public fun <T> resuming(flow: Flow<T>): Flow<T> = flow {
        val readyAtStart = preflight() == null
        emitAll(
            flow.retryWhen { cause, _ ->
                val problem = cause.audioProblem
                val passes = problem is AudioProblem.MicrophoneUnavailable ||
                    readyAtStart && problem is AudioProblem.AudioRouteBlocked
                if (passes) {
                    lost.value = problem
                    delay(RETRY_DELAY)
                }
                passes
            }.onCompletion { lost.value = null },
        )
    }

    private companion object {
        val RETRY_DELAY = 1.seconds
    }
}
