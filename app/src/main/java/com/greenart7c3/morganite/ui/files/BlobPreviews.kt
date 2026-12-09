package com.greenart7c3.morganite.ui.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.greenart7c3.morganite.Morganite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/** What kind of preview a blob gets, from its MIME type. */
enum class BlobKind { IMAGE, VIDEO, AUDIO, TEXT, OTHER }

fun kindOf(mimeType: String?): BlobKind {
    val type = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return BlobKind.OTHER
    return when {
        // SVG is XML that may carry scripts; it is never rendered, only labelled.
        type == "image/svg+xml" -> BlobKind.TEXT
        type.startsWith("image/") -> BlobKind.IMAGE
        type.startsWith("video/") -> BlobKind.VIDEO
        type.startsWith("audio/") -> BlobKind.AUDIO
        type.startsWith("text/") || type in TEXT_TYPES -> BlobKind.TEXT
        else -> BlobKind.OTHER
    }
}

private val TEXT_TYPES = setOf("application/json", "application/xml", "application/javascript")

/**
 * Thumbnails and MIME types for the file browser, decoded off the main thread and
 * memoised in memory. Blobs come from untrusted sources and can be huge, so images
 * are always decoded down to the requested size, never at full resolution.
 */
object BlobPreviews {
    private val mimeTypes = ConcurrentHashMap<String, String>()

    // Sized in kilobytes: about 1/8 of the app's heap.
    private val bitmaps = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = max(1, value.width * value.height * 4 / 1024)
    }

    // Remembers blobs that could not be decoded so scrolling does not retry them.
    private val failed = ConcurrentHashMap.newKeySet<String>()

    fun cachedMimeType(hash: String): String? = mimeTypes[hash]

    /** The recorded type when known, otherwise sniffed from the file's first bytes (once per blob). */
    suspend fun mimeType(hash: String, file: File, recorded: String?): String {
        if (!recorded.isNullOrBlank()) return recorded
        mimeTypes[hash]?.let { return it }
        return withContext(Dispatchers.IO) {
            Morganite.instance.httpServer.fileStore.detectMimeType(file)
        }.also { mimeTypes[hash] = it }
    }

    fun cachedThumbnail(hash: String, sizePx: Int): ImageBitmap? = bitmaps.get(key(hash, sizePx))

    /** A picture for the blob no larger than [sizePx] on its longer side, or null when it has none. */
    suspend fun thumbnail(hash: String, file: File, mimeType: String, sizePx: Int): ImageBitmap? {
        val key = key(hash, sizePx)
        bitmaps.get(key)?.let { return it }
        if (key in failed) return null
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                when (kindOf(mimeType)) {
                    BlobKind.IMAGE -> decodeImage(file, sizePx)
                    BlobKind.VIDEO -> videoFrame(file, sizePx)
                    BlobKind.AUDIO -> albumArt(file, sizePx)
                    else -> null
                }
            }.getOrNull()
        }
        if (bitmap == null) {
            failed += key
            return null
        }
        return bitmap.asImageBitmap().also { bitmaps.put(key, it) }
    }

    /** The first [maxChars] characters of a text blob. */
    suspend fun textSnippet(file: File, maxChars: Int = 4000): String? = withContext(Dispatchers.IO) {
        runCatching {
            file.inputStream().use { input ->
                val bytes = ByteArray(maxChars)
                val read = input.read(bytes)
                if (read <= 0) "" else String(bytes, 0, read, Charsets.UTF_8)
            }
        }.getOrNull()
    }

    /** Forgets a deleted blob. */
    fun forget(hash: String) {
        mimeTypes.remove(hash)
        val prefix = "$hash:"
        bitmaps.snapshot().keys.filter { it.startsWith(prefix) }.forEach { bitmaps.remove(it) }
        failed.removeAll { it.startsWith(prefix) }
    }

    private fun key(hash: String, sizePx: Int) = "$hash:$sizePx"

    private fun decodeImage(file: File, sizePx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder also handles HEIF and AVIF; the listener shrinks the
            // image while decoding instead of afterwards.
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
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, sizePx)
        }
        return BitmapFactory.decodeFile(file.path, options)
    }

    private fun videoFrame(file: File, sizePx: Int): Bitmap? = withRetriever(file) { retriever ->
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, sizePx, sizePx)
        } else {
            retriever.getFrameAtTime()
        }
        frame?.let { scaleDown(it, sizePx) }
    }

    private fun albumArt(file: File, sizePx: Int): Bitmap? = withRetriever(file) { retriever ->
        val bytes = retriever.embeddedPicture ?: return@withRetriever null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, sizePx)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun <T> withRetriever(file: File, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            return block(retriever)
        } finally {
            runCatching { retriever.release() }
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
        return Bitmap.createScaledBitmap(
            bitmap,
            max(1, (bitmap.width * scale).toInt()),
            max(1, (bitmap.height * scale).toInt()),
            true,
        )
    }
}
