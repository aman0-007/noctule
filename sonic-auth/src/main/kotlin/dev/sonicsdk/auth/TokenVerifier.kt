package dev.sonicsdk.auth

import dev.sonicsdk.auth.internal.ackMac
import dev.sonicsdk.auth.internal.tokenMac
import dev.sonicsdk.core.auth.AuthResult
import dev.sonicsdk.core.auth.FrameAuthenticator
import dev.sonicsdk.core.wire.AckBody
import dev.sonicsdk.core.wire.AckStatus
import dev.sonicsdk.core.wire.Frame
import dev.sonicsdk.core.wire.TimeWindow
import dev.sonicsdk.core.wire.TokenBody
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

public data class VerifierConfig(
    /** Set to [RedemptionPolicy.SingleUse] for tickets that admit once. */
    val redemptionPolicy: RedemptionPolicy = RedemptionPolicy.MultiUse,
    /** Clock difference allowed either way, in 30-second buckets. */
    val skewBuckets: Int = TimeWindow.DEFAULT_SKEW,
    /**
     * How long redemptions are kept after they expire: with their token, or for
     * [RedemptionPolicy.SingleUse] with the ticket's key, see [IssuerKey.validUntil]. Protects against replays if this
     * phone's clock is later moved back by up to this much.
     */
    val retention: Duration = 24.hours,
) {
    init {
        require(skewBuckets in 0 until LOOKUP_BUCKETS) { "skewBuckets must be in 0 until $LOOKUP_BUCKETS" }
        require(!retention.isNegative()) { "retention must not be negative" }
    }
}

/**
 * Checks tokens, redeems each one once, and signs ACKs. For validators, and for listeners to a
 * broadcast. Thread-safe.
 *
 * Works together with the short-lived ACK cache in `ResponderSession`. An acoustic retry within
 * that cache's window gets its first ACK again and never reaches this class. Any later copy does,
 * and is answered with [AckStatus.ALREADY_REDEEMED].
 */
public class TokenVerifier(
    private val keys: KeySource,
    private val store: ReplayStore,
    private val purpose: TokenPurpose = TokenPurpose.TICKET,
    private val config: VerifierConfig = VerifierConfig(),
    private val clock: EpochClock = EpochClock.SYSTEM,
) : FrameAuthenticator, AutoCloseable {
    /**
     * Keys of verified tokens that still need an ACK. Kept rather than looked up again, because the
     * issuer key may be rotated out between the two calls.
     */
    private val awaitingAck = LinkedHashMap<Frame, TokenKey>()
    private var nextPruneAt = Long.MIN_VALUE

    override suspend fun verify(token: Frame): AuthResult {
        val now = clock.seconds()
        val body = TokenBody.parse(token)
        val currentBucket = TimeWindow.bucketAt(now)
        // Looks beyond the allowed skew, so that a phone with a wrong clock is told so. The MAC
        // covers the full bucket, so a token from an earlier wrap of the window byte fails it.
        val bucket = TimeWindow.reconstruct(body.window, currentBucket, LOOKUP_BUCKETS)
            ?: return AuthResult.Unauthentic
        val key = findKey(token, body, bucket, now) ?: return AuthResult.Unauthentic

        val status = try {
            val policy = config.redemptionPolicy
            val id = RedemptionId(token.domainId, body.subjectId, body.nonce)
            if (abs(bucket - currentBucket) <= config.skewBuckets) {
                // Before redeeming, so that a failure cannot burn a ticket without admitting its holder.
                pruneIfDue(now)
                val expiresAt = when (policy) {
                    // Until then the holder can make new tokens, so the ticket must stay spent.
                    RedemptionPolicy.SingleUse -> key.validUntil
                    RedemptionPolicy.MultiUse -> (bucket + config.skewBuckets + 1) * TimeWindow.BUCKET_SECONDS
                }
                if (store.redeem(Redemption(id, redeemedAt = now, expiresAt), policy)) AckStatus.VERIFIED else AckStatus.ALREADY_REDEEMED
            } else {
                if (store.isRedeemed(id, policy)) AckStatus.ALREADY_REDEEMED else AckStatus.EXPIRED
            }
        } catch (e: Throwable) {
            key.close()
            throw e
        }
        remember(token, key)
        return AuthResult.Authentic(status)
    }

    /** Call once after each [verify] that returned [AuthResult.Authentic]. */
    override suspend fun createAck(token: Frame, status: AckStatus): Frame {
        val key = synchronized(awaitingAck) { awaitingAck.remove(token) }
        checkNotNull(key) { "Token was not verified, or was already acknowledged" }
        val mac = key.use { ackMac(it, token, status) }
        key.close()
        return AckBody(status, mac).toFrame(token.domainId)
    }

    /** A verifier never sends tokens, so no ACK is meant for it. */
    override fun verifyAck(sentToken: Frame, ack: Frame): AckStatus? = null

    /** Wipes keys kept for ACKs. Does not close the key source or the store. */
    override fun close(): Unit = synchronized(awaitingAck) {
        awaitingAck.values.forEach(TokenKey::close)
        awaitingAck.clear()
    }

    private fun findKey(token: Frame, body: TokenBody, bucket: Long, now: Long): TokenKey? {
        var match: TokenKey? = null
        for (key in keys.keysFor(purpose, token.domainId, body.subjectId, now)) {
            val matches = match == null && MessageDigest.isEqual(key.use { tokenMac(it, token, bucket) }, body.mac)
            if (matches) match = key else key.close()
        }
        return match
    }

    private fun remember(token: Frame, key: TokenKey) = synchronized(awaitingAck) {
        awaitingAck.remove(token)?.close()
        // Listeners that never acknowledge would otherwise collect keys forever.
        if (awaitingAck.size >= MAX_AWAITING_ACK) awaitingAck.remove(awaitingAck.keys.first())?.close()
        awaitingAck[token] = key
    }

    private suspend fun pruneIfDue(now: Long) {
        synchronized(this) {
            if (now < nextPruneAt) return
            nextPruneAt = now + PRUNE_INTERVAL_SECONDS
        }
        store.prune(expiredBefore = now - config.retention.inWholeSeconds)
    }

    private companion object {
        const val MAX_AWAITING_ACK = 16
        const val PRUNE_INTERVAL_SECONDS = 3_600L
    }
}

/** The furthest that a one-byte window can be resolved without ambiguity: about an hour each way. */
private const val LOOKUP_BUCKETS = 127
