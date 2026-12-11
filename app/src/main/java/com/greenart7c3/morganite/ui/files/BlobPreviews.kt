package com.greenart7c3.morganite.ui.files

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import com.greenart7c3.morganite.service.ThumbnailDiskCache
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore as JvmSemaphore
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class BlobKind { IMAGE, VIDEO, AUDIO, TEXT, OTHER }

internal enum class PreviewSize(val maxPx: Int) {
    THUMBNAIL(256),
    DETAIL(1440),
}

internal data class CellPreview(
    val mimeType: String?,
    val bitmap: ImageBitmap?,
)

fun kindOf(mimeType: String?): BlobKind {
    val type = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return BlobKind.OTHER
    return when {
        type == "image/svg+xml" -> BlobKind.TEXT
        type.startsWith("image/") -> BlobKind.IMAGE
        type.startsWith("video/") -> BlobKind.VIDEO
        type.startsWith("audio/") -> BlobKind.AUDIO
        type.startsWith("text/") || type in TEXT_TYPES -> BlobKind.TEXT
        else -> BlobKind.OTHER
    }
}

internal fun hasVisualPreview(kind: BlobKind): Boolean = kind == BlobKind.IMAGE || kind == BlobKind.VIDEO || kind == BlobKind.AUDIO

private val TEXT_TYPES = setOf("application/json", "application/xml", "application/javascript")

object BlobPreviews {
    private const val THUMBNAIL_CACHE_DIR = "blob_thumbnails"
    private const val JPEG_QUALITY = 80
    private const val MIN_CACHE_KB = 8 * 1024
    private const val MAX_CACHE_KB = 48 * 1024
    private const val PREVIEW_CACHE_ENTRIES = 2
    private const val MAX_PENDING_DISK_WRITES = 8

    private val mimeTypes = ConcurrentHashMap<String, String>()

    private val thumbnails = object : LruCache<String, ImageBitmap>(thumbnailCacheSizeKb()) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = bitmapSizeKb(value)
    }

    private val previews = LruCache<String, ImageBitmap>(PREVIEW_CACHE_ENTRIES)

    private val failed = ConcurrentHashMap.newKeySet<String>()

    private val decodeSemaphore = Semaphore(decodeParallelism())

    private val diskWriteDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val diskWritePermits = JvmSemaphore(MAX_PENDING_DISK_WRITES)

    private val clearGeneration = AtomicLong(0L)

    private val diskCache = AtomicReference<ThumbnailDiskCache?>(null)

    private val backgroundScope = AtomicReference<CoroutineScope?>(null)

    fun install(cacheDir: File, scope: CoroutineScope) {
        if (!backgroundScope.compareAndSet(null, scope)) return
        val cache = ThumbnailDiskCache(File(cacheDir, THUMBNAIL_CACHE_DIR))
        diskCache.set(cache)
        scope.launch(diskWriteDispatcher) { cache.pruneIfNeeded() }
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            previews.evictAll()
            thumbnails.evictAll()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            previews.evictAll()
            thumbnails.trimToSize(thumbnails.maxSize() / 2)
        }
    }

    fun retainOnly(keepHashes: Set<String>) {
        clearGeneration.incrementAndGet()
        mimeTypes.keys.removeAll { it !in keepHashes }
        thumbnails.snapshot().keys.filter { it !in keepHashes }.forEach { thumbnails.remove(it) }
        previews.snapshot().keys.filter { it.substringBefore(':') !in keepHashes }.forEach { previews.remove(it) }
        failed.removeAll { it.substringBefore(':') !in keepHashes }
        val cache = diskCache.get() ?: return
        val scope = backgroundScope.get() ?: return
        scope.launch(diskWriteDispatcher) { cache.retainOnly(keepHashes) }
    }

    fun cachedMimeType(hash: String): String? = mimeTypes[hash]

    suspend fun mimeType(
        hash: String,
        file: File,
        recorded: String?,
        detectMimeType: (File) -> String,
    ): String {
        if (!recorded.isNullOrBlank()) return recorded
        mimeTypes[hash]?.let { return it }
        return withContext(Dispatchers.IO) {
            detectAndCacheMimeType(hash, file, detectMimeType)
        }
    }

    internal fun cachedThumbnail(hash: String, size: PreviewSize): ImageBitmap? = when (size) {
        PreviewSize.THUMBNAIL -> thumbnails.get(hash)
        PreviewSize.DETAIL -> previews.get(cacheKey(hash, size.maxPx))
    }

    internal fun isThumbnailFailed(hash: String, size: PreviewSize): Boolean = cacheKey(hash, size.maxPx) in failed

    internal suspend fun loadCellPreview(
        hash: String,
        file: File,
        recorded: String?,
        detectMimeType: (File) -> String,
    ): CellPreview {
        val knownMime = recorded?.takeIf { it.isNotBlank() } ?: mimeTypes[hash]
        if (knownMime != null) {
            resolvedCellFromMemory(hash, knownMime)?.let { return it }
        }
        return decodeSemaphore.withPermit {
            withContext(Dispatchers.IO) {
                ensureActive()
                val mime = knownMime ?: detectAndCacheMimeType(hash, file, detectMimeType)
                resolvedCellFromMemory(hash, mime)?.let { return@withContext it }
                CellPreview(mime, decodeAndCacheBitmap(hash, file, mime, PreviewSize.THUMBNAIL))
            }
        }
    }

    internal suspend fun thumbnail(hash: String, file: File, mimeType: String, size: PreviewSize): ImageBitmap? {
        cachedThumbnail(hash, size)?.let { return it }
        val failKey = cacheKey(hash, size.maxPx)
        if (failKey in failed || !hasVisualPreview(kindOf(mimeType))) return null
        return decodeSemaphore.withPermit {
            withContext(Dispatchers.IO) {
                cachedThumbnail(hash, size)?.let { return@withContext it }
                if (failKey in failed) return@withContext null
                decodeAndCacheBitmap(hash, file, mimeType, size)
            }
        }
    }

    suspend fun textSnippet(file: File, maxChars: Int = 4000): String? = withContext(Dispatchers.IO) {
        runCatching {
            file.inputStream().use { input ->
                val bytes = ByteArray(maxChars)
                val read = input.read(bytes)
                if (read <= 0) "" else String(bytes, 0, read, Charsets.UTF_8)
            }
        }.getOrNull()
    }

    fun forget(hash: String) {
        mimeTypes.remove(hash)
        thumbnails.remove(hash)
        val cache = diskCache.get()
        val scope = backgroundScope.get()
        if (cache != null && scope != null) {
            scope.launch(diskWriteDispatcher) { cache.delete(hash) }
        }
        val prefix = "$hash:"
        previews.snapshot().keys.filter { it.startsWith(prefix) }.forEach { previews.remove(it) }
        failed.removeAll { it.startsWith(prefix) }
    }

    private fun detectAndCacheMimeType(hash: String, file: File, detectMimeType: (File) -> String): String {
        mimeTypes[hash]?.let { return it }
        return detectMimeType(file).also { mimeTypes[hash] = it }
    }

    private fun resolvedCellFromMemory(hash: String, mimeType: String): CellPreview? {
        if (!hasVisualPreview(kindOf(mimeType))) return CellPreview(mimeType, null)
        thumbnails.get(hash)?.let { return CellPreview(mimeType, it) }
        if (cacheKey(hash, PreviewSize.THUMBNAIL.maxPx) in failed) return CellPreview(mimeType, null)
        return null
    }

    private suspend fun decodeAndCacheBitmap(
        hash: String,
        file: File,
        mimeType: String,
        size: PreviewSize,
    ): ImageBitmap? {
        coroutineContextEnsureActive()
        val generation = clearGeneration.get()
        val decoded = loadOrDecodeBitmap(hash, file, mimeType, size, generation)
        val failKey = cacheKey(hash, size.maxPx)
        if (decoded == null) {
            failed += failKey
            return null
        }
        val image = decoded.asImageBitmap()
        when (size) {
            PreviewSize.THUMBNAIL -> thumbnails.put(hash, image)
            PreviewSize.DETAIL -> previews.put(failKey, image)
        }
        return image
    }

    private suspend fun coroutineContextEnsureActive() {
        kotlin.coroutines.coroutineContext.ensureActive()
    }

    private fun loadOrDecodeBitmap(
        hash: String,
        file: File,
        mimeType: String,
        size: PreviewSize,
        generation: Long,
    ): Bitmap? {
        if (size == PreviewSize.THUMBNAIL) {
            val cachedFile = diskCache.get()?.get(hash)
            if (cachedFile != null) {
                decodeDiskThumbnail(cachedFile)?.let { return it }
                deleteCorruptDiskEntry(hash)
            }
        }
        val decoded = decodePreviewBitmap(file, mimeType, size) ?: return null
        if (size == PreviewSize.THUMBNAIL) {
            scheduleDiskThumbnailWrite(hash, decoded, kindOf(mimeType), generation)
        }
        return decoded
    }

    private fun deleteCorruptDiskEntry(hash: String) {
        val cache = diskCache.get() ?: return
        val scope = backgroundScope.get() ?: return
        scope.launch(diskWriteDispatcher) { cache.delete(hash) }
    }

    private fun decodeDiskThumbnail(file: File): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
            }
        } else {
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.path, options)
        }
    }.getOrNull()

    private fun scheduleDiskThumbnailWrite(hash: String, bitmap: Bitmap, kind: BlobKind, generation: Long) {
        val cache = diskCache.get() ?: return
        val scope = backgroundScope.get() ?: return
        if (!diskWritePermits.tryAcquire()) return
        val format = if (kind == BlobKind.IMAGE && bitmap.hasAlpha()) {
            Bitmap.CompressFormat.PNG
        } else {
            Bitmap.CompressFormat.JPEG
        }
        scope.launch(diskWriteDispatcher) {
            try {
                if (clearGeneration.get() == generation) {
                    cache.put(hash) { output -> bitmap.compress(format, JPEG_QUALITY, output) }
                }
            } finally {
                diskWritePermits.release()
            }
        }
    }

    private fun decodePreviewBitmap(file: File, mimeType: String, size: PreviewSize): Bitmap? = runCatching {
        when (kindOf(mimeType)) {
            BlobKind.IMAGE -> decodeImage(file, size)
            BlobKind.VIDEO -> videoFrame(file, size.maxPx)
            BlobKind.AUDIO -> albumArt(file, size)
            else -> null
        }
    }.getOrNull()

    private fun cacheKey(hash: String, variant: Int) = "$hash:$variant"

    private fun decodeImage(file: File, size: PreviewSize): Bitmap? {
        val sizePx = size.maxPx
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val longer = max(info.size.width, info.size.height)
                if (longer > sizePx) {
                    val scale = sizePx.toFloat() / longer
                    decoder.setTargetSize(
                        max(1, (info.size.width * scale).toInt()),
                        max(1, (info.size.height * scale).toInt()),
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (size == PreviewSize.THUMBNAIL) {
                    decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, sizePx)
            if (size == PreviewSize.THUMBNAIL) {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        }
        return BitmapFactory.decodeFile(file.path, options)?.let { scaleDown(it, sizePx) }
    }

    private fun videoFrame(file: File, sizePx: Int): Bitmap? = withRetriever(file) { retriever ->
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, sizePx, sizePx)
        } else {
            retriever.getFrameAtTime()
        }
        frame?.let { scaleDown(it, sizePx) }
    }

    private fun albumArt(file: File, size: PreviewSize): Bitmap? = withRetriever(file) { retriever ->
        val sizePx = size.maxPx
        val bytes = retriever.embeddedPicture ?: return@withRetriever null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, sizePx)
            if (size == PreviewSize.THUMBNAIL) {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { scaleDown(it, sizePx) }
    }

    private fun <T> withRetriever(file: File, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            return block(retriever)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun sampleSize(width: Int, height: Int, sizePx: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= sizePx) sample *= 2
        return sample
    }

    private fun scaleDown(bitmap: Bitmap, sizePx: Int): Bitmap {
        val longer = max(bitmap.width, bitmap.height)
        if (longer <= sizePx) return bitmap
        val scale = sizePx.toFloat() / longer
        return bitmap.scale(
            max(1, (bitmap.width * scale).toInt()),
            max(1, (bitmap.height * scale).toInt()),
        )
    }

    private fun thumbnailCacheSizeKb(): Int = (Runtime.getRuntime().maxMemory() / 1024 / 8)
        .toInt()
        .coerceIn(MIN_CACHE_KB, MAX_CACHE_KB)

    private fun bitmapSizeKb(bitmap: ImageBitmap): Int {
        val bytesPerPixel = when (bitmap.config) {
            ImageBitmapConfig.Alpha8 -> 1
            ImageBitmapConfig.Rgb565 -> 2
            ImageBitmapConfig.F16 -> 8
            else -> 4
        }
        return max(1, bitmap.width * bitmap.height * bytesPerPixel / 1024)
    }

    private fun decodeParallelism(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
}
