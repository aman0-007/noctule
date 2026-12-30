package io.github.aman0007.noctule.core.fakes

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmChunk
import io.github.aman0007.noctule.core.audio.PcmPort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.yield
import kotlin.math.abs

/** A shared room in virtual time. Every port hears every transmission, including its own echo. */
class FakeAir(private val scheduler: TestCoroutineScheduler) {
    class Burst(val source: FakePort, val startMs: Long, val samples: FloatArray, var endMs: Long)

    val bursts = mutableListOf<Burst>()
    val clock = MonotonicClock { scheduler.currentTime * 1_000_000 }

    /** Changes a burst before it is heard. Return null to lose it. Arguments: index, samples. */
    var channel: (Int, FloatArray) -> FloatArray? = { _, samples -> samples }

    /** Loud noise during these times. */
    val noiseMs = mutableListOf<LongRange>()

    val now get() = scheduler.currentTime

    fun port() = FakePort(this)

    fun sensor() = object : ChannelSensor {
        override fun process(pcm: FloatArray, length: Int): ChannelState {
            val busy = (0 until length).any { abs(pcm[it]) > 0.1f }
            return ChannelState(busy, if (busy) -20f else -80f, if (busy) 60f else 0f)
        }
    }

    fun mix(listener: FakePort, fromMs: Long): FloatArray {
        val out = FloatArray(CHUNK_MS * SAMPLES_PER_MS)
        for (burst in bursts) {
            val delayMs = if (burst.source === listener) listener.echoDelayMs else 0
            val offset = ((fromMs - burst.startMs - delayMs) * SAMPLES_PER_MS).toInt()
            val audible = ((burst.endMs - burst.startMs) * SAMPLES_PER_MS).toInt().coerceAtMost(burst.samples.size)
            for (i in out.indices) if (offset + i in 0 until audible) out[i] += burst.samples[offset + i]
        }
        for (i in out.indices) if (noiseMs.any { fromMs + i / SAMPLES_PER_MS in it }) out[i] += 7.5f
        return out
    }

    companion object {
        const val CHUNK_MS = 20
    }
}

class FakePort(private val air: FakeAir) : PcmPort {
    var echoDelayMs = 60L
    var outputLatencyMs = 40L
    var inputLatencyMs = 0L
    var stopDurationMs = 5L
    var playFailure: Exception? = null
    var micFailureAtMs = Long.MAX_VALUE
    var micSilentlyDead = false

    var playing = false
        private set
    var stopCount = 0
        private set
    var openMics = 0
        private set
    var stopCompleted = 0
        private set

    override val input: Flow<PcmChunk> = flow {
        check(openMics == 0) { "Microphone is already being captured" } // As on Android.
        openMics++
        try {
            if (micSilentlyDead) kotlinx.coroutines.awaitCancellation()
            var captureMs = air.now
            while (true) {
                delay(captureMs + FakeAir.CHUNK_MS + inputLatencyMs - air.now)
                if (air.now >= micFailureAtMs) throw java.io.IOException("AudioRecord died")
                emit(PcmChunk(air.mix(this@FakePort, captureMs), captureMs * 1_000_000))
                captureMs += FakeAir.CHUNK_MS
            }
        } finally {
            openMics--
        }
    }

    /** Volume of each burst. Not applied to the samples, whose exact levels carry the fake frames. */
    val volumes = mutableListOf<Float>()

    override suspend fun play(pcm: FloatArray, volume: Float) {
        volumes += volume
        play(pcm)
    }

    override suspend fun play(pcm: FloatArray) {
        playFailure?.let { throw it }
        val durationMs = (pcm.size / SAMPLES_PER_MS).toLong()
        val startMs = air.now + outputLatencyMs
        val heard = air.channel(air.bursts.size, pcm.copyOf()) ?: FloatArray(pcm.size)
        val burst = FakeAir.Burst(this, startMs, heard, startMs + durationMs)
        air.bursts += burst
        playing = true
        try {
            delay(outputLatencyMs + durationMs)
        } finally {
            burst.endMs = minOf(burst.endMs, air.now)
        }
    }

    override suspend fun stop() {
        stopCount++
        yield() // Throws if the caller did not make cleanup non-cancellable.
        delay(stopDurationMs)
        playing = false
        stopCompleted++
    }
}
