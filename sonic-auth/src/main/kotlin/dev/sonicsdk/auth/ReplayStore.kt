package dev.sonicsdk.auth

public data class RedemptionId(val domainId: Int, val subjectId: Long, val nonce: Int)

public data class Redemption(
    val id: RedemptionId,
    /** Unix seconds. */
    val redeemedAt: Long,
    /** Unix seconds from which the token is refused for its age alone. */
    val expiresAt: Long,
)

/**
 * The ledger of redeemed tokens. Implementations must be thread-safe.
 *
 * Each ledger only knows its own redemptions. Two validators that do not share one can both accept
 * the same token until it expires.
 */
public interface ReplayStore {
    /**
     * Records [redemption] and returns true, or returns false and changes nothing if its ID is
     * already recorded. Atomic, and durable before it returns.
     */
    public suspend fun redeem(redemption: Redemption): Boolean

    public suspend fun isRedeemed(id: RedemptionId): Boolean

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

    override suspend fun redeem(redemption: Redemption): Boolean = synchronized(entries) {
        if (redemption.id in entries) return false
        entries[redemption.id] = Entry(redemption)
        true
    }

    override suspend fun isRedeemed(id: RedemptionId): Boolean = synchronized(entries) { id in entries }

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
