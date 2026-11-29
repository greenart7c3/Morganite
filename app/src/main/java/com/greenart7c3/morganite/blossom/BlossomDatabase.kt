package com.greenart7c3.morganite.blossom

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * One owner of one stored blob. A blob may be uploaded by several pubkeys, so the
 * primary key is the pair: deleting it only removes that owner, and the file is
 * dropped once the last owner is gone.
 */
@Entity(tableName = "uploads", primaryKeys = ["sha256", "pubkey"])
data class UploadEntity(
    val sha256: String,
    val pubkey: String,
    val size: Long,
    val type: String,
    val uploaded: Long,
)

/**
 * A NIP-56 report (BUD-09) about one of the stored blobs. One event can name
 * several blobs (several `x` tags), so the key is the event id plus that hash.
 */
@Entity(tableName = "reports", primaryKeys = ["id", "sha256"])
data class ReportEntity(
    val id: String,
    val reporterPubkey: String,
    val sha256: String,
    val reportType: String,
    val content: String,
    val createdAt: Long,
    val eventJson: String,
)

@Dao
interface UploadDao {
    @Query("SELECT * FROM uploads WHERE sha256 = :sha256 LIMIT 1")
    suspend fun get(sha256: String): UploadEntity?

    @Query("SELECT pubkey FROM uploads WHERE sha256 = :sha256")
    suspend fun owners(sha256: String): List<String>

    @Query("SELECT * FROM uploads WHERE sha256 = :sha256 AND pubkey = :pubkey LIMIT 1")
    suspend fun getOwned(sha256: String, pubkey: String): UploadEntity?

    /** Adds an owner row unless that owner already has one (keeps its `uploaded`). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUploadIfAbsent(entity: UploadEntity)

    // BUD-12 paging. Rows often share an `uploaded` second, so the order is total:
    // `uploaded` then `sha256`, both descending. A negative limit means no limit.
    @Query(
        "SELECT * FROM uploads WHERE pubkey = :pubkey AND uploaded >= :since AND uploaded <= :until " +
            "ORDER BY uploaded DESC, sha256 DESC LIMIT :limit",
    )
    suspend fun listByPubkey(pubkey: String, since: Long, until: Long, limit: Int): List<UploadEntity>

    // The page after the cursor row (`cursorUploaded`, `cursorSha256`), excluding it.
    @Query(
        "SELECT * FROM uploads WHERE pubkey = :pubkey AND uploaded >= :since AND uploaded <= :until " +
            "AND (uploaded < :cursorUploaded OR (uploaded = :cursorUploaded AND sha256 < :cursorSha256)) " +
            "ORDER BY uploaded DESC, sha256 DESC LIMIT :limit",
    )
    suspend fun listByPubkeyAfter(
        pubkey: String,
        since: Long,
        until: Long,
        cursorUploaded: Long,
        cursorSha256: String,
        limit: Int,
    ): List<UploadEntity>

    @Query("DELETE FROM uploads WHERE sha256 = :sha256 AND pubkey = :pubkey")
    suspend fun deleteOwner(sha256: String, pubkey: String)

    /** Every owner row, for the file browser. Re-emits whenever an upload is added or removed. */
    @Query("SELECT * FROM uploads ORDER BY uploaded DESC")
    fun observeAll(): Flow<List<UploadEntity>>

    @Query("SELECT COUNT(*) FROM reports WHERE sha256 = :sha256")
    fun observeReportCount(sha256: String): Flow<Int>

    /** Drops a blob from the database entirely: every owner and every report. */
    @Transaction
    suspend fun deleteBlob(sha256: String) {
        deleteAllOwners(sha256)
        deleteAllReports(sha256)
    }

    @Query("DELETE FROM uploads WHERE sha256 = :sha256")
    suspend fun deleteAllOwners(sha256: String)

    @Query("DELETE FROM reports WHERE sha256 = :sha256")
    suspend fun deleteAllReports(sha256: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReport(entity: ReportEntity)

    @Query("DELETE FROM reports WHERE sha256 = :sha256 AND reporterPubkey = :reporterPubkey")
    suspend fun deleteReportsBy(sha256: String, reporterPubkey: String)

    @Query("SELECT COUNT(*) FROM reports WHERE sha256 = :sha256")
    suspend fun reportCount(sha256: String): Int
}

/**
 * Blossom server metadata. Kept in its own database (instead of joining the log
 * database) so the existing `logs.db` schema needs no migration.
 */
@Database(entities = [UploadEntity::class, ReportEntity::class], version = 1, exportSchema = false)
abstract class BlossomDatabase : RoomDatabase() {
    abstract fun uploadDao(): UploadDao

    companion object {
        @Volatile
        private var instance: BlossomDatabase? = null

        fun getInstance(context: Context): BlossomDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BlossomDatabase::class.java,
                    "blossom.db",
                )
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
