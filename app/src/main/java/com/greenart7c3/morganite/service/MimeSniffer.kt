package com.greenart7c3.morganite.service

import java.io.File

internal object MimeSniffer {
    private const val HEADER_BYTES = 32
    private const val BMP_MIN_HEADER_BYTES = 18

    fun sniff(file: File): String? = runCatching {
        val header = ByteArray(HEADER_BYTES)
        val read = file.inputStream().use { it.read(header) }
        if (read <= 0) null else sniffBytes(header, read)
    }.getOrNull()

    fun sniffBytes(bytes: ByteArray, length: Int = bytes.size): String? {
        if (length < 2) return null
        return sniffImage(bytes, length)
            ?: sniffIsoBmff(bytes, length)
            ?: sniffRiff(bytes, length)
            ?: sniffAudioOrDocument(bytes, length)
    }

    private fun sniffImage(b: ByteArray, len: Int): String? = when {
        len >= 3 && matchesBytes(b, 0, JPEG_MAGIC) -> "image/jpeg"
        len >= 8 && matchesBytes(b, 0, PNG_MAGIC) -> "image/png"
        len >= 6 && (matchesAscii(b, 0, "GIF87a") || matchesAscii(b, 0, "GIF89a")) -> "image/gif"
        isBmpHeader(b, len) -> "image/bmp"
        else -> null
    }

    private fun isBmpHeader(b: ByteArray, len: Int): Boolean {
        if (len < BMP_MIN_HEADER_BYTES || !matchesBytes(b, 0, BMP_MAGIC)) return false
        val reservedZero = b[6] == 0.toByte() && b[7] == 0.toByte() && b[8] == 0.toByte() && b[9] == 0.toByte()
        if (!reservedZero) return false
        val dibSize = (b[14].toInt() and 0xFF) or
            ((b[15].toInt() and 0xFF) shl 8) or
            ((b[16].toInt() and 0xFF) shl 16) or
            ((b[17].toInt() and 0xFF) shl 24)
        return dibSize in VALID_BMP_DIB_SIZES
    }

    private fun sniffRiff(b: ByteArray, len: Int): String? {
        if (len < 12 || !matchesAscii(b, 0, "RIFF")) return null
        return when {
            matchesAscii(b, 8, "WEBP") -> "image/webp"
            matchesAscii(b, 8, "WAVE") -> "audio/x-wav"
            else -> null
        }
    }

    private fun sniffIsoBmff(b: ByteArray, len: Int): String? {
        if (len < 12 || !matchesAscii(b, 4, "ftyp")) return null
        val brand = String(b, 8, 4, Charsets.US_ASCII)
        return ISO_BMFF_BRANDS[brand]
    }

    private fun sniffAudioOrDocument(b: ByteArray, len: Int): String? = when {
        len >= 4 && matchesAscii(b, 0, "fLaC") -> "audio/flac"
        len >= 5 && matchesAscii(b, 0, "%PDF-") -> "application/pdf"
        len >= 3 && matchesAscii(b, 0, "ID3") -> "audio/mpeg"
        else -> null
    }

    private fun matchesBytes(b: ByteArray, offset: Int, expected: ByteArray): Boolean {
        for (i in expected.indices) {
            if (b[offset + i] != expected[i]) return false
        }
        return true
    }

    private fun matchesAscii(b: ByteArray, offset: Int, expected: String): Boolean {
        for (i in expected.indices) {
            if (b[offset + i].toInt() != expected[i].code) return false
        }
        return true
    }

    private val VALID_BMP_DIB_SIZES = setOf(12, 40, 52, 56, 64, 108, 124)

    private val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

    private val BMP_MAGIC = byteArrayOf(0x42.toByte(), 0x4D.toByte())

    private val PNG_MAGIC = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )

    private val ISO_BMFF_BRANDS = mapOf(
        "avif" to "image/avif",
        "avis" to "image/avif",
        "heic" to "image/heic",
        "heix" to "image/heic",
        "hevc" to "image/heic",
        "hevx" to "image/heic",
        "mif1" to "image/heif",
        "msf1" to "image/heif",
        "qt  " to "video/quicktime",
        "isom" to "video/mp4",
        "iso2" to "video/mp4",
        "mp41" to "video/mp4",
        "mp42" to "video/mp4",
        "M4V " to "video/mp4",
        "avc1" to "video/mp4",
        "dash" to "video/mp4",
        "M4A " to "audio/mp4",
    )
}
