package dev.sonicsdk.bench

import android.os.SystemClock
import dev.sonicsdk.core.audio.PcmPort

/** Times playback of the port it wraps. */
class MeasuredPort(private val port: PcmPort, private val log: (String) -> Unit) : PcmPort by port {
    /** When the first burst since this was last set to null started, in `elapsedRealtime`. */
    @Volatile
    var firstBurstAt: Long? = null
        set(value) {
            field = value
            if (value == null) bursts = 0
        }

    @Volatile
    var bursts = 0
        private set

    override suspend fun play(pcm: FloatArray) {
        val startedAt = SystemClock.elapsedRealtime()
        if (firstBurstAt == null) firstBurstAt = startedAt
        bursts++
        port.play(pcm)
        val took = SystemClock.elapsedRealtime() - startedAt
        val audio = pcm.size / 48
        log("Burst $audio ms, play() took $took ms (start and drain ${took - audio} ms)")
    }

    override suspend fun stop() {
        val startedAt = SystemClock.elapsedRealtime()
        port.stop()
        log("Volume and focus restored in ${SystemClock.elapsedRealtime() - startedAt} ms")
    }
}
