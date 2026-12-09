package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.service.FileStore
import com.greenart7c3.morganite.service.PortInUseNotifier
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.cachingheaders.CachingHeaders
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow

const val SERVER_PORT = 24242

class CustomHttpServer(
    val fileStore: FileStore,
    settingsStore: SettingsStore,
    scope: CoroutineScope,
    private val portInUseNotifier: PortInUseNotifier,
) {
    val isRunning = MutableStateFlow(value = false)
    val portInUse = MutableStateFlow(value = false)

    private lateinit var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>
    private val torClients = TorHttpClients(settingsStore, scope)
    private val authorLookup = AuthorServerLookup(settingsStore, torClients)
    private val blobFetcher = BlobFetcher(fileStore, settingsStore, torClients, scope)

    suspend fun start() {
        if (isRunning.value) return
        if (!canBindPort(SERVER_PORT)) {
            portInUse.value = true
            MorganiteLog.e(Morganite.TAG, "Port $SERVER_PORT is already in use by another app")
            portInUseNotifier.notify(SERVER_PORT, CACHE_PORT_IN_USE_NOTIFICATION_ID)
            return
        }
        portInUse.value = false
        portInUseNotifier.cancel(CACHE_PORT_IN_USE_NOTIFICATION_ID)
        MorganiteLog.d(Morganite.TAG, "Starting CustomHttpServer")
        torClients.startTorIfNeeded()
        server = createKtorServer()
        subscribeLifecycleEvents()
        server.startSuspend()
    }

    fun dismissPortInUseError() {
        portInUse.value = false
        portInUseNotifier.cancel(CACHE_PORT_IN_USE_NOTIFICATION_ID)
    }

    suspend fun stop() {
        MorganiteLog.d(Morganite.TAG, "Stopping CustomHttpServer")
        if (::server.isInitialized && isRunning.value) {
            server.stopSuspend()
        }
        isRunning.value = false
        authorLookup.disconnect()
        torClients.stopTorIfRunning()
    }

    internal suspend fun fetchAuthorServers(pubkey: String): List<String> = authorLookup.fetchAuthorServers(pubkey)

    internal suspend fun downloadToTemp(
        url: String,
        maxBytes: Long,
        expectedSize: Long? = null,
    ): DownloadedBlob? = blobFetcher.downloadToTemp(url, maxBytes, expectedSize)

    internal suspend fun serveBlob(
        call: ApplicationCall,
        localLookup: (String) -> File? = fileStore::getFileByHash,
        mimeTypeOf: suspend (hash: String, file: File) -> String = { _, file -> fileStore.detectMimeType(file) },
    ) {
        val path = call.request.path()
        MorganiteLog.d(Morganite.TAG, "GET request: $path")
        val target = parseBlobTarget(path)
        if (target == null) {
            MorganiteLog.d(Morganite.TAG, "Invalid SHA-256 hash in path: $path")
            call.respond(HttpStatusCode.BadRequest, "Invalid SHA-256 hash")
            return
        }

        val localFile = localLookup(target.hash)?.takeIf { it.exists() }
        if (localFile != null) {
            serveLocalFile(call, target.hash, localFile, mimeTypeOf)
            return
        }

        if (!proxyAndStream(call, target)) {
            MorganiteLog.d(Morganite.TAG, "Resource ${target.hash} not found on any server")
            call.respond(HttpStatusCode.NotFound)
        }
    }

    internal suspend fun headBlob(
        call: ApplicationCall,
        localLookup: (String) -> File? = fileStore::getFileByHash,
        mimeTypeOf: suspend (hash: String, file: File) -> String = { _, file -> fileStore.detectMimeType(file) },
    ) {
        val path = call.request.path()
        MorganiteLog.d(Morganite.TAG, "HEAD request: $path")
        val target = parseBlobTarget(path)
        if (target == null) {
            MorganiteLog.d(Morganite.TAG, "Invalid SHA-256 hash in path: $path")
            call.respond(HttpStatusCode.BadRequest)
            return
        }

        val file = resolveFileForHead(call, target, localLookup)
        if (file == null) {
            MorganiteLog.d(Morganite.TAG, "File not found for hash: ${target.hash}")
            call.respond(HttpStatusCode.NotFound)
            return
        }

        respondHeadMetadata(call, target.hash, file, mimeTypeOf)
    }

    private suspend fun serveLocalFile(
        call: ApplicationCall,
        hash: String,
        file: File,
        mimeTypeOf: suspend (String, File) -> String,
    ) {
        val hashETag = "\"$hash\""
        if (call.request.header(HttpHeaders.IfNoneMatch) == hashETag) {
            MorganiteLog.d(Morganite.TAG, "Serving $hash (Not Modified)")
            call.respond(HttpStatusCode.NotModified)
            return
        }
        val mimeType = mimeTypeOf(hash, file)
        MorganiteLog.d(Morganite.TAG, "Serving $hash from local storage ($mimeType)")
        call.respondFile(file) {
            call.response.headers.appendIfAbsent(HttpHeaders.ContentType, mimeType)
            call.response.headers.appendIfAbsent(HttpHeaders.ETag, hashETag)
        }
    }

    private suspend fun proxyAndStream(call: ApplicationCall, target: BlobTarget): Boolean {
        val xsServers = call.request.queryParameters.getAll("xs").orEmpty()
        val authorPubkeys = call.request.queryParameters.getAll("as").orEmpty()
        MorganiteLog.d(Morganite.TAG, "${target.hash} not found locally. Attempting proxy (xs: ${xsServers.size}, as: ${authorPubkeys.size})")

        if (xsServers.any { server -> blobFetcher.tryFetchAndStream(server, target.hash, target.extension, call) }) {
            return true
        }
        return authorPubkeys.any { pubkey ->
            fetchAuthorServers(pubkey).any { server ->
                blobFetcher.tryFetchAndStream(server, target.hash, target.extension, call)
            }
        }
    }

    private suspend fun resolveFileForHead(
        call: ApplicationCall,
        target: BlobTarget,
        localLookup: (String) -> File?,
    ): File? {
        localLookup(target.hash)?.takeIf { it.exists() }?.let { return it }

        val xsServers = call.request.queryParameters.getAll("xs").orEmpty()
        val authorPubkeys = call.request.queryParameters.getAll("as").orEmpty()
        MorganiteLog.d(Morganite.TAG, "${target.hash} not found locally for HEAD. Attempting proxy (xs: ${xsServers.size}, as: ${authorPubkeys.size})")

        val fetchedFromHint = xsServers.any { server ->
            blobFetcher.tryFetchAndSave(server, target.hash, target.extension)
        }
        val fetched = fetchedFromHint ||
            authorPubkeys.any { pubkey ->
                fetchAuthorServers(pubkey).any { server ->
                    blobFetcher.tryFetchAndSave(server, target.hash, target.extension)
                }
            }
        return if (fetched) localLookup(target.hash)?.takeIf { it.exists() } else null
    }

    private suspend fun respondHeadMetadata(
        call: ApplicationCall,
        hash: String,
        file: File,
        mimeTypeOf: suspend (String, File) -> String,
    ) {
        val mimeType = mimeTypeOf(hash, file)
        val length = file.length()
        MorganiteLog.d(Morganite.TAG, "HEAD response for $hash: $mimeType, $length bytes")
        val type = runCatching { ContentType.parse(mimeType) }.getOrDefault(ContentType.Application.OctetStream)
        call.response.headers.appendIfAbsent(HttpHeaders.ETag, "\"$hash\"")
        call.respond(
            object : OutgoingContent.NoContent() {
                override val status = HttpStatusCode.OK
                override val contentType = type
                override val contentLength = length
            },
        )
    }

    private fun subscribeLifecycleEvents() {
        server.application.monitor.subscribe(ApplicationStarted) {
            isRunning.value = true
            MorganiteLog.d(Morganite.TAG, "Server started")
        }
        server.application.monitor.subscribe(ApplicationStopped) {
            isRunning.value = false
            MorganiteLog.d(Morganite.TAG, "Server stopped")
        }
    }

    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private fun createKtorServer(): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> = embeddedServer(
        CIO,
        port = SERVER_PORT,
        host = "0.0.0.0",
    ) {
        install(PartialContent)
        install(CachingHeaders)

        routing {
            route("/") {
                options {
                    call.applyCorsHeaders()
                    call.respond(HttpStatusCode.OK)
                }
                head { call.respondText("") }
            }
            route("/{path...}") {
                options {
                    call.applyCorsHeaders()
                    call.respond(HttpStatusCode.OK)
                }
                get { serveBlob(call) }
                head { headBlob(call) }
            }
        }
    }

    private fun parseBlobTarget(path: String): BlobTarget? {
        val match = BLOB_PATH_REGEX.find(path) ?: return null
        return BlobTarget(
            hash = match.groupValues[1],
            extension = match.groupValues.getOrNull(2).orEmpty(),
        )
    }

    private class BlobTarget(val hash: String, val extension: String)

    companion object {
        private val BLOB_PATH_REGEX = Regex("([0-9a-f]{64})(\\.[a-z0-9]+)?")
    }
}
