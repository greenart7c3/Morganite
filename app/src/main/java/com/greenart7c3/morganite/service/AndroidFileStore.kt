package com.greenart7c3.morganite.service

import android.content.Context
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.logs.MorganiteLog
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.apache.tika.Tika

class AndroidFileStore(
    context: Context,
) : FileStore {
    private val blobDir = File(context.filesDir, "blobs")
    private val lock = Any()
    private val tika = Tika()

    private val _size = MutableStateFlow(0L)
    override val size: StateFlow<Long> = _size.asStateFlow()

    init {
        blobDir.mkdirs()
        _size.value = blobDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    override fun getFileByHash(hash: String): File? {
        val file = File(blobDir, hash)
        if (file.exists() && file.isFile) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        return null
    }

    override fun moveFile(tempFile: File, hash: String) {
        try {
            val incomingSize = tempFile.length()
            synchronized(lock) {
                val target = File(blobDir, hash)
                val replacedSize = if (target.exists()) target.length() else 0L
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                _size.value += incomingSize - replacedSize
                pruneIfNeededLocked()
            }
        } catch (e: IOException) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        }
    }

    @Suppress("NoComments")
    override fun detectMimeType(file: File): String = MimeSniffer.sniff(file) ?: try {
        // Tika's XML/HTML detector hits missing javax.xml.stream classes on Android (NoClassDefFoundError).
        tika.detect(file)
    } catch (t: Throwable) {
        MorganiteLog.w(Morganite.TAG, "Could not detect the MIME type of ${file.name}: $t")
        OCTET_STREAM
    }

    override fun clear() {
        synchronized(lock) {
            blobDir.listFiles()?.forEach { it.delete() }
            _size.value = 0L
        }
    }

    override fun list(): List<StoredBlob> = listBlobs(blobDir)

    override fun delete(hash: String): Boolean {
        synchronized(lock) {
            val file = File(blobDir, hash)
            if (!file.isFile) return false
            val size = file.length()
            val deleted = file.delete()
            if (deleted) {
                _size.value = (_size.value - size).coerceAtLeast(0L)
            }
            return deleted
        }
    }

    private fun pruneIfNeededLocked() {
        if (_size.value <= MAX_CACHE_SIZE_BYTES) return

        val files = blobDir.listFiles() ?: return
        var remainingSize = files.sumOf { it.length() }
        val sortedFiles = files.sortedBy { it.lastModified() }

        for (file in sortedFiles) {
            if (remainingSize <= PRUNE_TARGET_SIZE_BYTES) break
            val fileSize = file.length()
            if (file.delete()) {
                remainingSize -= fileSize
            }
        }
        _size.value = remainingSize
    }

    companion object {
        fun listBlobs(dir: File): List<StoredBlob> {
            val files = dir.listFiles() ?: return emptyList()
            return files
                .filter { it.isFile && BLOB_NAME.matches(it.name) }
                .map { StoredBlob(hash = it.name, file = it, size = it.length(), lastModified = it.lastModified()) }
                .sortedByDescending { it.lastModified }
        }

        private val BLOB_NAME = Regex("^[0-9a-f]{64}$")
        private const val MAX_CACHE_SIZE_BYTES = 1024L * 1024L * 1024L
        private const val PRUNE_TARGET_SIZE_BYTES = 850L * 1024L * 1024L
        private const val OCTET_STREAM = "application/octet-stream"
    }
}
