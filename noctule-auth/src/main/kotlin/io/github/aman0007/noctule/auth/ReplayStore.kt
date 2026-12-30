package io.github.aman0007.noctule.auth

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
    private val subjectCounts = HashMap<Long, Int>()
    private val unsyncedEntries = HashMap<RedemptionId, Redemption>()

    override suspend fun redeem(redemption: Redemption, policy: RedemptionPolicy): Boolean = synchronized(entries) {
        if (isUsed(redemption.id, policy)) return false
        entries[redemption.id] = Entry(redemption)
        unsyncedEntries[redemption.id] = redemption
        val sk = subjectKey(redemption.id)
        subjectCounts[sk] = (subjectCounts[sk] ?: 0) + 1
        true
    }

    override suspend fun isRedeemed(id: RedemptionId, policy: RedemptionPolicy): Boolean =
        synchronized(entries) { isUsed(id, policy) }

    private fun isUsed(id: RedemptionId, policy: RedemptionPolicy) = when (policy) {
        RedemptionPolicy.SingleUse -> (subjectCounts[subjectKey(id)] ?: 0) > 0
        RedemptionPolicy.MultiUse -> id in entries
    }

    override suspend fun prune(expiredBefore: Long): Int = synchronized(entries) {
        var removed = 0
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (id, entry) = iterator.next()
            if (entry.redemption.expiresAt < expiredBefore && (entry.synced || !keepUntilSynced)) {
                iterator.remove()
                unsyncedEntries.remove(id)
                val sk = subjectKey(id)
                val remaining = (subjectCounts[sk] ?: 1) - 1
                if (remaining <= 0) subjectCounts.remove(sk) else subjectCounts[sk] = remaining
                removed++
            }
        }
        removed
    }

    override suspend fun unsynced(limit: Int): List<Redemption> = synchronized(entries) {
        require(limit >= 0) { "limit must not be negative: $limit" }
        if (limit == 0 || unsyncedEntries.isEmpty()) return emptyList()
        val heap = java.util.PriorityQueue<Redemption>(
            minOf(limit, unsyncedEntries.size),
            Comparator { a, b -> b.redeemedAt.compareTo(a.redeemedAt) },
        )
        var maxInHeap = Long.MIN_VALUE
        for (redemption in unsyncedEntries.values) {
            if (heap.size < limit) {
                heap.add(redemption)
                if (redemption.redeemedAt > maxInHeap) maxInHeap = redemption.redeemedAt
            } else if (redemption.redeemedAt < maxInHeap) {
                heap.poll()
                heap.add(redemption)
                maxInHeap = heap.peek()?.redeemedAt ?: Long.MIN_VALUE
            }
        }
        val out = ArrayList<Redemption>(heap.size)
        while (heap.isNotEmpty()) out.add(heap.poll()!!)
        out.reverse()
        out
    }

    override suspend fun markSynced(ids: Collection<RedemptionId>): Unit = synchronized(entries) {
        for (id in ids) {
            entries[id]?.synced = true
            unsyncedEntries.remove(id)
        }
    }

    private fun subjectKey(id: RedemptionId): Long =
        (id.domainId.toLong() shl 48) or (id.subjectId and 0xFFFF_FFFF_FFFFL)
}
