package com.greenart7c3.morganite.blossom

import android.annotation.SuppressLint
import android.content.Context
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.Morganite
import com.greenart7c3.morganite.service.AndroidFileStore
import com.greenart7c3.morganite.service.StoredBlob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Blobs uploaded to this device's Blossom server, in `files/uploads/<sha256>`.
 *
 * Deliberately a separate store from the [com.greenart7c3.morganite.service.FileStore]
 * cache: the cache is an LRU that evicts whatever it likes, while an upload is
 * user data that must survive until its owner deletes it.
 */
class UploadStore(context: Context) {
    private val uploadDir = File(context.filesDir, "uploads")

    // Guards writes/deletes and the tracked size so concurrent uploads don't race
    // each other or the tracked size.
    private val lock = Any()

    private val _size = MutableStateFlow(0L)
    val size: StateFlow<Long> = _size.asStateFlow()

    init {
        uploadDir.mkdirs()
        _size.value = uploadDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun get(hash: String): File? {
        val file = File(uploadDir, hash)
        // Unlike the cache, an upload is never "touched" on read: its lastModified
        // is not used for eviction, and keeping it stable makes it easier to see
        // when a blob was received.
        return if (file.exists() && file.isFile) file else null
    }

    fun exists(hash: String): Boolean = get(hash) != null

    /** Every stored upload, newest first. */
    fun list(): List<StoredBlob> = AndroidFileStore.listBlobs(uploadDir)

    /**
     * Moves an already-hashed temp file into the store. Returns true when the blob
     * was newly stored, false when it was already there (same hash, so same bytes:
     * the existing file is kept and the temp file dropped). Decided under the lock,
     * so two concurrent uploads of one blob cannot both report "created".
     */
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

    /** True when [bytes] more can be stored without filling the device up. */
    fun hasSpaceFor(bytes: Long): Boolean = bytes <= availableBytes()

    /**
     * How many bytes one more blob may take: the free space minus the reserve.
     * Bodies are streamed against this limit, so an upload or mirror without a
     * (truthful) length cannot fill the device up either.
     */
    @SuppressLint("UsableSpace")
    fun availableBytes(): Long = (uploadDir.usableSpace - MIN_FREE_SPACE_BYTES).coerceAtLeast(0L)

    companion object {
        /** Keep at least 100 MB free on the device for everything else. */
        private const val MIN_FREE_SPACE_BYTES = 100L * 1024L * 1024L
    }
}
