package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.BlobSource
import com.greenart7c3.morganite.data.BrowsedBlob
import com.greenart7c3.morganite.service.MimeSniffer
import com.greenart7c3.morganite.service.ThumbnailDiskCache
import com.greenart7c3.morganite.ui.files.FileSortOrder
import com.greenart7c3.morganite.ui.files.FileTypeFilter
import com.greenart7c3.morganite.ui.files.FilesViewModel
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesPerformanceTest {
    @Test
    fun mimeSnifferIdentifiesCommonImageVideoAudioAndDocumentHeaders() {
        assertEquals("image/jpeg", MimeSniffer.sniffBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertEquals(
            "image/png",
            MimeSniffer.sniffBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        )
        assertEquals("image/gif", MimeSniffer.sniffBytes("GIF89a1234".toByteArray()))
        assertEquals("image/gif", MimeSniffer.sniffBytes("GIF87a1234".toByteArray()))
        assertEquals("image/webp", MimeSniffer.sniffBytes("RIFF1234WEBP".toByteArray()))
        val validBmp = ByteArray(18).apply {
            this[0] = 0x42
            this[1] = 0x4D
            this[14] = 40
        }
        assertEquals("image/bmp", MimeSniffer.sniffBytes(validBmp))
        assertNull(MimeSniffer.sniffBytes("BM25 ranking text file".toByteArray()))
        assertNull(MimeSniffer.sniffBytes("BM1234".toByteArray()))
        assertEquals("image/avif", MimeSniffer.sniffBytes("\u0000\u0000\u0000\u0018ftypavif".toByteArray()))
        assertEquals("image/heic", MimeSniffer.sniffBytes("\u0000\u0000\u0000\u0018ftypheic".toByteArray()))
        assertEquals("video/mp4", MimeSniffer.sniffBytes("\u0000\u0000\u0000\u0018ftypisom".toByteArray()))
        assertEquals("video/quicktime", MimeSniffer.sniffBytes("\u0000\u0000\u0000\u0018ftypqt  ".toByteArray()))
        assertEquals("audio/mp4", MimeSniffer.sniffBytes("\u0000\u0000\u0000\u0018ftypM4A ".toByteArray()))
        assertEquals("audio/x-wav", MimeSniffer.sniffBytes("RIFF1234WAVE".toByteArray()))
        assertEquals("audio/flac", MimeSniffer.sniffBytes("fLaC0000".toByteArray()))
        assertEquals("audio/mpeg", MimeSniffer.sniffBytes("ID3\u0004\u0000".toByteArray()))
        assertNull(MimeSniffer.sniffBytes(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte())))
        assertEquals("application/pdf", MimeSniffer.sniffBytes("%PDF-1.7".toByteArray()))
        assertNull(MimeSniffer.sniffBytes("plain text".toByteArray()))
        assertNull(MimeSniffer.sniffBytes(byteArrayOf(0x00)))
    }

    @Test
    fun mimeSnifferReadsFileHeaders() {
        val dir = Files.createTempDirectory("morganite-sniff").toFile()
        try {
            val jpeg = File(dir, "sample").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x10))
            }
            val empty = File(dir, "empty").apply { writeBytes(ByteArray(0)) }

            assertEquals("image/jpeg", MimeSniffer.sniff(jpeg))
            assertNull(MimeSniffer.sniff(empty))
            assertNull(MimeSniffer.sniff(File(dir, "missing")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun thumbnailDiskCacheStoresReadsTouchesLruRetainsAndPrunesOldestFiles() {
        val dir = Files.createTempDirectory("morganite-thumb-cache").toFile()
        try {
            val cache = ThumbnailDiskCache(dir = dir, maxBytes = 250L, pruneTargetBytes = 150L, touchIntervalMs = 0L)
            assertNull(cache.get("a"))

            val first = cache.put("a") { out ->
                out.write(ByteArray(100) { 1 })
                true
            }
            assertNotNull(first)
            first?.setLastModified(1_000L)

            val second = cache.put("b") { out ->
                out.write(ByteArray(100) { 2 })
                true
            }
            second?.setLastModified(2_000L)

            val third = cache.put("c") { out ->
                out.write(ByteArray(100) { 3 })
                true
            }
            third?.setLastModified(3_000L)

            assertEquals(100L, cache.get("a")?.length())

            val activeTemp = File(dir, "inflight.tmp").apply { writeBytes(ByteArray(200) { 9 }) }
            cache.pruneIfNeeded()
            assertNotNull(cache.get("a"))
            assertNull(cache.get("b"))
            assertNull(cache.get("c"))
            assertTrue(activeTemp.exists())

            cache.put("keep") { out ->
                out.write(ByteArray(50) { 4 })
                true
            }
            cache.retainOnly(setOf("keep"))
            assertNull(cache.get("a"))
            assertNotNull(cache.get("keep"))

            cache.delete("keep")
            assertNull(cache.get("keep"))

            val failed = cache.put("bad") { false }
            assertNull(failed)
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun filterAndSortReusesInputListWhenUnfilteredAndAlreadySorted() {
        val newest = BrowsedBlob(
            hash = "1".repeat(64),
            file = File("a"),
            size = 500,
            timestamp = 3_000,
            recordedType = null,
            owners = emptyList(),
            source = BlobSource.CACHE,
        )
        val older = BrowsedBlob(
            hash = "2".repeat(64),
            file = File("b"),
            size = 100,
            timestamp = 1_000,
            recordedType = null,
            owners = emptyList(),
            source = BlobSource.CACHE,
        )
        val alreadySorted = listOf(newest, older)
        var mimeLookups = 0

        val result = FilesViewModel.filterAndSort(
            blobs = alreadySorted,
            filter = FileTypeFilter.ALL,
            sortOrder = FileSortOrder.NEWEST,
            searchQuery = "   ",
        ) {
            mimeLookups++
            it.recordedType
        }

        assertSame(alreadySorted, result)
        assertEquals(0, mimeLookups)

        val unsorted = listOf(older, newest)
        val sortedResult = FilesViewModel.filterAndSort(
            blobs = unsorted,
            filter = FileTypeFilter.ALL,
            sortOrder = FileSortOrder.NEWEST,
            searchQuery = "",
        ) { it.recordedType }
        assertEquals(listOf(newest, older), sortedResult)
    }
}
