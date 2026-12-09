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
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "uploads", primaryKeys = ["sha256", "pubkey"])
data class UploadEntity(
    val sha256: String,
    val pubkey: String,
    val size: Long,
    val type: String,
    val uploaded: Long,
)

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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUploadIfAbsent(entity: UploadEntity)

    @Query(
        "SELECT * FROM uploads WHERE pubkey = :pubkey AND uploaded >= :since AND uploaded <= :until " +
            "ORDER BY uploaded DESC, sha256 DESC LIMIT :limit",
    )
    suspend fun listByPubkey(pubkey: String, since: Long, until: Long, limit: Int): List<UploadEntity>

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

    @Query("SELECT * FROM uploads ORDER BY uploaded DESC")
    fun observeAll(): Flow<List<UploadEntity>>

    @Query("DELETE FROM uploads WHERE sha256 = :sha256")
    suspend fun deleteAllOwners(sha256: String)
}

@Dao
interface ReportDao {
    @Query("SELECT COUNT(*) FROM reports WHERE sha256 = :sha256")
    fun observeReportCount(sha256: String): Flow<Int>

    @Query("DELETE FROM reports WHERE sha256 = :sha256")
    suspend fun deleteAllReports(sha256: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReport(entity: ReportEntity)

    @Query("DELETE FROM reports WHERE sha256 = :sha256 AND reporterPubkey = :reporterPubkey")
    suspend fun deleteReportsBy(sha256: String, reporterPubkey: String)

    @Query("SELECT COUNT(*) FROM reports WHERE sha256 = :sha256")
    suspend fun reportCount(sha256: String): Int
}

@Database(entities = [UploadEntity::class, ReportEntity::class], version = 1, exportSchema = false)
abstract class BlossomDatabase : RoomDatabase() {
    abstract fun uploadDao(): UploadDao

    abstract fun reportDao(): ReportDao

    suspend fun deleteBlob(sha256: String) {
        withTransaction {
            uploadDao().deleteAllOwners(sha256)
            reportDao().deleteAllReports(sha256)
        }
    }

    companion object {
        @Volatile
        private var instance: BlossomDatabase? = null

        fun getInstance(context: Context): BlossomDatabase = instance ?: synchronized(this) {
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
