package io.github.aman0007.noctule.core.session

import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

public sealed interface AckMode {
    /** One-to-many broadcast. Nobody answers, so the send ends in [SessionState.Sent]. */
    public data object None : AckMode

    /** One-way sound; the app reports the outcome with [SenderSession.confirmExternally]. */
    public data class ExternalCallback(val timeout: Duration = 10.seconds) : AckMode {
        init {
            require(timeout.isPositive()) { "timeout must be positive" }
        }
    }

    /** Waits [window] after each burst for a signed ACK, resending the same frame if none arrives. */
    public data class AcousticOffline(
        val window: Duration = 2.seconds,
        val maxAttempts: Int = 3,
    ) : AckMode {
        init {
            require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
        }
    }
}

public sealed interface SessionState {
    public data object Idle : SessionState
    public data class Sensing(val attempt: Int) : SessionState
    public data class Transmitting(val attempt: Int) : SessionState
    public data class AwaitingAck(val attempt: Int) : SessionState

    public sealed interface Terminal : SessionState

    /** Admitted. Any other authenticated answer is [Failed] with [FailureReason.Rejected]. */
    public data object Verified : Terminal

    /** The burst was played in [AckMode.None] mode. Says nothing about whether anyone heard it. */
    public data object Sent : Terminal
    public data class Failed(val reason: FailureReason) : Terminal
}

public sealed interface FailureReason {
    public data object ChannelBusy : FailureReason

    /** No answer. The verifier may still have redeemed the token. */
    public data class AckTimeout(val attempts: Int) : FailureReason
    public data class Rejected(val status: AckStatus) : FailureReason
    public data class AudioUnavailable(val cause: Throwable) : FailureReason
    public data class ModemError(val cause: Throwable) : FailureReason
}

public sealed interface ResponderEvent {
    /** Admit the holder. Emitted exactly once per token, before the ACK is played. */
    public data class Accepted(val token: Frame) : ResponderEvent

    /** Authentic but not admitted. */
    public data class Rejected(val token: Frame, val status: AckStatus) : ResponderEvent

    /** An acoustic retry of a token already decided. Do not admit again. */
    public data class DuplicateSuppressed(val token: Frame) : ResponderEvent
    public data class Dropped(val reason: DropReason) : ResponderEvent

    /** The decision stands but the ACK could not be played. */
    public data class AckFailed(val token: Frame, val cause: Throwable) : ResponderEvent
}

public enum class DropReason { CORRUPT, UNSUPPORTED, OTHER_DOMAIN, UNAUTHENTIC }

/** Air-interface timing. Both ends must use the same values. */
public data class LinkTiming(
    /** Microphone audio is discarded for this long after our own burst. */
    val selfEchoTail: Duration = 120.milliseconds,
    /** Delay between decoding a token and answering it, so the sender's [selfEchoTail] has passed. */
    val ackTurnaround: Duration = 200.milliseconds,
    /**
     * Quiet time needed before a new token. Longer than [ackTurnaround], so that nobody mistakes the
     * gap between a token and its ACK for a free channel.
     */
    val idleGuard: Duration = 300.milliseconds,
) {
    init {
        require(selfEchoTail.isFinite() && !selfEchoTail.isNegative()) { "selfEchoTail must be finite and non-negative" }
        require(ackTurnaround.isFinite() && ackTurnaround >= selfEchoTail) {
            "ackTurnaround must be finite and at least selfEchoTail"
        }
        require(idleGuard.isFinite() && idleGuard > ackTurnaround) { "idleGuard must be finite and exceed ackTurnaround" }
    }
}

/**
 * Sender tuning. The defaults suit one person at a time at a validator. For crowds, raise the
 * backoff slots and [maxChannelWait], and [AckMode.AcousticOffline.maxAttempts] for more retries.
 * Unlike [timing], the backoff values may differ between phones.
 */
public data class SessionConfig(
    val timing: LinkTiming = LinkTiming(),
    val backoffSlot: Duration = 50.milliseconds,
    /** Backoff is a random number of slots below this. Doubles on contention and on each retry. */
    val initialBackoffSlots: Int = 4,
    val maxBackoffSlots: Int = 16,
    val maxChannelWait: Duration = 5.seconds,
) {
    init {
        require(backoffSlot.isFinite() && backoffSlot.isPositive()) { "backoffSlot must be finite and positive" }
        require(maxBackoffSlots <= Int.MAX_VALUE / 2) { "maxBackoffSlots must be at most ${Int.MAX_VALUE / 2}" }
        require(initialBackoffSlots in 1..maxBackoffSlots) { "initialBackoffSlots must be in 1..maxBackoffSlots" }
        require(maxChannelWait.isFinite() && maxChannelWait > timing.idleGuard + backoffSlot * maxBackoffSlots) {
            "maxChannelWait must be finite and exceed the longest possible backoff"
        }
    }
}
