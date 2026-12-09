package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.service.FileStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respondOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

private val NON_RELAYED_UPSTREAM_HEADERS = setOf(
    HttpHeaders.ContentLength,
    HttpHeaders.TransferEncoding,
    HttpHeaders.Connection,
    "Keep-Alive",
    HttpHeaders.ProxyAuthenticate,
    HttpHeaders.ProxyAuthorization,
    HttpHeaders.TE,
    HttpHeaders.Trailer,
    HttpHeaders.Upgrade,
).map { it.lowercase() }.toSet()

private const val MAX_FETCH_ATTEMPTS = 2
private const val RETRY_DELAY_MS = 1_000L

internal data class DownloadedBlob(val file: File, val sha256: String, val contentType: String?)

private class RetryableTimeoutException(cause: Throwable) : Exception(cause)

internal class BlobFetcher(
    private val fileStore: FileStore,
    private val settingsStore: SettingsStore,
    private val torClients: TorHttpClients,
    private val scope: CoroutineScope,
) {
    private val backgroundCacheFills = ConcurrentHashMap.newKeySet<String>()

    fun buildUrl(server: String, hash: String, extension: String): String {
        val scheme = when {
            server.startsWith("http://") || server.startsWith("https://") -> ""
            server.contains(".onion") -> "http://"
            else -> "https://"
        }
        return "$scheme$server/$hash$extension"
    }

    suspend fun tryFetchAndSave(server: String, hash: String, extension: String): Boolean {
        val url = buildUrl(server, hash, extension)
        val useTor = shouldRouteViaTor(url)
        MorganiteLog.d(Morganite.TAG, "Attempting to fetch and save from $url (Use Tor: $useTor)")
        return retryOnTimeout(url, useTor, defaultOnExhausted = false) { client ->
            fetchAndSave(client, url, hash)
        }
    }

    suspend fun tryFetchAndStream(
        server: String,
        hash: String,
        extension: String,
        call: ApplicationCall,
    ): Boolean {
        val url = buildUrl(server, hash, extension)
        val useTor = shouldRouteViaTor(url)
        MorganiteLog.d(Morganite.TAG, "Attempting to fetch and stream from $url (Use Tor: $useTor)")
        return retryOnTimeout(url, useTor, defaultOnExhausted = false) { client ->
            streamFromServer(client, url, hash, call)
        }
    }

    suspend fun downloadToTemp(
        url: String,
        maxBytes: Long,
        expectedSize: Long? = null,
    ): DownloadedBlob? {
        val useTor = shouldRouteViaTor(url)
        MorganiteLog.d(Morganite.TAG, "Downloading $url (Use Tor: $useTor)")
        return retryOnTimeout(url, useTor, defaultOnExhausted = null) { client ->
            downloadToTempOnce(client, url, maxBytes, expectedSize)
        }
    }

    private fun shouldRouteViaTor(url: String): Boolean = url.contains(".onion") || settingsStore.settings.value.useTorForAllUrls

    private suspend fun <T> retryOnTimeout(
        url: String,
        useTor: Boolean,
        defaultOnExhausted: T,
        attemptAction: suspend (OkHttpClient) -> T,
    ): T {
        val needsTor = settingsStore.settings.value.useTor && useTor
        var attempt = 1
        while (true) {
            if (needsTor) torClients.ensureTorReady()
            val client = torClients.blobFetchClient(useTor)
            try {
                return attemptAction(client)
            } catch (_: RetryableTimeoutException) {
                if (attempt >= MAX_FETCH_ATTEMPTS) {
                    MorganiteLog.w(Morganite.TAG, "Fetch from $url timed out $attempt times, giving up")
                    return defaultOnExhausted
                }
                attempt++
                MorganiteLog.d(Morganite.TAG, "Fetch from $url timed out, retrying (attempt $attempt of $MAX_FETCH_ATTEMPTS)")
                delay(RETRY_DELAY_MS)
            }
        }
    }

    private fun startBackgroundCacheFill(client: OkHttpClient, url: String, hash: String) {
        if (!backgroundCacheFills.add(hash)) return
        MorganiteLog.d(Morganite.TAG, "Fetching $hash in the background to fill the cache")
        scope.launch {
            try {
                if (!fetchAndSave(client, url, hash)) {
                    MorganiteLog.d(Morganite.TAG, "Background cache fill failed for $hash")
                }
            } catch (e: Exception) {
                MorganiteLog.w(Morganite.TAG, "Background cache fill failed for $hash", e)
            } finally {
                backgroundCacheFills.remove(hash)
            }
        }
    }

    private suspend fun fetchAndSave(
        client: OkHttpClient,
        url: String,
        hash: String,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    MorganiteLog.d(Morganite.TAG, "Fetch failed from $url: ${response.code}")
                    return@withContext false
                }
                saveVerifiedResponse(response, url, hash)
            }
        } catch (e: RetryableTimeoutException) {
            throw e
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Network error fetching from $url", e)
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            false
        }
    }

    private fun saveVerifiedResponse(response: Response, url: String, expectedHash: String): Boolean {
        val tempFile = File.createTempFile("download-", ".tmp")
        return try {
            val actualHash = copyStreamToFileAndHash(response.body.byteStream(), tempFile, maxBytes = null)
            if (actualHash != expectedHash) {
                MorganiteLog.w(Morganite.TAG, "Hash mismatch from $url: expected $expectedHash but got $actualHash")
                tempFile.delete()
                false
            } else {
                fileStore.moveFile(tempFile, expectedHash)
                MorganiteLog.d(Morganite.TAG, "Successfully saved $expectedHash from $url")
                true
            }
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Error while saving from $url", e)
            if (tempFile.exists()) tempFile.delete()
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            false
        }
    }

    private suspend fun streamFromServer(
        client: OkHttpClient,
        url: String,
        hash: String,
        call: ApplicationCall,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val requestBuilder = Request.Builder().url(url)
            call.request.header(HttpHeaders.Range)?.let { requestBuilder.header(HttpHeaders.Range, it) }
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    MorganiteLog.d(Morganite.TAG, "Fetch failed from $url: ${response.code}")
                    return@withContext false
                }
                relayUpstreamResponse(client, response, url, hash, call)
            }
        } catch (e: RetryableTimeoutException) {
            throw e
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Network error fetching from $url", e)
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            false
        }
    }

    private suspend fun relayUpstreamResponse(
        client: OkHttpClient,
        response: Response,
        url: String,
        hash: String,
        call: ApplicationCall,
    ): Boolean {
        val contentType = response.header("Content-Type")?.let { ContentType.parse(it) }
            ?: ContentType.Application.OctetStream
        relaySafeHeaders(response, call)
        val status = HttpStatusCode.fromValue(response.code)

        if (response.code == HttpStatusCode.PartialContent.value) {
            startBackgroundCacheFill(client, url, hash)
            call.respondOutputStream(contentType, status) {
                response.body.byteStream().use { it.copyTo(this, COPY_BUFFER_SIZE) }
            }
            return true
        }
        return streamFullBlobAndCache(response, url, hash, contentType, status, call)
    }

    private fun relaySafeHeaders(response: Response, call: ApplicationCall) {
        response.headers.forEach { (name, value) ->
            if (name.lowercase() !in NON_RELAYED_UPSTREAM_HEADERS) {
                call.response.headers.appendIfAbsent(name, value)
            }
        }
    }

    private suspend fun streamFullBlobAndCache(
        response: Response,
        url: String,
        hash: String,
        contentType: ContentType,
        status: HttpStatusCode,
        call: ApplicationCall,
    ): Boolean {
        val tempFile = File.createTempFile("download-", ".tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            call.respondOutputStream(contentType, status) {
                response.body.byteStream().use { input ->
                    tempFile.outputStream().use { fileOut ->
                        teeStreamWithDigest(input, fileOut, this, digest)
                    }
                }
            }
            cacheIfHashMatches(tempFile, digest.digest().toHex(), hash, url)
            true
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Error while streaming from $url", e)
            if (tempFile.exists()) tempFile.delete()
            if (e is IOException && e.message?.contains("Broken pipe") == true) throw e
            false
        }
    }

    private fun teeStreamWithDigest(
        input: java.io.InputStream,
        fileOut: java.io.OutputStream,
        clientOut: java.io.OutputStream,
        digest: MessageDigest,
    ) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (true) {
            val bytesRead = input.read(buffer)
            if (bytesRead == -1) break
            digest.update(buffer, 0, bytesRead)
            fileOut.write(buffer, 0, bytesRead)
            clientOut.write(buffer, 0, bytesRead)
        }
    }

    private fun cacheIfHashMatches(tempFile: File, actualHash: String, expectedHash: String, url: String) {
        if (actualHash != expectedHash) {
            MorganiteLog.w(Morganite.TAG, "Hash mismatch from $url: expected $expectedHash but got $actualHash, not caching")
            tempFile.delete()
        } else {
            fileStore.moveFile(tempFile, expectedHash)
            MorganiteLog.d(Morganite.TAG, "Successfully streamed and saved $expectedHash from $url")
        }
    }

    private suspend fun downloadToTempOnce(
        client: OkHttpClient,
        url: String,
        maxBytes: Long,
        expectedSize: Long?,
    ): DownloadedBlob? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                readBoundedBlobResponse(response, url, maxBytes, expectedSize)
            }
        } catch (e: RetryableTimeoutException) {
            throw e
        } catch (e: SizeLimitExceededException) {
            MorganiteLog.w(Morganite.TAG, "Download from $url is larger than $maxBytes bytes, aborted")
            throw e
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Network error downloading from $url", e)
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            null
        }
    }

    private fun readBoundedBlobResponse(
        response: Response,
        url: String,
        maxBytes: Long,
        expectedSize: Long?,
    ): DownloadedBlob? {
        if (!response.isSuccessful) {
            MorganiteLog.d(Morganite.TAG, "Download failed from $url: ${response.code}")
            return null
        }
        val declaredLength = response.body.contentLength()
        if (declaredLength > maxBytes) throw SizeLimitExceededException(maxBytes)
        if (expectedSize != null && declaredLength >= 0 && declaredLength != expectedSize) {
            MorganiteLog.d(Morganite.TAG, "Skipping $url: $declaredLength bytes, expected $expectedSize")
            return null
        }
        return writeBoundedTempFile(response, url, maxBytes)
    }

    private fun writeBoundedTempFile(response: Response, url: String, maxBytes: Long): DownloadedBlob? {
        val tempFile = File.createTempFile("download-", ".tmp")
        return try {
            val hash = copyStreamToFileAndHash(response.body.byteStream(), tempFile, maxBytes)
            DownloadedBlob(tempFile, hash, response.header("Content-Type"))
        } catch (e: SizeLimitExceededException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Error while downloading from $url", e)
            if (tempFile.exists()) tempFile.delete()
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            null
        }
    }

    private fun copyStreamToFileAndHash(
        input: java.io.InputStream,
        tempFile: File,
        maxBytes: Long?,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        input.use { stream ->
            tempFile.outputStream().use { fileOut ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    val bytesRead = stream.read(buffer)
                    if (bytesRead == -1) break
                    total += bytesRead
                    if (maxBytes != null && total > maxBytes) throw SizeLimitExceededException(maxBytes)
                    digest.update(buffer, 0, bytesRead)
                    fileOut.write(buffer, 0, bytesRead)
                }
            }
        }
        return digest.digest().toHex()
    }
}
