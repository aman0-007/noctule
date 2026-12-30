package io.github.aman0007.noctule.audio

import io.github.aman0007.noctule.audio.internal.OutputEncoding
import io.github.aman0007.noctule.audio.internal.OutputPerformance
import io.github.aman0007.noctule.audio.internal.OutputTransfer
import io.github.aman0007.noctule.audio.internal.floatsToPcm16
import io.github.aman0007.noctule.audio.internal.outputCandidates
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AndroidOutputFallbackTest {
    @Test
    fun `fallback ladder prefers static low-latency float and ends on streaming pcm16`() {
        val candidates = outputCandidates()
        assertEquals(5, candidates.size)
        assertEquals(OutputTransfer.STATIC, candidates.first().transfer)
        assertEquals(OutputPerformance.LOW_LATENCY, candidates.first().performance)
        assertEquals(OutputEncoding.PCM_FLOAT, candidates.first().encoding)

        assertEquals(OutputTransfer.STREAM, candidates.last().transfer)
        assertEquals(OutputPerformance.NONE, candidates.last().performance)
        assertEquals(OutputEncoding.PCM_16BIT, candidates.last().encoding)
        assertTrue(candidates.any { it.transfer == OutputTransfer.STATIC && it.performance == OutputPerformance.NONE })
    }

    @Test
    fun `floatsToPcm16 clamps out-of-range values and maps NaN to zero`() {
        val out = floatsToPcm16(floatArrayOf(0f, 1f, -1f, 2f, -2f, Float.NaN, 0.5f))
        assertEquals(0, out[0].toInt())
        assertEquals(Short.MAX_VALUE.toInt(), out[1].toInt())
        assertEquals((-Short.MAX_VALUE).toInt(), out[2].toInt())
        assertEquals(Short.MAX_VALUE.toInt(), out[3].toInt())
        assertEquals((-Short.MAX_VALUE).toInt(), out[4].toInt())
        assertEquals(0, out[5].toInt())
        assertEquals((0.5f * Short.MAX_VALUE).toInt(), out[6].toInt())
    }
}
