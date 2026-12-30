package io.github.aman0007.noctule.core.auth

import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame

/**
 * Cryptographic decisions, implemented by `noctule-auth`. MAC inputs are in `docs/WIRE_FORMAT.md`.
 * Exceptions are not swallowed: they end the session, so a broken ledger or keystore fails closed.
 */
public interface FrameAuthenticator {
    /**
     * Verifies a token and, if it is good, redeems it atomically. A second call for the same token
     * must report [AckStatus.ALREADY_REDEEMED]; acoustic retries are filtered out before this call.
     */
    public suspend fun verify(token: Frame): AuthResult

    /** Builds an ACK whose MAC covers all of [token] and [status]. */
    public suspend fun createAck(token: Frame, status: AckStatus): Frame

    /** Returns the status if [ack] is an authentic answer to exactly [sentToken], else null. */
    public fun verifyAck(sentToken: Frame, ack: Frame): AckStatus?
}

public sealed interface AuthResult {
    /** The MAC is valid. [status] says whether the token is admitted, and is safe to acknowledge. */
    public data class Authentic(val status: AckStatus) : AuthResult

    /** The MAC is invalid. Dropped without an answer. */
    public data object Unauthentic : AuthResult
}
