package io.github.aman0007.noctule.core.auth

import io.github.aman0007.noctule.core.wire.Frame

/**
 * Optional extension of [FrameAuthenticator] for challenge-response verification.
 * Kept separate from [FrameAuthenticator] so existing implementations stay source-compatible.
 */
public interface ChallengeAuthenticator : FrameAuthenticator {
    /**
     * Verifies a token bound to [challenge] and, if valid, redeems it atomically.
     * Must return [AuthResult.Unauthentic] without touching the ledger if [token] was not signed for
     * exactly [challenge].
     */
    public suspend fun verifyChallengeResponse(challenge: Frame, token: Frame): AuthResult
}

/** Signs a fresh token bound to a received [io.github.aman0007.noctule.core.wire.FrameType.CHALLENGE] frame. */
public fun interface ChallengeResponder {
    public fun signChallengeResponse(challenge: Frame): Frame
}
