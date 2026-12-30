package io.github.aman0007.noctule.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What every [ReplayStore] must do. */
abstract class ReplayStoreContract {
    abstract fun store(keepUntilSynced: Boolean): ReplayStore

    protected fun redemption(subject: Long, nonce: Int = 1, domain: Int = 7, at: Long = 1_000, expiresAt: Long = 1_060) =
        Redemption(RedemptionId(domain, subject, nonce), at, expiresAt)

    // Most tests are about single tokens.
    protected suspend fun ReplayStore.redeem(redemption: Redemption) = redeem(redemption, RedemptionPolicy.MultiUse)
    protected suspend fun ReplayStore.isRedeemed(id: RedemptionId) = isRedeemed(id, RedemptionPolicy.MultiUse)

    @Test
    fun redeemsOnceAndKeepsTheFirstRecord() = runBlocking {
        val store = store(keepUntilSynced = true)
        val first = redemption(1)
        assertFalse(store.isRedeemed(first.id))
        assertTrue(store.redeem(first))
        assertTrue(store.isRedeemed(first.id))
        assertFalse(store.redeem(first.copy(redeemedAt = 2_000, expiresAt = 9_000)))
        assertEquals(listOf(first), store.unsynced(10))
    }

    @Test
    fun domainSubjectAndNonceAreAllPartOfTheKey() = runBlocking {
        val store = store(keepUntilSynced = true)
        val all = listOf(
            redemption(1), redemption(2), redemption(1, nonce = 2), redemption(1, domain = 8),
            redemption(0xFFFF_FFFF_FFFF, nonce = Int.MIN_VALUE, domain = 0xFFFF),
        )
        for (item in all) assertTrue(store.redeem(item))
        for (item in all) assertFalse(store.redeem(item))
        assertEquals(all.toSet(), store.unsynced(10).toSet())
    }

    @Test
    fun singleUseBlocksTheSubjectWhateverTheNonce() = runBlocking {
        val store = store(keepUntilSynced = true)
        val single = RedemptionPolicy.SingleUse
        assertFalse(store.isRedeemed(redemption(1).id, single))
        assertTrue(store.redeem(redemption(1, nonce = 5), single))
        for (nonce in listOf(5, 6, 0, -1)) {
            assertFalse(store.redeem(redemption(1, nonce = nonce), single), "nonce $nonce")
            assertTrue(store.isRedeemed(redemption(1, nonce = nonce).id, single), "nonce $nonce")
        }
        assertTrue(store.redeem(redemption(2, nonce = 5), single))
        assertTrue(store.redeem(redemption(1, nonce = 5, domain = 8), single))
        assertEquals(redemption(1, nonce = 5), store.unsynced(10).first { it.id.subjectId == 1L && it.id.domainId == 7 })
        assertEquals(3, store.unsynced(10).size)
    }

    @Test
    fun singleUseAlsoSeesEarlierMultiUseRedemptions() = runBlocking {
        val store = store(keepUntilSynced = true)
        store.redeem(redemption(1, nonce = 5))
        assertFalse(store.redeem(redemption(1, nonce = 6), RedemptionPolicy.SingleUse))
    }

    @Test
    fun concurrentCopiesOfASingleUseTicketAdmitExactlyOne() = runBlocking {
        val store = store(keepUntilSynced = true)
        repeat(20) { round ->
            val wins = (1..32).map { nonce ->
                async(Dispatchers.Default) { store.redeem(redemption(round.toLong(), nonce), RedemptionPolicy.SingleUse) }
            }.awaitAll()
            assertEquals(1, wins.count { it }, "round $round")
        }
    }

    @Test
    fun concurrentRedemptionsOfOneTokenAdmitExactlyOne() = runBlocking {
        val store = store(keepUntilSynced = true)
        repeat(20) { round ->
            val wins = (1..32).map { async(Dispatchers.Default) { store.redeem(redemption(round.toLong())) } }.awaitAll()
            assertEquals(1, wins.count { it }, "round $round")
        }
    }

    @Test
    fun pruningForgetsOnlyWhatExpired() = runBlocking {
        val store = store(keepUntilSynced = false)
        for (i in 1L..5) store.redeem(redemption(i, expiresAt = 1_000 + i))
        assertEquals(2, store.prune(expiredBefore = 1_003))
        assertEquals(listOf(false, false, true, true, true), (1L..5).map { store.isRedeemed(redemption(it).id) })
        assertEquals(0, store.prune(expiredBefore = 1_003))
    }

    @Test
    fun pruningCanWaitForSync() = runBlocking {
        val store = store(keepUntilSynced = true)
        for (i in 1L..3) store.redeem(redemption(i))
        store.markSynced(listOf(redemption(2).id, redemption(99).id))
        assertEquals(1, store.prune(expiredBefore = 5_000))
        assertFalse(store.isRedeemed(redemption(2).id))
        assertEquals(listOf(1L, 3L), store.unsynced(10).map { it.id.subjectId }.sorted())
    }

    @Test
    fun syncDrainsOldestFirstInBatches() = runBlocking {
        val store = store(keepUntilSynced = true)
        for (i in listOf(3L, 1L, 2L)) store.redeem(redemption(i, at = 100 * i))
        val batch = store.unsynced(2)
        assertEquals(listOf(1L, 2L), batch.map { it.id.subjectId })
        store.markSynced(batch.map { it.id })
        assertEquals(listOf(3L), store.unsynced(2).map { it.id.subjectId })
        assertTrue(store.isRedeemed(batch.first().id), "synced is not forgotten")
        assertFalse(store.redeem(batch.first()), "synced is still redeemed")
    }
}
