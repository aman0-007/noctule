package io.github.aman0007.noctule.audio.internal

import kotlin.math.ceil

/** Media volume in the system's integer steps. The setter may throw [SecurityException]. */
internal interface VolumeControl {
    val isFixed: Boolean
    val max: Int
    var current: Int

    /** Android keeps one volume per output device, and [current] acts on the active one. */
    val actsOnSpeaker: Boolean
}

/** Raises media volume for a burst and puts it back. Never lowers it, and never throws. */
internal class VolumeBooster(private val control: VolumeControl, private val targetFraction: Float?) {
    private var original: Int? = null

    @Synchronized
    fun raise() {
        if (targetFraction == null || control.isFixed || !control.actsOnSpeaker) return
        val before = control.current
        val target = ceil(control.max * targetFraction).toInt()
        if (before >= target) return
        try {
            control.current = target
            // If an earlier restore is still pending, that older value is the one the user chose.
            if (original == null) original = before
        } catch (_: SecurityException) {
            // Do Not Disturb or a device policy. Playing at the current volume may still work.
        }
    }

    /**
     * Returns false if the volume could not be restored yet and this should be retried: a headset
     * connected during the burst, so setting the volume now would change the headset's instead.
     */
    @Synchronized
    fun restore(): Boolean {
        val value = original ?: return true
        if (!control.actsOnSpeaker) return false
        return try {
            control.current = value
            original = null
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
