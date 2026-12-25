package dev.sonicsdk.auth

public data class RedemptionId(val domainId: Int, val subjectId: Long, val nonce: Int)

public data class Redemption(
    val id: RedemptionId,
    /** Unix seconds. */
    val redeemedAt: Long,
    /** Unix seconds from which it is refused for its age alone, so the ledger may forget it. */
    val expiresAt: Long,
)

/** What a redemption uses up. */
public enum class RedemptionPolicy {
    /**
     * The whole ticket: `(domainId, subjectId)`. For tickets that admit once. A copy of the ticket on
     * another phone is refused after the first admission.
     */
    SingleUse,

    /**
     * One token: `(domainId, subjectId, nonce)`. For passes and broadcasts. The holder of the key can
     * make another token and be admitted again, and so can anyone the key was copied to.
     */
    MultiUse,
}

/**
 * The ledger of redeemed tokens. Implementations must be thread-safe.
 *
 * Each ledger only knows its own redemptions. Two validators that do not share one can both accept
 * the same token until it expires.
 */
public interface ReplayStore {
    /**
     * Records [redemption] and returns true, or returns false and changes nothing if [policy] finds
     * it already used. Atomic, and durable before it returns.
     */
    public suspend fun redeem(redemption: Redemption, policy: RedemptionPolicy): Boolean

    public suspend fun isRedeemed(id: RedemptionId, policy: RedemptionPolicy): Boolean

    /**
     * Forgets redemptions whose [Redemption.expiresAt] is before [expiredBefore], and returns how
     * many. Implementations may keep the ones that are not synced yet.
     */
    public suspend fun prune(expiredBefore: Long): Int

    /** Redemptions to upload, oldest first. */
    public suspend fun unsynced(limit: Int): List<Redemption>

    /** Call once the server has stored them. Unknown IDs are ignored. */
    public suspend fun markSynced(ids: Collection<RedemptionId>)
}

/**
 * A ledger that is lost when the process ends, after which unexpired tokens can be replayed. For
 * tests and for broadcast listeners. Validators need [RoomReplayStore].
 */
public class InMemoryReplayStore(private val keepUntilSynced: Boolean = false) : ReplayStore {
    private class Entry(val redemption: Redemption, var synced: Boolean = false)

    private val entries = LinkedHashMap<RedemptionId, Entry>()

    override suspend fun redeem(redemption: Redemption, policy: RedemptionPolicy): Boolean = synchronized(entries) {
        if (isUsed(redemption.id, policy)) return false
        entries[redemption.id] = Entry(redemption)
        true
    }

    override suspend fun isRedeemed(id: RedemptionId, policy: RedemptionPolicy): Boolean =
        synchronized(entries) { isUsed(id, policy) }

    private fun isUsed(id: RedemptionId, policy: RedemptionPolicy) = when (policy) {
        RedemptionPolicy.SingleUse -> entries.keys.any { it.domainId == id.domainId && it.subjectId == id.subjectId }
        RedemptionPolicy.MultiUse -> id in entries
    }

    override suspend fun prune(expiredBefore: Long): Int = synchronized(entries) {
        val before = entries.size
        entries.values.removeAll { it.redemption.expiresAt < expiredBefore && (it.synced || !keepUntilSynced) }
        before - entries.size
    }

    override suspend fun unsynced(limit: Int): List<Redemption> = synchronized(entries) {
        entries.values.filter { !it.synced }.map { it.redemption }.sortedBy { it.redeemedAt }.take(limit)
    }

    override suspend fun markSynced(ids: Collection<RedemptionId>): Unit = synchronized(entries) {
        for (id in ids) entries[id]?.synced = true
    }
}
