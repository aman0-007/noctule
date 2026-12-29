package dev.sonicsdk.demo

import android.content.Context
import dev.sonicsdk.audio.AndroidPcmPort
import dev.sonicsdk.audio.AudioConfig
import dev.sonicsdk.audio.AudioDiagnostics
import dev.sonicsdk.audio.SensorConfig
import dev.sonicsdk.audio.UltrasonicChannelSensor
import dev.sonicsdk.audio.audioProblem
import dev.sonicsdk.auth.IssuerKey
import dev.sonicsdk.auth.IssuerKeyRing
import dev.sonicsdk.auth.RedemptionPolicy
import dev.sonicsdk.auth.RoomReplayStore
import dev.sonicsdk.auth.TokenPurpose
import dev.sonicsdk.auth.TokenSigner
import dev.sonicsdk.auth.TokenVerifier
import dev.sonicsdk.auth.VerifierConfig
import dev.sonicsdk.core.audio.ChannelState
import dev.sonicsdk.core.modem.ModemProfile
import dev.sonicsdk.core.session.AckMode
import dev.sonicsdk.core.session.ChallengeEvent
import dev.sonicsdk.core.session.ChallengeFailureReason
import dev.sonicsdk.core.session.ChallengeOutcome
import dev.sonicsdk.core.session.ChallengeResponderConfig
import dev.sonicsdk.core.session.ChallengeResponderSession
import dev.sonicsdk.core.session.ChallengeSenderConfig
import dev.sonicsdk.core.session.ChallengeSenderSession
import dev.sonicsdk.core.session.FailureReason
import dev.sonicsdk.core.session.ResponderConfig
import dev.sonicsdk.core.session.ResponderEvent
import dev.sonicsdk.core.session.ResponderSession
import dev.sonicsdk.core.session.SenderSession
import dev.sonicsdk.core.session.SessionState
import dev.sonicsdk.modem.ggwave.GgwaveModem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal enum class DemoFlow(val label: String) {
    STANDARD("Standard (TOKEN → ACK)"),
    CHALLENGE("Challenge-Response"),
    BROADCAST("Broadcast (One-way)"),
}

/**
 * Wires all four Sonic SDK modules together using a fixed, clearly-marked DEMO issuer key so
 * two phones running this APK can test offline proximity verification immediately.
 */
internal class DemoController(
    context: Context,
    private val onLog: (String) -> Unit,
    private val onState: (String) -> Unit,
    private val onBusyChanged: (Boolean) -> Unit,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val modem = GgwaveModem()
    private val port = AndroidPcmPort(appContext, AudioConfig(needsSpeaker = true))
    private val replayStore = RoomReplayStore(appContext, DATABASE_NAME, keepUntilSynced = false)
    private val challengeTriggers = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    private var activeJob: Job? = null
    @Volatile private var activeGeneration = 0L

    val diagnostics: StateFlow<AudioDiagnostics> = port.diagnostics
    val channel: StateFlow<ChannelState?> = port.channel
    val headset = port.headset

    fun preflight(): String? = port.preflight()?.toString()

    fun startValidator(flow: DemoFlow, profile: ModemProfile, policy: RedemptionPolicy) {
        stop()
        val generation = ++activeGeneration
        val purpose = if (flow == DemoFlow.BROADCAST) TokenPurpose.BROADCAST else TokenPurpose.TICKET
        val acknowledge = flow != DemoFlow.BROADCAST
        val ring = IssuerKeyRing(listOf(demoIssuer()))
        val verifier = TokenVerifier(
            keys = ring,
            store = replayStore,
            purpose = purpose,
            config = VerifierConfig(redemptionPolicy = policy),
        )
        onBusyChanged(true)
        onState("Listening (${flow.label}, $profile, $policy)")
        onLog("Validator started: $flow / $profile / $policy")

        activeJob = scope.launch {
            try {
                when (flow) {
                    DemoFlow.CHALLENGE -> {
                        val session = ChallengeResponderSession(
                            modem = modem,
                            port = port,
                            sensor = UltrasonicChannelSensor(SensorConfig.forProfile(profile)),
                            authenticator = verifier,
                            config = ChallengeResponderConfig(
                                domainId = DEMO_DOMAIN_ID,
                                acknowledge = true,
                                profiles = setOf(profile),
                                challengeProfile = profile,
                            ),
                        )
                        session.listen(challengeTriggers).collect { event ->
                            handleChallengeEvent(event)
                        }
                    }
                    DemoFlow.STANDARD, DemoFlow.BROADCAST -> {
                        val session = ResponderSession(
                            modem = modem,
                            port = port,
                            authenticator = verifier,
                            config = ResponderConfig(
                                domainId = DEMO_DOMAIN_ID,
                                acknowledge = acknowledge,
                                profiles = setOf(profile),
                            ),
                        )
                        session.listen().collect { event ->
                            handleResponderEvent(event)
                        }
                    }
                }
            } catch (e: CancellationException) {
                onLog("Validator stopped")
                throw e
            } catch (t: Throwable) {
                val detail = t.audioProblem?.toString() ?: t.message ?: t::class.java.simpleName
                onLog("Validator error: $detail")
                onState("Error: $detail")
            } finally {
                verifier.close()
                ring.close()
                if (activeGeneration == generation) {
                    onBusyChanged(false)
                }
            }
        }
    }

    fun issueChallenge() {
        val sent = challengeTriggers.tryEmit(Unit)
        onLog(if (sent) "Challenge requested…" else "Challenge queue full")
    }

    fun startSender(flow: DemoFlow, profile: ModemProfile, subjectId: Long) {
        stop()
        val generation = ++activeGeneration
        val purpose = if (flow == DemoFlow.BROADCAST) TokenPurpose.BROADCAST else TokenPurpose.TICKET
        val key = demoIssuer().use { it.derive(purpose, subjectId) }
        val signer = TokenSigner(key)
        onBusyChanged(true)
        onState("Sending (${flow.label}, $profile, subject=$subjectId)")
        onLog("Sender started: $flow / $profile / subject=$subjectId")

        activeJob = scope.launch {
            try {
                when (flow) {
                    DemoFlow.CHALLENGE -> {
                        val session = ChallengeSenderSession(
                            modem = modem,
                            port = port,
                            sensor = UltrasonicChannelSensor(SensorConfig.forProfile(profile)),
                            authenticator = signer,
                            responder = signer,
                            config = ChallengeSenderConfig(domainId = DEMO_DOMAIN_ID),
                        )
                        onLog("Waiting for validator CHALLENGE…")
                        when (val outcome = session.respond(profile)) {
                            is ChallengeOutcome.Verified -> {
                                onState("VERIFIED (challenge-response)")
                                onLog("VERIFIED token for subject=$subjectId")
                            }
                            is ChallengeOutcome.Failed -> {
                                val text = describeChallengeFailure(outcome.reason)
                                onState("FAILED: $text")
                                onLog("FAILED: $text")
                            }
                        }
                    }
                    DemoFlow.STANDARD, DemoFlow.BROADCAST -> {
                        val session = SenderSession(
                            modem = modem,
                            port = port,
                            sensor = UltrasonicChannelSensor(SensorConfig.forProfile(profile)),
                            authenticator = signer,
                        )
                        val stateJob = launch {
                            session.state.collect { state ->
                                onState(state.toString())
                            }
                        }
                        val ackMode = if (flow == DemoFlow.BROADCAST) AckMode.None else AckMode.AcousticOffline()
                        val token = signer.newToken()
                        val result = try {
                            session.send(token, ackMode = ackMode, profile = profile)
                        } finally {
                            stateJob.cancel()
                        }
                        when (result) {
                            SessionState.Verified -> {
                                onState("VERIFIED")
                                onLog("VERIFIED token for subject=$subjectId")
                            }
                            SessionState.Sent -> {
                                onState("SENT (broadcast)")
                                onLog("Broadcast SENT for subject=$subjectId")
                            }
                            is SessionState.Failed -> {
                                val text = describeFailure(result.reason)
                                onState("FAILED: $text")
                                onLog("FAILED: $text")
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                onLog("Sender cancelled")
                throw e
            } catch (t: Throwable) {
                val detail = t.audioProblem?.toString() ?: t.message ?: t::class.java.simpleName
                onLog("Sender error: $detail")
                onState("Error: $detail")
            } finally {
                key.close()
                if (activeGeneration == generation) {
                    onBusyChanged(false)
                }
            }
        }
    }

    fun clearReplayStore() {
        scope.launch {
            val pruned = replayStore.prune(Long.MAX_VALUE)
            onLog("Cleared $pruned replay ledger record(s)")
        }
    }

    fun stop() {
        activeGeneration++
        activeJob?.cancel()
        activeJob = null
        onBusyChanged(false)
        onState("Idle")
    }

    override fun close() {
        stop()
        scope.cancel()
        port.close()
        modem.close()
        replayStore.close()
    }

    private fun handleResponderEvent(event: ResponderEvent) {
        when (event) {
            is ResponderEvent.Accepted -> {
                onState("ACCEPTED")
                onLog("ACCEPTED token (${event.token.type}, domain=${event.token.domainId})")
            }
            is ResponderEvent.Rejected -> {
                onState("REJECTED: ${event.status}")
                onLog("REJECTED token: ${event.status}")
            }
            is ResponderEvent.DuplicateSuppressed -> onLog("Duplicate suppressed (cached ACK re-sent)")
            is ResponderEvent.Dropped -> onLog("Dropped: ${event.reason}")
            is ResponderEvent.AckFailed -> onLog("ACK failed: ${event.cause.audioProblem ?: event.cause.message}")
        }
    }

    private fun handleChallengeEvent(event: ChallengeEvent) {
        when (event) {
            is ChallengeEvent.Issued -> {
                onState("CHALLENGE ISSUED — waiting for token")
                onLog("Issued CHALLENGE (domain=${event.challenge.domainId})")
            }
            is ChallengeEvent.Accepted -> {
                onState("ACCEPTED (challenge-response)")
                onLog("ACCEPTED challenge-bound token")
            }
            is ChallengeEvent.Rejected -> {
                onState("REJECTED: ${event.status}")
                onLog("REJECTED challenge-bound token: ${event.status}")
            }
            is ChallengeEvent.DuplicateSuppressed -> onLog("Duplicate suppressed (cached ACK re-sent)")
            is ChallengeEvent.Dropped -> onLog("Dropped: ${event.reason}")
            is ChallengeEvent.ChallengeFailed -> onLog("Challenge failed: ${event.cause.audioProblem ?: event.cause.message}")
            is ChallengeEvent.AckFailed -> onLog("ACK failed: ${event.cause.audioProblem ?: event.cause.message}")
        }
    }

    private fun describeFailure(reason: FailureReason): String = when (reason) {
        FailureReason.ChannelBusy -> "Channel busy"
        is FailureReason.AckTimeout -> "ACK timeout after ${reason.attempts} attempt(s)"
        is FailureReason.Rejected -> "Rejected (${reason.status})"
        is FailureReason.AudioUnavailable -> reason.audioProblem?.toString() ?: reason.cause.message ?: "Audio unavailable"
        is FailureReason.ModemError -> reason.cause.message ?: "Modem error"
    }

    private fun describeChallengeFailure(reason: ChallengeFailureReason): String = when (reason) {
        ChallengeFailureReason.ChallengeTimeout -> "Challenge timeout (no validator heard)"
        ChallengeFailureReason.ChannelBusy -> "Channel busy"
        is ChallengeFailureReason.AckTimeout -> "ACK timeout after ${reason.attempts} attempt(s)"
        is ChallengeFailureReason.Rejected -> "Rejected (${reason.status})"
        is ChallengeFailureReason.AudioUnavailable -> reason.cause.audioProblem?.toString() ?: reason.cause.message ?: "Audio unavailable"
        is ChallengeFailureReason.ModemError -> reason.cause.message ?: "Modem error"
    }

    private companion object {
        const val DATABASE_NAME = "sonic-demo-replay.db"
        const val DEMO_DOMAIN_ID = 0x1234

        // DEMO ONLY — never ship a hardcoded issuer key in a real app.
        val DEMO_SECRET = ByteArray(32) { (it + 1).toByte() }

        fun demoIssuer(): IssuerKey = IssuerKey(
            domainId = DEMO_DOMAIN_ID,
            secret = DEMO_SECRET,
            validFrom = 0L,
            validUntil = Long.MAX_VALUE,
        )
    }
}
