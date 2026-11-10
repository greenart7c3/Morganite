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
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUpload(entity: UploadEntity)

    @Query("SELECT * FROM uploads WHERE sha256 = :sha256 LIMIT 1")
    suspend fun get(sha256: String): UploadEntity?

    @Query("SELECT pubkey FROM uploads WHERE sha256 = :sha256")
    suspend fun owners(sha256: String): List<String>

    @Query("SELECT * FROM uploads WHERE pubkey = :pubkey AND uploaded >= :since AND uploaded <= :until ORDER BY uploaded DESC")
    suspend fun listByPubkey(pubkey: String, since: Long, until: Long): List<UploadEntity>

    @Query("DELETE FROM uploads WHERE sha256 = :sha256 AND pubkey = :pubkey")
    suspend fun deleteOwner(sha256: String, pubkey: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReport(entity: ReportEntity)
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
