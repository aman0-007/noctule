package io.github.aman0007.noctule.demo

import android.content.Context
import io.github.aman0007.noctule.android.NoctuleClient
import io.github.aman0007.noctule.android.NoctuleConfig
import io.github.aman0007.noctule.audio.AudioConfig
import io.github.aman0007.noctule.audio.AudioDiagnostics
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.auth.IssuerKey
import io.github.aman0007.noctule.auth.IssuerKeyRing
import io.github.aman0007.noctule.auth.RedemptionPolicy
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.audio.ChannelState
import io.github.aman0007.noctule.core.modem.ModemProfile
import io.github.aman0007.noctule.core.session.AckMode
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeFailureReason
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.FailureReason
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.SessionState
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
 * Uses [NoctuleClient] from JitPack (`com.github.aman0-007.sonic-sdk:noctule-android`) with a
 * fixed, clearly-marked DEMO issuer key so two phones can test offline proximity verification
 * immediately.
 */
internal class DemoController(
    context: Context,
    private val onLog: (String) -> Unit,
    private val onState: (String) -> Unit,
    private val onBusyChanged: (Boolean) -> Unit,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val noctule = NoctuleClient(
        context = context.applicationContext,
        config = NoctuleConfig(
            audio = AudioConfig(needsSpeaker = true),
            replayDatabaseName = DATABASE_NAME,
            keepReplayUntilSynced = false,
        ),
    )
    private val challengeTriggers = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    private var activeJob: Job? = null
    @Volatile private var activeGeneration = 0L

    val diagnostics: StateFlow<AudioDiagnostics> = noctule.diagnostics
    val channel: StateFlow<ChannelState?> = noctule.channel
    val headset = noctule.headset

    fun preflight(): String? = noctule.preflight()?.advice

    fun startValidator(flow: DemoFlow, profile: ModemProfile, policy: RedemptionPolicy) {
        stop()
        val generation = ++activeGeneration
        val purpose = if (flow == DemoFlow.BROADCAST) TokenPurpose.BROADCAST else TokenPurpose.TICKET
        val acknowledge = flow != DemoFlow.BROADCAST
        val ring = IssuerKeyRing(listOf(demoIssuer()))
        onBusyChanged(true)
        onState("Listening (${flow.label}, $profile, $policy)")
        onLog("Validator started: $flow / $profile / $policy")

        activeJob = scope.launch {
            try {
                when (flow) {
                    DemoFlow.CHALLENGE -> {
                        noctule.listenForChallenges(
                            keys = ring,
                            domainId = DEMO_DOMAIN_ID,
                            triggers = challengeTriggers,
                            purpose = purpose,
                            policy = policy,
                            acknowledge = true,
                            profiles = profile.withSlower,
                            challengeProfile = profile,
                        ).collect(::handleChallengeEvent)
                    }
                    DemoFlow.STANDARD, DemoFlow.BROADCAST -> {
                        noctule.listen(
                            keys = ring,
                            domainId = DEMO_DOMAIN_ID,
                            purpose = purpose,
                            policy = policy,
                            acknowledge = acknowledge,
                            profiles = profile.withSlower,
                        ).collect(::handleResponderEvent)
                    }
                }
            } catch (e: CancellationException) {
                onLog("Validator stopped")
                throw e
            } catch (t: Throwable) {
                val detail = t.audioProblem?.advice ?: t.message ?: t::class.java.simpleName
                onLog("Validator error: $detail")
                onState("Error: $detail")
            } finally {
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
        onBusyChanged(true)
        onState("Sending (${flow.label}, $profile, subject=$subjectId)")
        onLog("Sender started: $flow / $profile / subject=$subjectId")

        activeJob = scope.launch {
            try {
                when (flow) {
                    DemoFlow.CHALLENGE -> {
                        onLog("Waiting for validator CHALLENGE…")
                        when (val outcome = noctule.respondToChallenge(DEMO_DOMAIN_ID, key, profile)) {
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
                        val ackMode = if (flow == DemoFlow.BROADCAST) AckMode.None else AckMode.AcousticOffline()
                        val result = noctule.sendToken(
                            key = key,
                            profile = profile,
                            ackMode = ackMode,
                            onState = { state -> onState(state.toString()) },
                        )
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
                            else -> onState(result.toString())
                        }
                    }
                }
            } catch (e: CancellationException) {
                onLog("Sender cancelled")
                throw e
            } catch (t: Throwable) {
                val detail = t.audioProblem?.advice ?: t.message ?: t::class.java.simpleName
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
            val pruned = noctule.pruneReplayStore()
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
        noctule.close()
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
            is ResponderEvent.AckFailed -> onLog("ACK failed: ${event.cause.audioProblem?.advice ?: event.cause.message}")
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
            is ChallengeEvent.ChallengeFailed -> onLog("Challenge failed: ${event.cause.audioProblem?.advice ?: event.cause.message}")
            is ChallengeEvent.AckFailed -> onLog("ACK failed: ${event.cause.audioProblem?.advice ?: event.cause.message}")
        }
    }

    private fun describeFailure(reason: FailureReason): String = when (reason) {
        FailureReason.ChannelBusy -> "Channel busy"
        is FailureReason.AckTimeout -> "ACK timeout after ${reason.attempts} attempt(s)"
        is FailureReason.Rejected -> "Rejected (${reason.status})"
        is FailureReason.AudioUnavailable -> reason.audioProblem?.advice ?: reason.cause.message ?: "Audio unavailable"
        is FailureReason.ModemError -> reason.cause.message ?: "Modem error"
    }

    private fun describeChallengeFailure(reason: ChallengeFailureReason): String = when (reason) {
        ChallengeFailureReason.ChallengeTimeout -> "Challenge timeout (no validator heard)"
        ChallengeFailureReason.ChannelBusy -> "Channel busy"
        is ChallengeFailureReason.AckTimeout -> "ACK timeout after ${reason.attempts} attempt(s)"
        is ChallengeFailureReason.Rejected -> "Rejected (${reason.status})"
        is ChallengeFailureReason.AudioUnavailable -> reason.cause.audioProblem?.advice ?: reason.cause.message ?: "Audio unavailable"
        is ChallengeFailureReason.ModemError -> reason.cause.message ?: "Modem error"
    }

    private companion object {
        const val DATABASE_NAME = "noctule-demo-replay.db"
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
