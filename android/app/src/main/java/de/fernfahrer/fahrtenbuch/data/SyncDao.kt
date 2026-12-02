package de.fernfahrer.fahrtenbuch.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Verwaltungstabellen des Abgleichs (Kennungen, vorgemerkte Änderungen). */
@Dao
interface SyncDao {
    @Query("SELECT COUNT(*) FROM sync_outbox")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM sync_outbox")
    suspend fun pendingCount(): Int

    @Query("SELECT * FROM sync_outbox ORDER BY seq LIMIT :limit")
    suspend fun pending(limit: Int): List<SyncOutboxEntity>

    @Query("SELECT seq FROM sync_outbox WHERE tbl = :tbl AND `key` = :key")
    suspend fun pendingSeq(tbl: String, key: String): Long?

    @Query("DELETE FROM sync_outbox WHERE tbl = :tbl AND `key` = :key AND seq = :seq")
    suspend fun removePending(tbl: String, key: String, seq: Long)

    @Query("DELETE FROM sync_outbox WHERE tbl = :tbl AND `key` = :key")
    suspend fun dropPending(tbl: String, key: String)

    @Query(
        "INSERT OR REPLACE INTO sync_outbox (tbl, `key`, seq) " +
            "SELECT :tbl, :key, (SELECT IFNULL(MAX(seq), 0) + 1 FROM sync_outbox)",
    )
    suspend fun markPending(tbl: String, key: String)

    @Query("DELETE FROM sync_outbox")
    suspend fun clearPending()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addKnown(list: List<SyncKnownEntity>)

    @Query("SELECT COUNT(*) FROM sync_known WHERE tbl = :tbl AND `key` = :key")
    suspend fun isKnown(tbl: String, key: String): Int

    @Query("DELETE FROM sync_known")
    suspend fun clearKnown()

    @Query("SELECT syncId FROM sync_ids WHERE tbl = :tbl AND localId = :localId")
    suspend fun syncIdOf(tbl: String, localId: Long): String?

    @Query("SELECT localId FROM sync_ids WHERE tbl = :tbl AND syncId = :syncId")
    suspend fun localIdOf(tbl: String, syncId: String): Long?

    @Query("SELECT * FROM sync_ids WHERE tbl = :tbl")
    suspend fun idsOf(tbl: String): List<SyncIdEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putId(id: SyncIdEntity)

    @Query("DELETE FROM sync_ids WHERE tbl = :tbl AND localId = :localId")
    suspend fun removeId(tbl: String, localId: Long)

    @Query("INSERT OR IGNORE INTO sync_applying (id) VALUES (1)")
    suspend fun beginApplying()

    @Query("DELETE FROM sync_applying")
    suspend fun endApplying()
}
