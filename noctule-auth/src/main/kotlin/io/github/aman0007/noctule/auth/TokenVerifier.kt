package io.github.aman0007.noctule.auth

import io.github.aman0007.noctule.auth.internal.ackMac
import io.github.aman0007.noctule.auth.internal.challengeTokenMac
import io.github.aman0007.noctule.auth.internal.tokenMac
import io.github.aman0007.noctule.core.auth.AuthResult
import io.github.aman0007.noctule.core.auth.ChallengeAuthenticator
import io.github.aman0007.noctule.core.auth.FrameAuthenticator
import io.github.aman0007.noctule.core.wire.AckBody
import io.github.aman0007.noctule.core.wire.AckStatus
import io.github.aman0007.noctule.core.wire.Frame
import io.github.aman0007.noctule.core.wire.FrameType
import io.github.aman0007.noctule.core.wire.TimeWindow
import io.github.aman0007.noctule.core.wire.TokenBody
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
) : FrameAuthenticator, ChallengeAuthenticator, AutoCloseable {
    private class PendingKey(val key: TokenKey, var refs: Int = 1, var activeAcks: Int = 0, var evicted: Boolean = false)

    /**
     * Keys of verified tokens that still need an ACK. Kept rather than looked up again, because the
     * issuer key may be rotated out between the two calls. Reference-counted so overlapping calls
     * for the same token do not close each other's key.
     */
    private val awaitingAck = LinkedHashMap<Frame, PendingKey>()
    private var nextPruneAt = Long.MIN_VALUE
    private var lastPruneCheckAt = Long.MIN_VALUE
    private var pruning = false

    override suspend fun verify(token: Frame): AuthResult =
        verifyWithMac(token) { secret, frame, bucket -> tokenMac(secret, frame, bucket) }

    override suspend fun verifyChallengeResponse(challenge: Frame, token: Frame): AuthResult {
        if (challenge.type != FrameType.CHALLENGE || token.type != FrameType.TOKEN || challenge.domainId != token.domainId) {
            return AuthResult.Unauthentic
        }
        return verifyWithMac(token) { secret, frame, bucket -> challengeTokenMac(secret, challenge, frame, bucket) }
    }

    private suspend fun verifyWithMac(
        token: Frame,
        computeMac: (ByteArray, Frame, Long) -> ByteArray,
    ): AuthResult {
        val now = clock.seconds()
        val body = TokenBody.parse(token)
        val currentBucket = TimeWindow.bucketAt(now)
        // Looks beyond the allowed skew, so that a phone with a wrong clock is told so. The MAC
        // covers the full bucket, so a token from an earlier wrap of the window byte fails it.
        val bucket = TimeWindow.reconstruct(body.window, currentBucket, LOOKUP_BUCKETS)
            ?: return AuthResult.Unauthentic
        val key = findKey(token, body, bucket, now, computeMac) ?: return AuthResult.Unauthentic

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
        val entry = synchronized(awaitingAck) {
            val pending = awaitingAck[token] ?: return@synchronized null
            pending.activeAcks++
            if (--pending.refs <= 0) awaitingAck.remove(token)
            pending
        }
        checkNotNull(entry) { "Token was not verified, or was already acknowledged" }
        return try {
            val mac = entry.key.use { ackMac(it, token, status) }
            AckBody(status, mac).toFrame(token.domainId)
        } finally {
            val closeNow = synchronized(awaitingAck) {
                entry.activeAcks--
                entry.activeAcks == 0 && (entry.refs <= 0 || entry.evicted)
            }
            if (closeNow) entry.key.close()
        }
    }

    /** A verifier never sends tokens, so no ACK is meant for it. */
    override fun verifyAck(sentToken: Frame, ack: Frame): AckStatus? = null

    /** Wipes keys kept for ACKs. Does not close the key source or the store. */
    override fun close(): Unit = synchronized(awaitingAck) {
        awaitingAck.values.forEach {
            it.evicted = true
            if (it.activeAcks == 0) it.key.close()
        }
        awaitingAck.clear()
    }

    private fun findKey(
        token: Frame,
        body: TokenBody,
        bucket: Long,
        now: Long,
        computeMac: (ByteArray, Frame, Long) -> ByteArray,
    ): TokenKey? {
        var match: TokenKey? = null
        for (key in keys.keysFor(purpose, token.domainId, body.subjectId, now)) {
            val computed = key.use { computeMac(it, token, bucket) }
            val eq = MessageDigest.isEqual(computed, body.mac)
            if (match == null && eq) match = key else key.close()
        }
        return match
    }

    private fun remember(token: Frame, key: TokenKey) = synchronized(awaitingAck) {
        val existing = awaitingAck[token]
        if (existing != null) {
            existing.refs++
            key.close()
            // Move to end so iteration order stays oldest-first.
            awaitingAck.remove(token)
            awaitingAck[token] = existing
            return
        }
        // Listeners that never acknowledge would otherwise collect keys forever.
        if (awaitingAck.size >= MAX_AWAITING_ACK) {
            awaitingAck.remove(awaitingAck.keys.first())?.let { oldest ->
                oldest.evicted = true
                if (oldest.activeAcks == 0) oldest.key.close()
            }
        }
        awaitingAck[token] = PendingKey(key)
    }

    private suspend fun pruneIfDue(now: Long) {
        if (!config.retention.isFinite()) return
        val shouldPrune = synchronized(this) {
            if (pruning) return@synchronized false
            if (now < lastPruneCheckAt) nextPruneAt = Long.MIN_VALUE
            lastPruneCheckAt = now
            if (now < nextPruneAt) return@synchronized false
            pruning = true
            true
        }
        if (!shouldPrune) return
        val retentionSeconds = config.retention.inWholeSeconds
        val expiredBefore = if (now < Long.MIN_VALUE + retentionSeconds) Long.MIN_VALUE else now - retentionSeconds
        try {
            store.prune(expiredBefore = expiredBefore)
            synchronized(this) {
                nextPruneAt = if (now > Long.MAX_VALUE - PRUNE_INTERVAL_SECONDS) Long.MAX_VALUE else now + PRUNE_INTERVAL_SECONDS
            }
        } finally {
            synchronized(this) { pruning = false }
        }
    }

    private companion object {
        const val MAX_AWAITING_ACK = 16
        const val PRUNE_INTERVAL_SECONDS = 3_600L
    }
}

/** The furthest that a one-byte window can be resolved without ambiguity: about an hour each way. */
private const val LOOKUP_BUCKETS = 127
