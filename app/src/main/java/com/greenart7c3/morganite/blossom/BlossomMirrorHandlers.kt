package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.CustomHttpServer
import com.greenart7c3.morganite.SizeLimitExceededException
import com.greenart7c3.morganite.logs.MorganiteLog
import com.vitorpamplona.quartz.nip01Core.core.Event
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val MIRROR_TAG = "BlossomServer"
private const val MAX_SOURCE_LIST_BYTES = 64L * 1024L

private enum class MirrorAttemptOutcome { STORED, WRONG_BLOB, FAILED }

internal class BlossomMirrorHandlers(
    private val uploadStore: UploadStore,
    private val httpServer: CustomHttpServer,
    private val storage: BlossomStorage,
) {
    suspend fun handlePostBlob(
        call: ApplicationCall,
        requireAuth: suspend (ApplicationCall, String, String?, Boolean) -> Event?,
    ) {
        val hash = blobHashFromPath(call.request.path())
        if (hash == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
            return
        }
        val event = requireAuth(call, BlossomVerb.UPLOAD, hash, true) ?: return
        val sources = readAndParseMirrorSources(call, hash) ?: return

        val existing = uploadStore.get(hash)
        if (existing != null) {
            val outcome = storage.recordOwner(hash, event.pubKey, existing.length(), storage.existingType(hash, existing), created = false)
            storage.respondStored(call, outcome)
            return
        }

        executePostMirror(call, hash, event.pubKey, sources)
    }

    suspend fun handleMirror(
        call: ApplicationCall,
        requireAuth: suspend (ApplicationCall, String, String?, Boolean) -> Event?,
    ) {
        val event = requireAuth(call, BlossomVerb.UPLOAD, null, true) ?: return
        val hashes = event.blossomHashes()
        if (hashes.isEmpty()) {
            call.respondBlossomError(HttpStatusCode.Unauthorized, "Authorization event has no x tag")
            return
        }

        val url = readMirrorJsonUrl(call)
        if (url == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Missing or invalid url in request body")
            return
        }

        downloadAndStoreLegacyMirror(call, url, hashes, event.pubKey)
    }

    private suspend fun readAndParseMirrorSources(
        call: ApplicationCall,
        hash: String,
    ): List<MirrorSource>? {
        val bytes = try {
            withContext(Dispatchers.IO) { readBoundedBodyBytes(call, MAX_SOURCE_LIST_BYTES) }
        } catch (_: SizeLimitExceededException) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Source list is larger than $MAX_SOURCE_LIST_BYTES bytes")
            return null
        }
        val body = decodeUtf8Strict(bytes)
        if (body == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Request body is not valid UTF-8")
            return null
        }
        return when (val parsed = parseMirrorSources(body, hash)) {
            is MirrorSourcesResult.Invalid -> {
                call.respondBlossomError(HttpStatusCode.fromValue(parsed.status), parsed.reason)
                null
            }
            is MirrorSourcesResult.Valid -> parsed.sources
        }
    }

    private suspend fun executePostMirror(
        call: ApplicationCall,
        hash: String,
        pubkey: String,
        sources: List<MirrorSource>,
    ) {
        val tried = mutableSetOf<String>()
        var sawWrongBlob = false

        val stored = try {
            sources.any { source ->
                when (tryMirrorSource(call, hash, pubkey, source, tried)) {
                    MirrorAttemptOutcome.STORED -> true
                    MirrorAttemptOutcome.WRONG_BLOB -> {
                        sawWrongBlob = true
                        false
                    }
                    MirrorAttemptOutcome.FAILED -> false
                }
            }
        } catch (_: SizeLimitExceededException) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }

        if (!stored) {
            respondMirrorFailure(call, hash, sawWrongBlob)
        }
    }

    private suspend fun tryMirrorSource(
        call: ApplicationCall,
        hash: String,
        pubkey: String,
        source: MirrorSource,
        tried: MutableSet<String>,
    ): MirrorAttemptOutcome = when (source) {
        is MirrorSource.Http -> tryMirrorUrl(call, hash, pubkey, source.url, null, tried)
        is MirrorSource.Blossom -> tryMirrorBlossomUri(call, hash, pubkey, source, tried)
    }

    private suspend fun tryMirrorBlossomUri(
        call: ApplicationCall,
        hash: String,
        pubkey: String,
        source: MirrorSource.Blossom,
        tried: MutableSet<String>,
    ): MirrorAttemptOutcome {
        var sawWrongBlob = false
        val hintUrls = source.servers.flatMap { server ->
            blobUrlsForServerHint(server, source.hash, source.extension)
        }
        for (url in hintUrls) {
            when (tryMirrorUrl(call, hash, pubkey, url, source.size, tried)) {
                MirrorAttemptOutcome.STORED -> return MirrorAttemptOutcome.STORED
                MirrorAttemptOutcome.WRONG_BLOB -> sawWrongBlob = true
                MirrorAttemptOutcome.FAILED -> Unit
            }
        }
        return tryMirrorAuthorServers(call, hash, pubkey, source, tried, sawWrongBlob)
    }

    private suspend fun tryMirrorAuthorServers(
        call: ApplicationCall,
        hash: String,
        pubkey: String,
        source: MirrorSource.Blossom,
        tried: MutableSet<String>,
        hadWrongBlob: Boolean,
    ): MirrorAttemptOutcome {
        var sawWrongBlob = hadWrongBlob
        for (author in source.authors) {
            val urls = authorCandidateUrls(author, source)
            for (url in urls) {
                when (tryMirrorUrl(call, hash, pubkey, url, source.size, tried)) {
                    MirrorAttemptOutcome.STORED -> return MirrorAttemptOutcome.STORED
                    MirrorAttemptOutcome.WRONG_BLOB -> sawWrongBlob = true
                    MirrorAttemptOutcome.FAILED -> Unit
                }
            }
        }
        return if (sawWrongBlob) MirrorAttemptOutcome.WRONG_BLOB else MirrorAttemptOutcome.FAILED
    }

    private suspend fun authorCandidateUrls(author: String, source: MirrorSource.Blossom): List<String> = runCatching {
        httpServer.fetchAuthorServers(author)
    }.getOrDefault(emptyList())
        .filter { isHttpUrl(it) }
        .map { "${it.trimEnd('/')}/${source.hash}.${source.extension}" }

    private suspend fun tryMirrorUrl(
        call: ApplicationCall,
        hash: String,
        pubkey: String,
        url: String,
        expectedSize: Long?,
        tried: MutableSet<String>,
    ): MirrorAttemptOutcome {
        if (!tried.add(url)) return MirrorAttemptOutcome.FAILED
        val downloaded = httpServer.downloadToTemp(url, uploadStore.availableBytes(), expectedSize)
            ?: return MirrorAttemptOutcome.FAILED
        if (downloaded.sha256 != hash) {
            MorganiteLog.w(MIRROR_TAG, "$url served ${downloaded.sha256}, not $hash")
            downloaded.file.delete()
            return MirrorAttemptOutcome.WRONG_BLOB
        }
        val type = declaredMimeType(downloaded.contentType) ?: storage.detectMimeType(downloaded.file)
        storage.respondStored(call, storage.store(downloaded.file, hash, downloaded.file.length(), type, pubkey))
        return MirrorAttemptOutcome.STORED
    }

    private suspend fun respondMirrorFailure(call: ApplicationCall, hash: String, sawWrongBlob: Boolean) {
        if (sawWrongBlob) {
            call.respondBlossomError(HttpStatusCode.Conflict, "The sources served a different blob than $hash")
        } else {
            call.respondBlossomError(HttpStatusCode.BadGateway, "Could not fetch $hash from any source")
        }
    }

    private suspend fun readMirrorJsonUrl(call: ApplicationCall): String? {
        val payload = runCatching {
            JSONObject(withContext(Dispatchers.IO) { readBoundedBodyText(call, MAX_SOURCE_LIST_BYTES) })
        }.getOrNull() ?: return null
        val url = payload.optString("url").ifBlank { payload.optString("URL") }
        return url.takeIf { it.isNotBlank() && isHttpUrl(it) }
    }

    private suspend fun downloadAndStoreLegacyMirror(
        call: ApplicationCall,
        url: String,
        authorizedHashes: List<String>,
        pubkey: String,
    ) {
        val downloaded = try {
            httpServer.downloadToTemp(url, maxBytes = uploadStore.availableBytes())
        } catch (_: SizeLimitExceededException) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }
        if (downloaded == null) {
            call.respondBlossomError(HttpStatusCode.BadGateway, "Could not download $url")
            return
        }
        if (downloaded.sha256 !in authorizedHashes) {
            downloaded.file.delete()
            call.respondBlossomError(HttpStatusCode.Conflict, "The mirrored blob does not match the authorized x tag")
            return
        }
        val type = declaredMimeType(downloaded.contentType) ?: storage.detectMimeType(downloaded.file)
        storage.respondStored(call, storage.store(downloaded.file, downloaded.sha256, downloaded.file.length(), type, pubkey))
    }
}
