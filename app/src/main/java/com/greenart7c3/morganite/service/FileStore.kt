package com.greenart7c3.morganite.service

import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** One blob in a store, as listed for the file browser. */
data class StoredBlob(
    val hash: String,
    val file: File,
    val size: Long,
    val lastModified: Long,
)

interface FileStore {
    val size: StateFlow<Long>
    fun getFileByHash(hash: String): File?
    fun saveBlob(bytes: ByteArray): String
    fun moveFile(tempFile: File, hash: String)
    fun detectMimeType(file: File): String
    fun clear()

    /** Every cached blob, newest first. Does not touch the files, so the LRU order is kept. */
    fun list(): List<StoredBlob>

    /** Removes one cached blob. Returns false when it was not there. */
    fun delete(hash: String): Boolean
}
