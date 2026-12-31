package io.github.aman0007.noctule.android.bridge

import io.github.aman0007.noctule.android.screen.ScreenResult
import io.github.aman0007.noctule.audio.AudioProblem
import io.github.aman0007.noctule.audio.audioProblem
import io.github.aman0007.noctule.auth.Redemption
import io.github.aman0007.noctule.auth.TokenKey
import io.github.aman0007.noctule.auth.TokenPurpose
import io.github.aman0007.noctule.core.session.ChallengeEvent
import io.github.aman0007.noctule.core.session.ChallengeFailureReason
import io.github.aman0007.noctule.core.session.ChallengeOutcome
import io.github.aman0007.noctule.core.session.FailureReason
import io.github.aman0007.noctule.core.session.ResponderEvent
import io.github.aman0007.noctule.core.session.RollCallEvent
import io.github.aman0007.noctule.core.session.SendProgress
import io.github.aman0007.noctule.core.session.SendResult
import io.github.aman0007.noctule.core.session.SessionState
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import java.util.Base64
import kotlinx.coroutines.CancellationException

// What the Dart and JavaScript code receives. Change these names only together with both packages.

internal typealias Value = Map<String, Any?>

internal fun AudioProblem.toValue(): Value = mapOf(
    "code" to when (this) {
        AudioProblem.MicrophonePermissionMissing -> "microphonePermissionMissing"
        is AudioProblem.AudioRouteBlocked -> "audioRouteBlocked"
        AudioProblem.AudioFocusDenied, AudioProblem.AudioFocusLost -> "audioFocusLost"
        AudioProblem.SpeakerMuted -> "speakerMuted"
        AudioProblem.PlaybackStopped -> "playbackStopped"
        is AudioProblem.MicrophoneUnavailable -> "microphoneUnavailable"
        is AudioProblem.SpeakerUnavailable -> "speakerUnavailable"
    },
    "advice" to advice,
)

internal fun errorValue(error: Throwable): Value {
    val problem = error.audioProblem
    return mapOf(
        "code" to when {
            error is CancellationException -> "cancelled"
            error is BusyException -> "busy"
            problem != null -> "audio"
            error is IllegalArgumentException || error is ArithmeticException -> "invalidArgument"
            else -> "failed"
        },
        "message" to (problem?.advice ?: error.message ?: error.toString()),
        "problem" to problem?.toValue(),
    )
}

internal fun SendProgress.toValue(): Value =
    mapOf("step" to step.name.lowercase(), "attempt" to attempt, "part" to part, "parts" to parts)

internal fun SendResult.toValue(): Value = when (this) {
    SendResult.Delivered -> result("delivered")
    SendResult.Sent -> result("sent")
    SendResult.NoReply -> result("noReply")
    SendResult.ChannelBusy -> result("channelBusy")
    is SendResult.Failed -> result("failed", cause)
}

/** Null for states that are not a step of sending. */
internal fun SessionState.toProgress(): Value? = when (this) {
    is SessionState.Sensing -> progress("waiting", attempt)
    is SessionState.Transmitting -> progress("playing", attempt)
    is SessionState.AwaitingAck -> progress("listening", attempt)
    SessionState.Idle, is SessionState.Terminal -> null
}

private fun progress(step: String, attempt: Int): Value =
    mapOf("step" to step, "attempt" to attempt, "part" to 1, "parts" to 1)

internal fun SessionState.Terminal.toValue(): Value = when (this) {
    SessionState.Verified -> result("verified")
    SessionState.Sent -> result("sent")
    is SessionState.Failed -> when (val reason = reason) {
        FailureReason.ChannelBusy -> result("channelBusy")
        is FailureReason.AckTimeout -> result(if (reason.attempts == 0) "notCalled" else "noAnswer")
        is FailureReason.Rejected -> result(reason.status.toValue())
        is FailureReason.AudioUnavailable -> result("failed", reason.cause)
        is FailureReason.ModemError -> result("failed", reason.cause)
    }
}

internal fun ChallengeOutcome.toValue(): Value = when (this) {
    is ChallengeOutcome.Verified -> result("verified")
    is ChallengeOutcome.Failed -> when (val reason = reason) {
        ChallengeFailureReason.ChallengeTimeout -> result("notCalled")
        ChallengeFailureReason.ChannelBusy -> result("channelBusy")
        is ChallengeFailureReason.AckTimeout -> result("noAnswer")
        is ChallengeFailureReason.Rejected -> result(reason.status.toValue())
        is ChallengeFailureReason.AudioUnavailable -> result("failed", reason.cause)
        is ChallengeFailureReason.ModemError -> result("failed", reason.cause)
    }
}

internal fun ScreenResult.toValue(): Value = when (this) {
    ScreenResult.Verified -> mapOf("status" to "verified", "subjectIds" to emptyList<Long>())
    ScreenResult.Closed -> mapOf("status" to "closed", "subjectIds" to emptyList<Long>())
    is ScreenResult.Refused -> mapOf("status" to status.toValue(), "subjectIds" to emptyList<Long>())
    is ScreenResult.Checked -> mapOf("status" to "checked", "subjectIds" to subjectIds)
}

private fun result(status: String, cause: Throwable? = null): Value =
    mapOf("status" to status, "error" to cause?.let(::errorValue))

internal fun ResponderEvent.toValue(): Value = when (this) {
    is ResponderEvent.Accepted -> decision(subjectId, AckStatus.VERIFIED, token)
    is ResponderEvent.Rejected -> decision(subjectId, status, token)
    is ResponderEvent.DuplicateSuppressed -> mapOf("type" to "repeated")
    is ResponderEvent.Dropped -> mapOf("type" to "ignored")
    is ResponderEvent.AckFailed -> mapOf("type" to "answerFailed", "error" to errorValue(cause))
}

internal fun ChallengeEvent.toValue(): Value = when (this) {
    is ChallengeEvent.Issued -> mapOf("type" to "challenged")
    is ChallengeEvent.Accepted -> decision(subjectId, AckStatus.VERIFIED, token)
    is ChallengeEvent.Rejected -> decision(subjectId, status, token)
    is ChallengeEvent.DuplicateSuppressed -> mapOf("type" to "repeated")
    is ChallengeEvent.Dropped -> mapOf("type" to "ignored")
    is ChallengeEvent.ChallengeFailed -> mapOf("type" to "challengeFailed", "error" to errorValue(cause))
    is ChallengeEvent.AckFailed -> mapOf("type" to "answerFailed", "error" to errorValue(cause))
}

internal fun RollCallEvent.toValue(): Value = when (this) {
    is RollCallEvent.Calling -> mapOf("type" to "calling", "subjectId" to subjectId, "round" to round)
    is RollCallEvent.Answered -> decision(subjectId, status)
    is RollCallEvent.Missing -> mapOf("type" to "missing", "subjectId" to subjectId)
}

private fun decision(subjectId: Long, status: AckStatus, token: Frame? = null): Value = mapOf(
    "type" to if (status == AckStatus.VERIFIED) "accepted" else status.toValue(),
    "subjectId" to subjectId,
    "token" to token?.let { base64(it.encode()) },
)

private fun AckStatus.toValue() = when (this) {
    AckStatus.VERIFIED -> "verified"
    AckStatus.ALREADY_REDEEMED -> "alreadyUsed"
    AckStatus.EXPIRED -> "expired"
    AckStatus.DENIED -> "denied"
}

internal fun TokenKey.toValue(): Value = mapOf(
    "purpose" to if (purpose == TokenPurpose.TICKET) "ticket" else "broadcast",
    "domainId" to domainId,
    "subjectId" to subjectId,
    "secret" to export().let { secret -> base64(secret).also { secret.fill(0) } },
    "validUntil" to validUntil.takeIf { it != Long.MAX_VALUE },
)

internal fun Redemption.toValue(): Value = mapOf(
    "domainId" to id.domainId,
    "subjectId" to id.subjectId,
    "nonce" to id.nonce,
    "redeemedAt" to redeemedAt,
)

private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
