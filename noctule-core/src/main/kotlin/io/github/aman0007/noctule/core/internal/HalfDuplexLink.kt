package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.SelectClause1
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/**
 * Gives one coroutine sequential access to the microphone and speaker.
 *
 * The microphone keeps running during playback. Self-echo is removed by capture time rather than
 * arrival time, so audio that was recorded during a burst but delivered late is still discarded.
 */
internal class HalfDuplexLink private constructor(
    private val port: PcmPort,
    private val clock: MonotonicClock,
    selfEchoTail: Duration,
) {
    init {
        require(selfEchoTail.isFinite() && !selfEchoTail.isNegative()) {
            "selfEchoTail must be finite and non-negative"
        }
    }

    internal class ReceivedChunk(val chunk: PcmChunk, val discontinuous: Boolean)

    private val tailNanos = selfEchoTail.inWholeNanoseconds
    private val dropped = AtomicBoolean(false)
    private val chunks = Channel<PcmChunk>(
        capacity = BUFFERED_CHUNKS,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { dropped.set(true) },
    )
    private var deafUntil: Long? = null

    /** Raw select clause for callers multiplexing audio with other signals; filter via [filterClean]. */
    val onRawReceive: SelectClause1<PcmChunk> get() = chunks.onReceive

    /** Returns null if [chunk] falls inside our own transmission's self-echo tail. */
    fun filterClean(chunk: PcmChunk): ReceivedChunk? {
        val limit = deafUntil
        // Subtract rather than compare: nanoTime may be negative or wrap.
        return if (limit == null || chunk.captureNanos - limit >= 0) {
            ReceivedChunk(chunk, dropped.getAndSet(false))
        } else {
            null
        }
    }

    /** Next chunk not contaminated by our own transmission. */
    suspend fun receive(): PcmChunk = receiveTracked().chunk

    /** Next clean chunk along with whether older chunks were dropped since the previous delivery. */
    suspend fun receiveTracked(): ReceivedChunk {
        while (true) {
            // A buffered receive() does not check for cancellation by itself.
            currentCoroutineContext().ensureActive()
            filterClean(chunks.receive())?.let { return it }
        }
    }

    /** Plays [pcm]. [PcmPort.stop] always runs, even if playback fails or is cancelled. */
    suspend fun transmit(pcm: FloatArray, volume: Float = 1f) {
        var failure: Throwable? = null
        try {
            port.play(pcm, volume)
        } catch (t: Throwable) {
            failure = t
        }
        // Counted from the end of the sound, so that slow cleanup does not eat into the ACK window.
        // Set conservatively even on failure/cancellation because audio may have played mid-burst.
        deafUntil = clock.nanos() + tailNanos
        try {
            withContext(NonCancellable) { port.stop() }
        } catch (t: Throwable) {
            failure?.addSuppressed(t) ?: run { failure = t }
        }
        when (val f = failure) {
            null -> Unit
            is CancellationException, is Error -> throw f
            else -> throw NoctuleAudioException("Playback failed", f)
        }
    }

    private suspend fun pumpMicrophone() {
        try {
            port.input.collect { chunks.trySend(it) }
            chunks.close(NoctuleAudioException("Microphone stream ended"))
        } catch (e: CancellationException) {
            chunks.close(NoctuleAudioException("Microphone stream was cancelled", e))
            throw e
        } catch (e: Exception) {
            chunks.close(NoctuleAudioException("Microphone failed", e))
        }
    }

    companion object {
        /** About 2.7 s at 1024 samples and 48 kHz. */
        private const val BUFFERED_CHUNKS = 128

        /** Opens the microphone for [block]. It is fully closed again before this returns. */
        suspend fun <T> use(
            port: PcmPort,
            clock: MonotonicClock,
            selfEchoTail: Duration,
            block: suspend (HalfDuplexLink) -> T,
        ): T = coroutineScope {
            val link = HalfDuplexLink(port, clock, selfEchoTail)
            val microphone = launch { link.pumpMicrophone() }
            try {
                block(link)
            } finally {
                microphone.cancel()
            }
        }
    }
}
