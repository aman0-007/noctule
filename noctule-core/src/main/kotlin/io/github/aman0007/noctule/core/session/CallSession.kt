package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.audio.MonotonicClock
import io.github.aman0007.noctule.core.audio.NoctuleAudioException
import io.github.aman0007.noctule.core.audio.PcmPort
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.internal.HalfDuplexLink
import io.github.aman0007.noctule.core.internal.nextFrames
import io.github.aman0007.noctule.core.modem.AcousticModem
import io.github.aman0007.noctule.core.modem.DecoderConfig
import io.github.aman0007.noctule.core.modem.ModemException
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.CallBody
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameClass
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.HelloBody
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** A phone that stays silent until a [GateSession] calls it, and then presents its token. */
public class CallSession(
    private val modem: AcousticModem,
    private val port: PcmPort,
    private val authenticator: FrameAuthenticator,
    private val timing: LinkTiming = LinkTiming(),
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val random: Random = Random.Default,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val waiting = Mutex()

    /**
     * Waits up to [waitFor] to be called, and suspends until the gate has decided. Ends in
     * [FailureReason.AckTimeout] with 0 attempts if no gate called, or with the number of times the
     * token was played. Audio and modem failures are returned, not thrown.
     *
     * @param newToken called once, right before the token is first played, so that it is fresh
     * @param profile the gate's profile. Its slower fallback is heard too.
     */
    public suspend fun answer(
        domainId: Int,
        subjectId: Long,
        waitFor: Duration = 2.minutes,
        profile: ModemProfile = ModemProfile.DEFAULT,
        onState: (SessionState) -> Unit = {},
        newToken: () -> Frame,
    ): SessionState.Terminal {
        require(profile in modem.capabilities.profiles) { "Modem does not support $profile" }
        require(waitFor.isFinite() && waitFor.isPositive()) { "waitFor must be finite and positive" }
        check(waiting.tryLock()) { "Already waiting for a call" }
        try {
            return withContext(dispatcher) { run(domainId, subjectId, waitFor, profile, onState, newToken) }
        } finally {
            waiting.unlock()
        }
    }

    private suspend fun run(
        domainId: Int,
        subjectId: Long,
        waitFor: Duration,
        profile: ModemProfile,
        onState: (SessionState) -> Unit,
        newToken: () -> Frame,
    ): SessionState.Terminal = try {
        var attempts = 0
        val token by lazy(LazyThreadSafetyMode.NONE, newToken)
        val status = withTimeoutOrNull(waitFor) {
            HalfDuplexLink.use(port, clock, timing.selfEchoTail) { link ->
                val listenFor = profile.withSlower intersect modem.capabilities.profiles
                modem.openDecoder(DecoderConfig(listenFor, setOf(FrameClass.SHORT))).use { decoder ->
                    suspend fun play(frame: Frame, profile: ModemProfile, after: Duration) {
                        val pcm = modem.encode(frame.encode(), profile)
                        delay(timing.ackTurnaround + after)
                        link.transmit(pcm)
                        decoder.reset()
                    }
                    onState(SessionState.Sensing(1))
                    var status: AckStatus? = null
                    while (status == null) {
                        for ((frame, heardProfile) in nextFrames(link, decoder)) {
                            if (frame.domainId != domainId) continue
                            if (frame.type == FrameType.ACK) {
                                if (attempts > 0) status = status ?: authenticator.verifyAck(token, frame)
                                continue
                            }
                            val call = if (frame.type == FrameType.CALL) CallBody.parse(frame) ?: continue else continue
                            if (call.turns > 0) {
                                val turn = random.nextInt(call.turns)
                                val after = GateSession.turnLength(modem, heardProfile) * turn
                                play(HelloBody(subjectId).toFrame(domainId), heardProfile, after)
                            } else if (call.subjectId == subjectId) {
                                attempts++
                                onState(SessionState.Transmitting(attempts))
                                play(token, heardProfile, after = Duration.ZERO)
                                onState(SessionState.AwaitingAck(attempts))
                            }
                        }
                    }
                    status
                }
            }
        }
        when (status) {
            null -> SessionState.Failed(FailureReason.AckTimeout(attempts))
            AckStatus.VERIFIED -> SessionState.Verified
            else -> SessionState.Failed(FailureReason.Rejected(status))
        }
    } catch (e: NoctuleAudioException) {
        SessionState.Failed(FailureReason.AudioUnavailable(e))
    } catch (e: ModemException) {
        SessionState.Failed(FailureReason.ModemError(e))
    }.also(onState)
}
