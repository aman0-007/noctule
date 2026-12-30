package io.github.aman0007.noctule.eeko

import kotlin.math.PI
import kotlin.math.cos

/** Measures how loud each note of the modem's band is, so that the screen shows the real sound. */
object Notes {
    /** ggwave's ultrasound slot: 96 notes, 46.875 Hz apart, from 15 kHz. Two notes share a row. */
    const val ROWS = 48
    private const val FIRST_HZ = 15_000.0
    private const val STEP_HZ = 46.875
    private const val RATE = 48_000.0
    private const val FRAME = 1_024

    /** Samples per column of notes in the BALANCED profile. */
    const val COLUMN = 6 * FRAME

    private val perNote = DoubleArray(ROWS * 2) { coefficient(it.toDouble()) }
    private val perRow = DoubleArray(ROWS) { coefficient(it * 2 + 0.5) }

    private fun coefficient(note: Double) = 2 * cos(2 * PI * (FIRST_HZ + note * STEP_HZ) / RATE)

    /** Quick look at a microphone chunk: its last samples, one measurement per row. */
    fun glance(pcm: FloatArray, length: Int): FloatArray {
        val window = minOf(length, FRAME / 2)
        return measure(pcm, length - window, window, perRow)
    }

    /** Power per row, where 1 is a full-scale tone. */
    fun measure(pcm: FloatArray, from: Int = 0, length: Int = pcm.size): FloatArray = measure(pcm, from, length, perNote)

    private fun measure(pcm: FloatArray, from: Int, length: Int, coefficients: DoubleArray): FloatArray {
        val rows = FloatArray(ROWS)
        if (length == 0) return rows
        val perRow = coefficients.size / ROWS
        val scale = 4.0 / (length.toDouble() * length)
        for (note in coefficients.indices) {
            val k = coefficients[note]
            var a = 0.0
            var b = 0.0
            for (i in from until from + length) {
                val next = pcm[i] + k * a - b
                b = a
                a = next
            }
            val power = ((a * a + b * b - k * a * b) * scale).toFloat()
            rows[note / perRow] = maxOf(rows[note / perRow], power)
        }
        return rows
    }

    /** One entry per column, scaled so that the loudest note in each is 1. */
    fun picture(pcm: FloatArray): List<FloatArray> = List(pcm.size / COLUMN) { column ->
        // The middle of a column, away from the fades at its edges.
        scaled(measure(pcm, column * COLUMN + 2 * FRAME, 2 * FRAME))
    }

    fun scaled(rows: FloatArray): FloatArray {
        val top = rows.max()
        return if (top <= 0f) rows else FloatArray(rows.size) { rows[it] / top }
    }
}
