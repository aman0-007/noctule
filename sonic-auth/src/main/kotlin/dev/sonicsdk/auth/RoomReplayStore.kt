package dev.sonicsdk.auth

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction

/**
 * A ledger that survives restarts. Use one per database file and app process, and [close] it when
 * done. Holds ticket IDs but no keys.
 */
public class RoomReplayStore(
    context: Context,
    databaseName: String = "sonic-replay.db",
    /**
     * Never forget a redemption that has not been uploaded. Set to false if the app does not call
     * [markSynced], or the database grows forever.
     */
    private val keepUntilSynced: Boolean = true,
) : ReplayStore, AutoCloseable {
    private val database = Room.databaseBuilder(context.applicationContext, ReplayDatabase::class.java, databaseName)
        // Write-ahead logging may lose the last commits in a power cut, which would allow a replay.
        .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
        .build()
    private val dao = database.redemptions()

    // The primary key makes this atomic: SQLite ignores the second insert.
    override suspend fun redeem(redemption: Redemption): Boolean = dao.insert(redemption.toEntity()) != IGNORED

    override suspend fun isRedeemed(id: RedemptionId): Boolean = dao.exists(id.domainId, id.subjectId, id.nonce)

    override suspend fun prune(expiredBefore: Long): Int = dao.prune(expiredBefore, includeUnsynced = !keepUntilSynced)

    override suspend fun unsynced(limit: Int): List<Redemption> = dao.unsynced(limit).map { it.toRedemption() }

    override suspend fun markSynced(ids: Collection<RedemptionId>): Unit = dao.markAllSynced(ids)

    override fun close(): Unit = database.close()

    private companion object {
        const val IGNORED = -1L
    }
}

@Entity(
    tableName = "redemptions",
    primaryKeys = ["domainId", "subjectId", "nonce"],
    indices = [Index("synced", "redeemedAt"), Index("expiresAt")],
)
internal data class RedemptionEntity(
    val domainId: Int,
    val subjectId: Long,
    val nonce: Int,
    val redeemedAt: Long,
    val expiresAt: Long,
    val synced: Boolean,
) {
    fun toRedemption() = Redemption(RedemptionId(domainId, subjectId, nonce), redeemedAt, expiresAt)
}

private fun Redemption.toEntity() =
    RedemptionEntity(id.domainId, id.subjectId, id.nonce, redeemedAt, expiresAt, synced = false)

@Dao
internal abstract class RedemptionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(redemption: RedemptionEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM redemptions WHERE domainId = :domainId AND subjectId = :subjectId AND nonce = :nonce)")
    abstract suspend fun exists(domainId: Int, subjectId: Long, nonce: Int): Boolean

    @Query("DELETE FROM redemptions WHERE expiresAt < :expiredBefore AND (synced OR :includeUnsynced)")
    abstract suspend fun prune(expiredBefore: Long, includeUnsynced: Boolean): Int

    @Query("SELECT * FROM redemptions WHERE NOT synced ORDER BY redeemedAt LIMIT :limit")
    abstract suspend fun unsynced(limit: Int): List<RedemptionEntity>

    @Query("UPDATE redemptions SET synced = 1 WHERE domainId = :domainId AND subjectId = :subjectId AND nonce = :nonce")
    abstract suspend fun markSynced(domainId: Int, subjectId: Long, nonce: Int)

    @Transaction
    open suspend fun markAllSynced(ids: Collection<RedemptionId>) {
        for (id in ids) markSynced(id.domainId, id.subjectId, id.nonce)
    }
}

@Database(entities = [RedemptionEntity::class], version = 1)
internal abstract class ReplayDatabase : RoomDatabase() {
    abstract fun redemptions(): RedemptionDao
}
