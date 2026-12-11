package com.greenart7c3.morganite.service

import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal class ThumbnailDiskCache(
    private val dir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val pruneTargetBytes: Long = (maxBytes * PRUNE_TARGET_RATIO).toLong(),
    private val touchIntervalMs: Long = DEFAULT_TOUCH_INTERVAL_MS,
) {
    private val writesSincePrune = AtomicInteger(0)
    private val tempCounter = AtomicLong(0L)
    private val pruneLock = Any()

    fun get(hash: String): File? {
        val file = File(dir, fileName(hash))
        if (!file.isFile || file.length() <= 0L) return null
        val now = System.currentTimeMillis()
        if (now - file.lastModified() >= touchIntervalMs) {
            file.setLastModified(now)
        }
        return file
    }

    fun put(hash: String, writer: (OutputStream) -> Boolean): File? {
        if (!dir.exists()) dir.mkdirs()
        val temp = File(dir, "$hash.${tempCounter.incrementAndGet()}$TEMP_EXT")
        val target = File(dir, fileName(hash))
        val written = runCatching {
            temp.outputStream().buffered().use(writer)
        }.getOrDefault(false)
        if (!written || temp.length() <= 0L) {
            temp.delete()
            return null
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            return target.takeIf { it.isFile && it.length() > 0L }
        }
        if (writesSincePrune.incrementAndGet() >= PRUNE_EVERY_WRITES) {
            writesSincePrune.set(0)
            pruneIfNeeded()
        }
        return target
    }

    fun delete(hash: String) {
        File(dir, fileName(hash)).delete()
    }

    fun retainOnly(keepHashes: Set<String>) {
        synchronized(pruneLock) {
            val allFiles = dir.listFiles() ?: return
            for (file in allFiles) {
                if (!file.isFile) continue
                val hash = file.name.removeSuffix(THUMB_EXT)
                if (!file.name.endsWith(THUMB_EXT) || hash !in keepHashes) {
                    file.delete()
                }
            }
            writesSincePrune.set(0)
        }
    }

    fun pruneIfNeeded() {
        synchronized(pruneLock) {
            val allFiles = dir.listFiles() ?: return
            val staleCutoff = System.currentTimeMillis() - STALE_TEMP_AGE_MS
            val thumbFiles = ArrayList<File>(allFiles.size)
            var totalBytes = 0L
            for (file in allFiles) {
                if (!file.isFile) continue
                if (file.name.endsWith(TEMP_EXT)) {
                    if (file.lastModified() < staleCutoff) file.delete()
                } else if (file.name.endsWith(THUMB_EXT)) {
                    thumbFiles.add(file)
                    totalBytes += file.length()
                }
            }
            if (totalBytes <= maxBytes) return
            val oldestFirst = thumbFiles.sortedBy { it.lastModified() }
            for (file in oldestFirst) {
                if (totalBytes <= pruneTargetBytes) break
                val size = file.length()
                if (file.delete()) {
                    totalBytes -= size
                }
            }
        }
    }

    private fun fileName(hash: String): String = "$hash$THUMB_EXT"

    companion object {
        private const val THUMB_EXT = ".thumb"
        private const val TEMP_EXT = ".tmp"
        private const val DEFAULT_MAX_BYTES = 32L * 1024L * 1024L
        private const val PRUNE_TARGET_RATIO = 0.75
        private const val PRUNE_EVERY_WRITES = 64
        private const val DEFAULT_TOUCH_INTERVAL_MS = 60L * 1000L
        private const val STALE_TEMP_AGE_MS = 5L * 60L * 1000L
    }
}
