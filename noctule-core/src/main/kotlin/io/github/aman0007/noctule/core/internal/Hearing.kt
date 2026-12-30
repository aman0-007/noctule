package io.github.aman0007.noctule.core.internal

import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameDecodeResult

internal data class HeardFrame(val frame: Frame, val profile: ModemProfile)

/** Waits for one microphone buffer and returns the valid frames that it completes, often none. */
internal suspend fun nextFrames(link: HalfDuplexLink, decoder: AcousticModem.Decoder): List<HeardFrame> {
    val received = link.receiveTracked()
    if (received.discontinuous) decoder.reset()
    return decoder.decode(received.chunk.samples, received.chunk.length)
        .mapNotNull { raw ->
            (Frame.decode(raw.bytes) as? FrameDecodeResult.Valid)?.let { HeardFrame(it.frame, raw.profile) }
        }
        .distinctBy { it.frame }
}
