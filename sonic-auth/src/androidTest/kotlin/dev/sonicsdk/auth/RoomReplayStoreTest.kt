package dev.sonicsdk.auth

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RoomReplayStoreTest : ReplayStoreContract() {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val opened = mutableListOf<RoomReplayStore>()

    override fun store(keepUntilSynced: Boolean) =
        RoomReplayStore(context, DATABASE, keepUntilSynced).also { opened += it }

    @Before
    fun deleteOldDatabase() {
        context.deleteDatabase(DATABASE)
    }

    @After
    fun closeAndDelete() {
        opened.forEach(RoomReplayStore::close)
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun redemptionsSurviveReopening() = runBlocking {
        val before = store(keepUntilSynced = true)
        before.redeem(redemption(1))
        before.redeem(redemption(2))
        before.markSynced(listOf(redemption(2).id))
        before.close()

        val after = store(keepUntilSynced = true)
        assertFalse(after.redeem(redemption(1)))
        assertFalse(after.redeem(redemption(2)))
        assertEquals(listOf(redemption(1)), after.unsynced(10))
    }

    @Test
    fun redemptionsAreOnDiskWithoutACleanClose() = runBlocking {
        store(keepUntilSynced = true).redeem(redemption(1))
        assertFalse(store(keepUntilSynced = true).redeem(redemption(1)))
    }

    @Test
    fun twoConnectionsToOneFileAdmitExactlyOne() = runBlocking {
        val stores = listOf(store(keepUntilSynced = true), store(keepUntilSynced = true))
        repeat(10) { round ->
            val wins = (1..16).map { i ->
                async(Dispatchers.Default) { stores[i % 2].redeem(redemption(round.toLong())) }
            }.awaitAll()
            assertEquals(1, wins.count { it }, "round $round")
        }
    }

    @Test
    fun verifierRefusesAReplayAfterARestart() = runBlocking {
        val issuer = IssuerKey(7, ByteArray(32) { 1 }, 0, Long.MAX_VALUE)
        val signer = TokenSigner(issuer.derive(TokenPurpose.TICKET, 42))
        val token = signer.newToken()

        val before = store(keepUntilSynced = true)
        val first = TokenVerifier(IssuerKeyRing(listOf(issuer)), before)
        assertEquals("VERIFIED", first.verify(token).status())
        before.close()

        val second = TokenVerifier(IssuerKeyRing(listOf(issuer)), store(keepUntilSynced = true))
        assertEquals("ALREADY_REDEEMED", second.verify(token).status())
        val ack = second.createAck(token, dev.sonicsdk.core.wire.AckStatus.ALREADY_REDEEMED)
        assertEquals("ALREADY_REDEEMED", signer.verifyAck(token, ack)?.name)
    }

    @Test
    fun redemptionFitsInTheAckTurnaround() = runBlocking {
        val store = store(keepUntilSynced = false)
        for (i in 0L until 2_000) store.redeem(redemption(i, expiresAt = i))
        val timesMs = (0L until 50).map {
            val startedAt = SystemClock.elapsedRealtimeNanos()
            store.redeem(redemption(10_000 + it))
            (SystemClock.elapsedRealtimeNanos() - startedAt) / 1e6
        }.sorted()
        val pruneStartedAt = SystemClock.elapsedRealtimeNanos()
        assertTrue(store.prune(expiredBefore = 1_990) >= 1_990)
        val pruneMs = (SystemClock.elapsedRealtimeNanos() - pruneStartedAt) / 1e6
        Log.i("SonicAuthTest", "redeem median=${timesMs[25]} ms worst=${timesMs.last()} ms, prune 1990 rows=$pruneMs ms")
        assertTrue(timesMs[25] < 200, "median ${timesMs[25]} ms")
    }

    private fun dev.sonicsdk.core.auth.AuthResult.status() =
        assertIs<dev.sonicsdk.core.auth.AuthResult.Authentic>(this).status.name

    private companion object {
        const val DATABASE = "replay-test.db"
    }
}
