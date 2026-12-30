package io.github.aman0007.noctule.auth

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
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * A ledger that survives restarts. Use one per database file and app process, and [close] it when
 * done. Holds ticket IDs but no keys.
 */
public class RoomReplayStore(
    context: Context,
    databaseName: String = "noctule-replay.db",
    /**
     * Never forget a redemption that has not been uploaded. Set to false if the app does not call
     * [markSynced], or the database grows forever.
     */
    private val keepUntilSynced: Boolean = true,
) : ReplayStore, AutoCloseable {
    private val database = Room.databaseBuilder(context.applicationContext, ReplayDatabase::class.java, databaseName)
        // WAL with synchronous=FULL fsyncs every commit across power cuts while avoiding TRUNCATE's
        // reader/writer blocking and extra journal overhead.
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .addCallback(
            object : RoomDatabase.Callback() {
                override fun onOpen(connection: SQLiteConnection) {
                    connection.execSQL("PRAGMA synchronous = FULL")
                }
            },
        )
        .build()
    private val dao = database.redemptions()

    // Each is a single statement, so SQLite makes it atomic, even between processes.
    override suspend fun redeem(redemption: Redemption, policy: RedemptionPolicy): Boolean = when (policy) {
        RedemptionPolicy.SingleUse -> with(redemption) {
            dao.insertIfSubjectIsNew(id.domainId, id.subjectId, id.nonce, redeemedAt, expiresAt)
        }
        RedemptionPolicy.MultiUse -> dao.insert(redemption.toEntity())
    } != NOT_INSERTED

    override suspend fun isRedeemed(id: RedemptionId, policy: RedemptionPolicy): Boolean = when (policy) {
        RedemptionPolicy.SingleUse -> dao.subjectExists(id.domainId, id.subjectId)
        RedemptionPolicy.MultiUse -> dao.exists(id.domainId, id.subjectId, id.nonce)
    }

    override suspend fun prune(expiredBefore: Long): Int = dao.prune(expiredBefore, includeUnsynced = !keepUntilSynced)

    override suspend fun unsynced(limit: Int): List<Redemption> {
        require(limit >= 0) { "limit must not be negative: $limit" }
        if (limit == 0) return emptyList()
        return dao.unsynced(limit).map { it.toRedemption() }
    }

    override suspend fun markSynced(ids: Collection<RedemptionId>) {
        if (ids.isEmpty()) return
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                usePrepared("UPDATE redemptions SET synced = 1 WHERE domainId = ? AND subjectId = ? AND nonce = ?") { stmt ->
                    for (id in ids) {
                        stmt.reset()
                        stmt.bindLong(1, id.domainId.toLong())
                        stmt.bindLong(2, id.subjectId)
                        stmt.bindLong(3, id.nonce.toLong())
                        stmt.step()
                    }
                }
            }
        }
    }

    override fun close(): Unit = database.close()

    private companion object {
        const val NOT_INSERTED = -1L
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

    @Query(
        """
        INSERT INTO redemptions (domainId, subjectId, nonce, redeemedAt, expiresAt, synced)
        SELECT :domainId, :subjectId, :nonce, :redeemedAt, :expiresAt, 0
        WHERE NOT EXISTS (SELECT 1 FROM redemptions WHERE domainId = :domainId AND subjectId = :subjectId)
        """,
    )
    abstract suspend fun insertIfSubjectIsNew(
        domainId: Int, subjectId: Long, nonce: Int, redeemedAt: Long, expiresAt: Long,
    ): Long

    @Query("SELECT EXISTS(SELECT 1 FROM redemptions WHERE domainId = :domainId AND subjectId = :subjectId)")
    abstract suspend fun subjectExists(domainId: Int, subjectId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM redemptions WHERE domainId = :domainId AND subjectId = :subjectId AND nonce = :nonce)")
    abstract suspend fun exists(domainId: Int, subjectId: Long, nonce: Int): Boolean

    @Query("DELETE FROM redemptions WHERE expiresAt < :expiredBefore AND (synced OR :includeUnsynced)")
    abstract suspend fun prune(expiredBefore: Long, includeUnsynced: Boolean): Int

    @Query("SELECT * FROM redemptions WHERE synced = 0 ORDER BY redeemedAt LIMIT :limit")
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
