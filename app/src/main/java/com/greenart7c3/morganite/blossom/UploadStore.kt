package com.greenart7c3.morganite.blossom

import android.annotation.SuppressLint
import android.content.Context
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.service.AndroidFileStore
import com.greenart7c3.morganite.service.StoredBlob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class UploadStore(context: Context) {
    private val uploadDir = File(context.filesDir, "uploads")
    private val lock = Any()

    private val _size = MutableStateFlow(0L)
    val size: StateFlow<Long> = _size.asStateFlow()

    init {
        uploadDir.mkdirs()
        _size.value = uploadDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun get(hash: String): File? {
        val file = File(uploadDir, hash)
        return if (file.exists() && file.isFile) file else null
    }

    fun exists(hash: String): Boolean = get(hash) != null

    fun list(): List<StoredBlob> = AndroidFileStore.listBlobs(uploadDir)

    fun put(tempFile: File, hash: String): Boolean {
        try {
            val incomingSize = tempFile.length()
            synchronized(lock) {
                val target = File(uploadDir, hash)
                if (target.exists()) {
                    tempFile.delete()
                    return false
                }
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                _size.value += incomingSize
                return true
            }
        } catch (e: IOException) {
            if (tempFile.exists()) tempFile.delete()
            MorganiteLog.e(Morganite.TAG, "Could not store upload $hash", e)
            throw e
        }
    }

    fun delete(hash: String): Boolean {
        synchronized(lock) {
            val file = File(uploadDir, hash)
            if (!file.exists()) return false
            val size = file.length()
            val deleted = file.delete()
            if (deleted) {
                _size.value = (_size.value - size).coerceAtLeast(0L)
            }
            return deleted
        }
    }

    fun hasSpaceFor(bytes: Long): Boolean = bytes <= availableBytes()

    @SuppressLint("UsableSpace")
    fun availableBytes(): Long = (uploadDir.usableSpace - MIN_FREE_SPACE_BYTES).coerceAtLeast(0L)

    companion object {
        private const val MIN_FREE_SPACE_BYTES = 100L * 1024L * 1024L
    }
}
