package com.greenart7c3.morganite.blossom

import io.ktor.http.ContentType
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

private val BLOB_PATH = Regex("^/([0-9a-f]{64})(\\.[A-Za-z0-9]+)?$")
private val LOWER_HEX_64 = Regex("^[0-9a-f]{64}$")
private val BLOSSOM_URI = Regex("^blossom:([0-9a-f]{64})\\.([A-Za-z0-9]+)(?:\\?(.*))?$")

internal fun blobHashFromPath(path: String): String? = BLOB_PATH.find(path)?.groupValues?.get(1)

internal fun declaredMimeType(header: String?): String? {
    if (header.isNullOrBlank()) return null
    val type = runCatching { ContentType.parse(header).withoutParameters() }.getOrNull() ?: return null
    if (type.contentType == "*" || type.contentSubtype == "*") return null
    if (type.match(ContentType.Application.OctetStream)) return null
    return type.toString()
}

internal fun decodeUtf8Strict(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

internal fun isHttpUrl(value: String): Boolean {
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
}

internal sealed interface MirrorSource {
    data class Http(val url: String) : MirrorSource

    data class Blossom(
        val hash: String,
        val extension: String,
        val servers: List<String>,
        val authors: List<String>,
        val size: Long?,
    ) : MirrorSource
}

internal sealed interface MirrorSourcesResult {
    data class Valid(val sources: List<MirrorSource>) : MirrorSourcesResult
    data class Invalid(val status: Int, val reason: String) : MirrorSourcesResult
}

private fun Char.isAsciiWhitespace() = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000C'

internal fun parseMirrorSources(body: String, pathHash: String): MirrorSourcesResult {
    val lines = body.split('\n')
        .map { line -> line.trim { it.isAsciiWhitespace() } }
        .filter { it.isNotEmpty() }
    if (lines.isEmpty()) return MirrorSourcesResult.Invalid(400, "No source reference in the request body")

    val sources = mutableListOf<MirrorSource>()
    for (line in lines) {
        val source = when {
            line.startsWith("blossom:") -> parseBlossomUri(line)
            isHttpUrl(line) -> MirrorSource.Http(line)
            else -> null
        } ?: return MirrorSourcesResult.Invalid(400, "Unsupported or malformed source reference: $line")
        sources += source
    }
    val other = sources.filterIsInstance<MirrorSource.Blossom>().firstOrNull { it.hash != pathHash }
    if (other != null) {
        return MirrorSourcesResult.Invalid(409, "blossom: URI names ${other.hash}, not $pathHash")
    }
    return MirrorSourcesResult.Valid(sources)
}

internal fun parseBlossomUri(value: String): MirrorSource.Blossom? {
    val match = BLOSSOM_URI.find(value) ?: return null
    val servers = mutableListOf<String>()
    val authors = mutableListOf<String>()
    var size: Long? = null
    val query = match.groupValues[3]
    if (query.isNotEmpty()) {
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = pair.substringBefore('=')
            val raw = pair.substringAfter('=', missingDelimiterValue = "")
            val decoded = runCatching { URLDecoder.decode(raw, Charsets.UTF_8.name()) }.getOrNull() ?: return null
            when (key) {
                "xs" -> {
                    if (decoded.isBlank()) return null
                    servers.add(decoded.trim())
                }
                "as" -> {
                    if (!LOWER_HEX_64.matches(decoded)) return null
                    authors.add(decoded)
                }
                "sz" -> {
                    size = decoded.toLongOrNull()?.takeIf { it > 0 } ?: return null
                }
            }
        }
    }
    return MirrorSource.Blossom(
        hash = match.groupValues[1],
        extension = match.groupValues[2],
        servers = servers,
        authors = authors,
        size = size,
    )
}

internal fun blobUrlsForServerHint(server: String, hash: String, extension: String): List<String> {
    val base = server.trim().trimEnd('/')
    val path = "/$hash.$extension"
    val lower = base.lowercase()
    return if (lower.startsWith("http://") || lower.startsWith("https://")) {
        listOf(base + path)
    } else {
        listOf("https://$base$path", "http://$base$path")
    }
}

internal data class ListQuery(
    val cursor: String?,
    val limit: Int?,
    val since: Long,
    val until: Long,
)

internal fun parseListQuery(
    cursor: String?,
    limit: String?,
    since: String?,
    until: String?,
): ListQuery? {
    if (cursor != null && !LOWER_HEX_64.matches(cursor)) return null
    val parsedLimit = if (limit == null) null else limit.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val parsedSince = if (since == null) 0L else since.toLongOrNull() ?: return null
    val parsedUntil = if (until == null) Long.MAX_VALUE else until.toLongOrNull() ?: return null
    return ListQuery(cursor, parsedLimit, parsedSince, parsedUntil)
}
