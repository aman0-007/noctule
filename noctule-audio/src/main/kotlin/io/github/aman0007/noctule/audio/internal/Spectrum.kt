package io.github.aman0007.noctule.audio.internal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Hann-windowed power spectrum of [SIZE] real samples. Reuses its buffers; not thread-safe. */
internal class Spectrum {
    private val window = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / SIZE) }
    private val cosines = DoubleArray(SIZE / 2) { cos(2 * PI * it / SIZE) }
    private val sines = DoubleArray(SIZE / 2) { sin(2 * PI * it / SIZE) }
    private val re = DoubleArray(SIZE)
    private val im = DoubleArray(SIZE)

    // One-sided, scaled so that summing all bins gives the mean square of the input.
    private val scale = 2.0 / (SIZE * window.sumOf { it * it })

    fun load(samples: FloatArray) {
        for (i in 0 until SIZE) {
            re[Integer.reverse(i) ushr (32 - LOG2_SIZE)] = samples[i] * window[i]
            im[i] = 0.0
        }
        var half = 1
        while (half < SIZE) {
            val stride = SIZE / (2 * half)
            for (start in 0 until SIZE step 2 * half) {
                for (k in 0 until half) {
                    val a = start + k
                    val b = a + half
                    val wr = cosines[k * stride]
                    val wi = -sines[k * stride]
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
            }
            half *= 2
        }
    }

    fun power(bins: IntRange): Double {
        var sum = 0.0
        for (k in bins) sum += re[k] * re[k] + im[k] * im[k]
        return sum * scale
    }

    /**
     * Shares of the energy in [bins], from 0 to 1, that sit in the loudest tone and in the next loudest.
     * A tone fills one bin and its two neighbours.
     */
    fun toneShares(bins: IntRange): Pair<Double, Double> {
        val total = power(bins)
        if (total <= 0.0) return 0.0 to 0.0
        val first = toneAt(loudest(bins) { true }, bins)
        val second = toneAt(loudest(bins) { it !in first }, bins)
        return power(first) / total to second.filter { it !in first }.sumOf { power(it..it) } / total
    }

    private inline fun loudest(bins: IntRange, allowed: (Int) -> Boolean) =
        bins.filter(allowed).maxBy { re[it] * re[it] + im[it] * im[it] }

    private fun toneAt(bin: Int, bins: IntRange) = maxOf(bins.first, bin - 1)..minOf(bins.last, bin + 1)

    companion object {
        const val SIZE = 1024
        private const val LOG2_SIZE = 10
    }
}
