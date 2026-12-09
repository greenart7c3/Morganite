package com.greenart7c3.morganite.service

import kotlinx.coroutines.flow.StateFlow
import java.io.File

data class StoredBlob(
    val hash: String,
    val file: File,
    val size: Long,
    val lastModified: Long,
)

interface FileStore {
    val size: StateFlow<Long>
    fun getFileByHash(hash: String): File?
    fun moveFile(tempFile: File, hash: String)
    fun detectMimeType(file: File): String
    fun clear()
    fun list(): List<StoredBlob>
    fun delete(hash: String): Boolean
}
