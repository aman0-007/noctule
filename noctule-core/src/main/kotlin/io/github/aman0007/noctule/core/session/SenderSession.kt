package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.ChannelSensor
import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.ListenBeforeTalk
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameDecodeResult
import io.github.aman0007.noctule.core.wire.FrameType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Presents a token, for example a rider's phone at a validator. Handles one [send] at a time. */
public class SenderSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    sensor: ChannelSensor,
    private val authenticator: FrameAuthenticator,
    config: SessionConfig = SessionConfig(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private class PendingConfirmation(val token: Frame) {
        val status = CompletableDeferred<AckStatus>()
    }

    private val timing = config.timing
    private val listenBeforeTalk =
        ListenBeforeTalk(sensor, config, modem.capabilities.sampleRateHz, random)
    private val sending = Mutex()
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)

    @Volatile
    private var pending: PendingConfirmation? = null

    /** Keeps the last terminal state until the next [send]. Returns to Idle if a send is cancelled. */
    public val state: StateFlow<SessionState> = _state.asStateFlow()

    /**
     * Sends [token] and suspends until the outcome is known. Cancelling stops playback and closes
     * the microphone before this returns. Audio and modem failures are returned, not thrown.
     *
     * @throws IllegalStateException if another send is in progress
     */
    public suspend fun send(
        token: Frame,
        ackMode: AckMode = AckMode.AcousticOffline(),
        profile: ModemProfile = ModemProfile.DEFAULT,
    ): SessionState.Terminal {
        require(token.type == FrameType.TOKEN) { "Only TOKEN frames can be sent: ${token.type}" }
        require(profile in modem.capabilities.profiles) { "Modem does not support $profile" }
        if (ackMode is AckMode.AcousticOffline) {
            val minimum = timing.ackTurnaround + modem.capabilities.airtime(FrameClass.SHORT, profile)
            require(ackMode.window > minimum) { "ACK window must exceed $minimum for $profile" }
        }
        check(sending.tryLock()) { "A send is already in progress" }
        var outcome: SessionState = _state.value
        try {
            return withContext(dispatcher) { run(token, ackMode, profile) }.also { outcome = it }
        } catch (e: CancellationException) {
            outcome = SessionState.Idle
            throw e
        } catch (t: Throwable) {
            outcome = _state.value
            throw t
        } finally {
            pending = null
            _state.value = outcome
            sending.unlock()
        }
    }

    /**
     * Reports the outcome of [token] in [AckMode.ExternalCallback] mode. Safe from any thread.
     * Returns false if that token is not in flight or was already confirmed.
     */
    public fun confirmExternally(token: Frame, status: AckStatus): Boolean {
        val current = pending ?: return false
        return current.token == token && current.status.complete(status)
    }

    private suspend fun run(token: Frame, ackMode: AckMode, profile: ModemProfile): SessionState.Terminal =
        try {
            val pcm = modem.encode(token.encode(), profile)
            HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
                when (ackMode) {
                    AckMode.None ->
                        if (transmit(link, pcm, attempt = 1)) SessionState.Sent else CHANNEL_BUSY
                    is AckMode.ExternalCallback -> sendOneWay(link, token, pcm, ackMode)
                    is AckMode.AcousticOffline -> sendWithAck(link, token, pcm, profile, ackMode)
                }
            }
        } catch (e: NoctuleAudioException) {
            SessionState.Failed(FailureReason.AudioUnavailable(e))
        } catch (e: ModemException) {
            SessionState.Failed(FailureReason.ModemError(e))
        }

    private suspend fun sendOneWay(
        link: HalfDuplexLink,
        token: Frame,
        pcm: FloatArray,
        mode: AckMode.ExternalCallback,
    ): SessionState.Terminal {
        val confirmation = PendingConfirmation(token)
        // Registered once the channel is clear, right before playback, so confirmations cannot arrive
        // before anything is transmitted yet can still arrive before the burst finishes playing.
        if (!transmit(link, pcm, attempt = 1, beforePlay = { pending = confirmation })) return CHANNEL_BUSY
        _state.value = SessionState.AwaitingAck(1)
        val status = withTimeoutOrNull(mode.timeout) { confirmation.status.await() }
        return status?.toTerminal() ?: SessionState.Failed(FailureReason.AckTimeout(1))
    }

    private suspend fun sendWithAck(
        link: HalfDuplexLink,
        token: Frame,
        pcm: FloatArray,
        profile: ModemProfile,
        mode: AckMode.AcousticOffline,
    ): SessionState.Terminal =
        modem.openDecoder(DecoderConfig(setOf(profile), setOf(FrameClass.SHORT))).use { decoder ->
            for (attempt in 1..mode.maxAttempts) {
                // Every attempt plays the same samples, so the nonce never changes between retries.
                if (!transmit(link, pcm, attempt)) {
                    return@use if (attempt == 1) CHANNEL_BUSY
                    else SessionState.Failed(FailureReason.AckTimeout(attempt - 1))
                }
                _state.value = SessionState.AwaitingAck(attempt)
                decoder.reset()
                val status = withTimeoutOrNull(mode.window) { awaitAck(link, decoder, token) }
                if (status != null) return@use status.toTerminal()
            }
            SessionState.Failed(FailureReason.AckTimeout(mode.maxAttempts))
        }

    private suspend fun transmit(
        link: HalfDuplexLink,
        pcm: FloatArray,
        attempt: Int,
        beforePlay: () -> Unit = {},
    ): Boolean {
        _state.value = SessionState.Sensing(attempt)
        if (!listenBeforeTalk.awaitFreeChannel(link, attempt)) return false
        beforePlay()
        _state.value = SessionState.Transmitting(attempt)
        link.transmit(pcm)
        return true
    }

    private suspend fun awaitAck(link: HalfDuplexLink, decoder: AcousticModem.Decoder, token: Frame): AckStatus {
        while (true) {
            val received = link.receiveTracked()
            if (received.discontinuous) decoder.reset()
            for (raw in decoder.decode(received.chunk.samples, received.chunk.length)) {
                val ack = (Frame.decode(raw.bytes) as? FrameDecodeResult.Valid)?.frame ?: continue
                if (ack.type != FrameType.ACK || ack.domainId != token.domainId) continue
                // Null means an ACK for someone else or a forgery. Either way, keep listening.
                authenticator.verifyAck(token, ack)?.let { return it }
            }
        }
    }

    private fun AckStatus.toTerminal(): SessionState.Terminal =
        if (this == AckStatus.VERIFIED) SessionState.Verified
        else SessionState.Failed(FailureReason.Rejected(this))

    private companion object {
        val CHANNEL_BUSY = SessionState.Failed(FailureReason.ChannelBusy)
    }
}
