package io.github.aman0007.noctule.audio.internal

internal enum class OutputTransfer { STATIC, STREAM }
internal enum class OutputPerformance { LOW_LATENCY, NONE }
internal enum class OutputEncoding { PCM_FLOAT, PCM_16BIT }

internal data class OutputSpec(
    val transfer: OutputTransfer,
    val performance: OutputPerformance,
    val encoding: OutputEncoding,
) {
    val label: String get() = "$transfer/$performance/$encoding"
}

/**
 * Fallback order from lowest-latency static float to universal streaming PCM-16. Many Android
 * OEMs (notably Samsung) reject STATIC + LOW_LATENCY or PCM_FLOAT static tracks with
 * STATE_UNINITIALIZED even when AudioTrack.Builder.build() does not throw.
 */
internal fun outputCandidates(): List<OutputSpec> = listOf(
    OutputSpec(OutputTransfer.STATIC, OutputPerformance.LOW_LATENCY, OutputEncoding.PCM_FLOAT),
    OutputSpec(OutputTransfer.STATIC, OutputPerformance.NONE, OutputEncoding.PCM_FLOAT),
    OutputSpec(OutputTransfer.STATIC, OutputPerformance.NONE, OutputEncoding.PCM_16BIT),
    OutputSpec(OutputTransfer.STREAM, OutputPerformance.NONE, OutputEncoding.PCM_FLOAT),
    OutputSpec(OutputTransfer.STREAM, OutputPerformance.NONE, OutputEncoding.PCM_16BIT),
)

internal fun floatsToPcm16(src: FloatArray): ShortArray = ShortArray(src.size) { i ->
    val sample = src[i]
    if (sample.isNaN()) 0 else (sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
}
