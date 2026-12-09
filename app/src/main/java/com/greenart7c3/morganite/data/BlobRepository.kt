package com.greenart7c3.morganite.data

import com.greenart7c3.morganite.SERVER_PORT
import com.greenart7c3.morganite.blossom.BlossomDatabase
import com.greenart7c3.morganite.blossom.UploadEntity
import com.greenart7c3.morganite.blossom.UploadStore
import com.greenart7c3.morganite.service.FileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.File

enum class BlobSource { UPLOADS, CACHE }

data class BrowsedBlob(
    val hash: String,
    val file: File,
    val size: Long,
    val timestamp: Long,
    val recordedType: String?,
    val owners: List<String>,
    val source: BlobSource,
)

interface BlobRepository {
    fun observeUploads(): Flow<List<BrowsedBlob>>
    fun observeCache(): Flow<List<BrowsedBlob>>
    fun observeReportCount(hash: String): Flow<Int>
    suspend fun deleteBlob(blob: BrowsedBlob)
    fun urlFor(blob: BrowsedBlob, mimeType: String?): String?
    fun detectMimeType(file: File): String
}

class AppBlobRepository(
    private val blossomDatabase: BlossomDatabase,
    private val uploadStore: UploadStore,
    private val fileStore: FileStore,
    private val blossomUrlFor: (hash: String, mimeType: String) -> String,
) : BlobRepository {
    override fun observeUploads(): Flow<List<BrowsedBlob>> = combine(
        blossomDatabase.uploadDao().observeAll(),
        uploadStore.size,
    ) { rows, _ -> rows }
        .map { rows ->
            val byHash: Map<String, List<UploadEntity>> = rows.groupBy { it.sha256 }
            uploadStore.list().map { stored ->
                val owners = byHash[stored.hash].orEmpty()
                BrowsedBlob(
                    hash = stored.hash,
                    file = stored.file,
                    size = stored.size,
                    timestamp = owners.minOfOrNull { it.uploaded }?.let { it * 1000 } ?: stored.lastModified,
                    recordedType = owners.firstOrNull()?.type,
                    owners = owners.map { it.pubkey },
                    source = BlobSource.UPLOADS,
                )
            }.sortedByDescending { it.timestamp }
        }
        .flowOn(Dispatchers.IO)

    override fun observeCache(): Flow<List<BrowsedBlob>> = fileStore.size
        .map {
            fileStore.list().map { stored ->
                BrowsedBlob(
                    hash = stored.hash,
                    file = stored.file,
                    size = stored.size,
                    timestamp = stored.lastModified,
                    recordedType = null,
                    owners = emptyList(),
                    source = BlobSource.CACHE,
                )
            }
        }
        .flowOn(Dispatchers.IO)

    override fun observeReportCount(hash: String): Flow<Int> = blossomDatabase.uploadDao().observeReportCount(hash)

    override suspend fun deleteBlob(blob: BrowsedBlob) {
        when (blob.source) {
            BlobSource.UPLOADS -> deleteUploadedBlobRowsBeforeFile(blob.hash)
            BlobSource.CACHE -> fileStore.delete(blob.hash)
        }
    }

    override fun urlFor(blob: BrowsedBlob, mimeType: String?): String? = when (blob.source) {
        BlobSource.UPLOADS -> mimeType?.let { blossomUrlFor(blob.hash, it) }
        BlobSource.CACHE -> "http://localhost:$SERVER_PORT/${blob.hash}"
    }

    override fun detectMimeType(file: File): String = fileStore.detectMimeType(file)

    private suspend fun deleteUploadedBlobRowsBeforeFile(hash: String) {
        blossomDatabase.uploadDao().deleteBlob(hash)
        uploadStore.delete(hash)
    }
}
