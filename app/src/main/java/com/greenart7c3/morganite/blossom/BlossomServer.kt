package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.COPY_BUFFER_SIZE
import com.greenart7c3.morganite.CustomHttpServer
import com.greenart7c3.morganite.applyCorsHeaders
import com.greenart7c3.morganite.cancelPortInUseNotification
import com.greenart7c3.morganite.canBindPort
import com.greenart7c3.morganite.BLOSSOM_PORT_IN_USE_NOTIFICATION_ID
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.models.BlobDescriptor
import com.greenart7c3.morganite.models.SettingsManager
import com.greenart7c3.morganite.notifyPortInUse
import com.greenart7c3.morganite.toHex
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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
import io.ktor.server.request.contentType
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.apache.tika.Tika
import org.apache.tika.mime.MimeTypes
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Port the Blossom server listens on, next to the cache on [com.greenart7c3.morganite.SERVER_PORT]. */
const val BLOSSOM_SERVER_PORT = 24243

private const val TAG = "BlossomServer"
private const val HEADER_SHA256 = "X-SHA-256"
private const val HEADER_CONTENT_LENGTH = "X-Content-Length"
private const val HEADER_CONTENT_TYPE = "X-Content-Type"
private const val HEADER_REASON = "X-Reason"

private val HEX_HASH = Regex("^[0-9a-f]{64}$")

/**
 * A Blossom server (BUD-01/02/04/05/06/09) running on [BLOSSOM_SERVER_PORT],
 * alongside the BUD-10 cache on its own port.
 *
 * Reads are public; everything that writes (upload, media, mirror, delete) needs
 * a valid kind-24242 authorization event from a pubkey the user allowlisted.
 * Uploaded blobs are stored apart from the download cache and are never pruned.
 */
class BlossomServer(
    val uploadStore: UploadStore,
    val httpServer: CustomHttpServer,
    val database: BlossomDatabase,
    val settingsManager: SettingsManager,
) {
    val isRunning = MutableStateFlow(value = false)
    val portInUse = MutableStateFlow(value = false)

    private lateinit var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>

    private val dao get() = database.uploadDao()

    // Detecting MIME types happens on every stored blob; a Tika instance loads the
    // whole registry, so build it once (same as the cache's FileStore).
    private val tika = Tika()

    suspend fun start() {
        if (isRunning.value) return
        // The CIO engine binds from an internal coroutine, where a BindException
        // would escape as an unhandled coroutine exception and kill the process.
        // Probing the port up front lets us fail with a readable message instead.
        if (!canBindPort(BLOSSOM_SERVER_PORT)) {
            portInUse.value = true
            MorganiteLog.e(TAG, "Port $BLOSSOM_SERVER_PORT is already in use by another app")
            notifyPortInUse(BLOSSOM_SERVER_PORT, BLOSSOM_PORT_IN_USE_NOTIFICATION_ID)
            return
        }
        portInUse.value = false
        cancelPortInUseNotification(BLOSSOM_PORT_IN_USE_NOTIFICATION_ID)

        // Always build a fresh engine: a CIO engine that was stopped does not bind
        // its port again when it is restarted, it only reports ApplicationStarted.
        MorganiteLog.d(TAG, "Starting BlossomServer on port $BLOSSOM_SERVER_PORT")
        server = startKtorServer()
        startMonitoring()
        server.startSuspend()
    }

    suspend fun stop() {
        if (!::server.isInitialized || !isRunning.value) {
            isRunning.value = false
            return
        }
        MorganiteLog.d(TAG, "Stopping BlossomServer")
        server.stopSuspend()
    }

    fun dismissPortInUseError() {
        portInUse.value = false
        cancelPortInUseNotification(BLOSSOM_PORT_IN_USE_NOTIFICATION_ID)
    }

    private fun startMonitoring() {
        server.application.monitor.subscribe(ApplicationStarted) {
            isRunning.value = true
            MorganiteLog.d(TAG, "Server started")
        }

        server.application.monitor.subscribe(ApplicationStopped) {
            isRunning.value = false
            MorganiteLog.d(TAG, "Server stopped")
        }
    }

    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private fun startKtorServer(): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> {
        return embeddedServer(
            CIO,
            port = BLOSSOM_SERVER_PORT,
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

                    // Health check (BUD-01)
                    head {
                        call.respondText("")
                    }

                    get {
                        call.applyCorsHeaders()
                        call.respondText("Morganite Blossom server")
                    }
                }

                put("/upload") { handleUpload(call, BlossomVerb.UPLOAD) }
                head("/upload") { handleUploadCheck(call, BlossomVerb.UPLOAD) }
                put("/media") { handleUpload(call, BlossomVerb.MEDIA) }
                head("/media") { handleUploadCheck(call, BlossomVerb.MEDIA) }
                put("/mirror") { handleMirror(call) }
                put("/report") { handleReport(call) }
                get("/list/{pubkey}") { handleList(call) }
                delete("/{path...}") { handleDelete(call) }

                options("/{path...}") {
                    call.applyCorsHeaders()
                    call.respond(HttpStatusCode.OK)
                }

                // Blobs: the upload store first, then the download cache, then the
                // BUD-10 xs/as proxy hints (which fill the cache, not the uploads).
                get("/{path...}") {
                    call.applyCorsHeaders()
                    httpServer.serveBlob(call, ::localLookup)
                }

                head("/{path...}") {
                    call.applyCorsHeaders()
                    httpServer.headBlob(call, ::localLookup)
                }
            }
        }
    }

    private fun localLookup(hash: String): File? =
        uploadStore.get(hash) ?: httpServer.fileStore.getFileByHash(hash)

    /**
     * Validates the `Authorization` header for [verb] and returns the auth event,
     * or null when it already answered with the failure (BUD-01).
     */
    private suspend fun ApplicationCall.requireAuth(
        verb: String,
        hash: String?,
        requireAllowlist: Boolean,
    ): Event? {
        applyCorsHeaders()
        val event = parseAuthorizationHeader(request.header(HttpHeaders.Authorization))
        if (event == null) {
            respondError(HttpStatusCode.Unauthorized, "Missing or invalid authorization event")
            return null
        }

        val outcome = checkBlossomAuth(
            event = event.toBlossomAuthData(),
            verb = verb,
            hash = hash,
            host = request.header(HttpHeaders.Host),
            allowedPubkeys = settingsManager.settings.value.allowedPubkeys,
            requireAllowlist = requireAllowlist,
            nowSeconds = System.currentTimeMillis() / 1000,
        )
        if (outcome is BlossomAuthOutcome.Denied) {
            respondError(HttpStatusCode.fromValue(outcome.status), outcome.reason)
            return null
        }
        return event
    }

    private suspend fun ApplicationCall.respondError(status: HttpStatusCode, reason: String) {
        MorganiteLog.d(TAG, "Responding $status ($reason) to ${request.path()}")
        response.headers.appendIfAbsent(HEADER_REASON, reason)
        respond(status, reason)
    }

    /**
     * BUD-02 upload. The body is streamed to a temp file while being hashed, then
     * stored under its sha256 and recorded with the uploading pubkey as owner.
     */
    private suspend fun handleUpload(call: ApplicationCall, verb: String) {
        val event = call.requireAuth(verb, hash = null, requireAllowlist = true) ?: return

        val declaredHash = call.request.header(HEADER_SHA256)?.lowercase()
        if (declaredHash != null && !HEX_HASH.matches(declaredHash)) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid $HEADER_SHA256 header")
            return
        }

        val declaredLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
        if (declaredLength != null && !uploadStore.hasSpaceFor(declaredLength)) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }

        val tempFile = File.createTempFile("upload-", ".tmp")
        val hashed = try {
            withContext(Dispatchers.IO) { readBodyAndHash(call, tempFile) }
        } catch (e: Exception) {
            tempFile.delete()
            MorganiteLog.e(TAG, "Could not read the uploaded body", e)
            call.respondError(HttpStatusCode.BadRequest, "Could not read the request body")
            return
        }
        val (hash, size) = hashed

        if (declaredHash != null && declaredHash != hash) {
            tempFile.delete()
            MorganiteLog.w(TAG, "Upload declared $declaredHash but hashed to $hash")
            call.respondError(HttpStatusCode.BadRequest, "Content does not match $HEADER_SHA256")
            return
        }
        if (hash !in event.blossomHashes()) {
            tempFile.delete()
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event does not cover this blob")
            return
        }

        val type = resolveMimeType(call, tempFile)
        store(tempFile, hash, size, type, event.pubKey)
        call.respondDescriptor(describe(hash, size, type, System.currentTimeMillis() / 1000, call.request.header(HttpHeaders.Host)))
    }

    /**
     * BUD-06 upload check: tells the client up front whether an upload would be
     * accepted, without transferring the blob.
     */
    private suspend fun handleUploadCheck(call: ApplicationCall, verb: String) {
        val event = call.requireAuth(verb, hash = null, requireAllowlist = true) ?: return

        val hash = call.request.header(HEADER_SHA256)?.lowercase()
        if (hash == null || !HEX_HASH.matches(hash)) {
            call.respondError(HttpStatusCode.BadRequest, "Missing or invalid $HEADER_SHA256 header")
            return
        }
        val length = call.request.header(HEADER_CONTENT_LENGTH)?.toLongOrNull()
        if (length == null || length <= 0) {
            call.respondError(HttpStatusCode.BadRequest, "Missing or invalid $HEADER_CONTENT_LENGTH header")
            return
        }
        val contentType = call.request.header(HEADER_CONTENT_TYPE)
        if (contentType != null && runCatching { ContentType.parse(contentType) }.isFailure) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid $HEADER_CONTENT_TYPE header")
            return
        }
        if (hash !in event.blossomHashes()) {
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event does not cover this blob")
            return
        }
        if (!uploadStore.hasSpaceFor(length)) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }

        call.respondText("", status = HttpStatusCode.OK)
    }

    /** BUD-04 mirror: the server downloads the blob from another URL and stores it. */
    private suspend fun handleMirror(call: ApplicationCall) {
        val event = call.requireAuth(BlossomVerb.UPLOAD, hash = null, requireAllowlist = true) ?: return

        // BUD-04 says `{"url": ...}`, but nak sends the Go default `{"URL": ...}`,
        // so accept both spellings.
        val payload = runCatching { JSONObject(call.receiveText()) }.getOrNull()
        val url = payload?.optString("url")?.ifBlank { payload.optString("URL") }
        if (url.isNullOrBlank()) {
            call.respondError(HttpStatusCode.BadRequest, "Missing url in request body")
            return
        }

        val downloaded = httpServer.downloadToTemp(url)
        if (downloaded == null) {
            call.respondError(HttpStatusCode.BadRequest, "Could not download $url")
            return
        }
        val (tempFile, hash) = downloaded

        if (hash !in event.blossomHashes()) {
            tempFile.delete()
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event does not cover this blob")
            return
        }

        val size = tempFile.length()
        val type = resolveMimeType(call, tempFile, skipRequestType = true)
        store(tempFile, hash, size, type, event.pubKey)
        call.respondDescriptor(describe(hash, size, type, System.currentTimeMillis() / 1000, call.request.header(HttpHeaders.Host)))
    }

    /** BUD-02 list: descriptors of the blobs a pubkey owns, newest first. */
    private suspend fun handleList(call: ApplicationCall) {
        val pubkey = call.parameters["pubkey"]
        if (pubkey == null || !HEX_HASH.matches(pubkey.lowercase())) {
            call.applyCorsHeaders()
            call.respondError(HttpStatusCode.BadRequest, "Invalid pubkey")
            return
        }
        val event = call.requireAuth(BlossomVerb.LIST, hash = null, requireAllowlist = false) ?: return
        if (event.pubKey != pubkey) {
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event is for another pubkey")
            return
        }

        val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
        val until = call.request.queryParameters["until"]?.toLongOrNull() ?: Long.MAX_VALUE
        val host = call.request.header(HttpHeaders.Host)

        val json = dao.listByPubkey(pubkey, since, until).joinToString(",", "[", "]") { entity ->
            describe(entity.sha256, entity.size, entity.type, entity.uploaded, host).toJson()
        }
        call.respondText(json, ContentType.Application.Json)
    }

    /** Deletes the caller's ownership; the file goes away with the last owner. */
    private suspend fun handleDelete(call: ApplicationCall) {
        val hash = HASH_IN_PATH.find(call.request.path())?.groupValues?.get(1)
        if (hash == null) {
            call.applyCorsHeaders()
            call.respondError(HttpStatusCode.BadRequest, "Invalid SHA-256 hash")
            return
        }
        val event = call.requireAuth(BlossomVerb.DELETE, hash = hash, requireAllowlist = true) ?: return

        val owners = dao.owners(hash)
        if (event.pubKey !in owners) {
            call.respondError(HttpStatusCode.NotFound, "Blob not found")
            return
        }

        dao.deleteOwner(hash, event.pubKey)
        if (dao.owners(hash).isEmpty()) {
            uploadStore.delete(hash)
        }
        MorganiteLog.d(TAG, "Deleted $hash for ${event.pubKey}")
        call.respondText("", status = HttpStatusCode.OK)
    }

    /** BUD-09 report: stores a NIP-56 (kind 1984) report about one or more blobs. */
    private suspend fun handleReport(call: ApplicationCall) {
        call.applyCorsHeaders()
        val body = call.receiveText()
        val event = runCatching { Event.fromJsonOrNull(body) }.getOrNull()
        if (event == null) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid report event")
            return
        }
        if (event.kind != REPORT_KIND) {
            call.respondError(HttpStatusCode.BadRequest, "Expected a kind $REPORT_KIND report event")
            return
        }
        if (!runCatching { event.verify() }.getOrDefault(false)) {
            call.respondError(HttpStatusCode.Unauthorized, "Invalid report signature")
            return
        }

        val reported = event.tags.filter { it.size > 1 && it[0] == "x" }
        if (reported.isEmpty()) {
            call.respondError(HttpStatusCode.BadRequest, "Report has no x tag")
            return
        }
        for (tag in reported) {
            dao.insertReport(
                ReportEntity(
                    id = event.id,
                    sha256 = tag[1],
                    reporterPubkey = event.pubKey,
                    reportType = tag.getOrNull(2) ?: "other",
                    content = event.content,
                    createdAt = event.createdAt,
                    eventJson = body,
                ),
            )
        }
        MorganiteLog.w(TAG, "Received report from ${event.pubKey} about ${reported.size} blob(s)")
        call.respondText("", status = HttpStatusCode.OK)
    }

    private suspend fun store(tempFile: File, hash: String, size: Long, type: String, pubkey: String) {
        uploadStore.put(tempFile, hash)
        dao.insertUpload(
            UploadEntity(
                sha256 = hash,
                pubkey = pubkey,
                size = size,
                type = type,
                uploaded = System.currentTimeMillis() / 1000,
            ),
        )
        MorganiteLog.d(TAG, "Stored $hash ($size bytes, $type) for $pubkey")
    }

    /** Request content type when the client sent a real one, Tika's guess otherwise. */
    private fun resolveMimeType(call: ApplicationCall, file: File, skipRequestType: Boolean = false): String {
        if (!skipRequestType) {
            val declared = runCatching { call.request.contentType().withoutParameters().toString() }.getOrNull()
            if (!declared.isNullOrBlank() && declared != ContentType.Application.OctetStream.toString()) {
                return declared
            }
        }
        return runCatching { tika.detect(file) }.getOrDefault(ContentType.Application.OctetStream.toString())
    }

    private fun describe(hash: String, size: Long, type: String, uploaded: Long, host: String?): BlobDescriptor {
        return BlobDescriptor(
            url = blobUrl(hash, type, host),
            sha256 = hash,
            size = size,
            type = type,
            uploaded = uploaded,
        )
    }

    /**
     * Public URL of a blob: the configured base URL when the user set one (the
     * device is usually behind a tunnel or reverse proxy), otherwise the address
     * the client itself used.
     */
    private fun blobUrl(hash: String, type: String, host: String?): String {
        val configured = settingsManager.settings.value.publicBaseUrl.trim().trimEnd('/')
        val base = configured.ifBlank { "http://" + (host ?: "localhost:$BLOSSOM_SERVER_PORT") }
        return "$base/$hash${extensionFor(type)}"
    }

    private fun extensionFor(type: String): String = runCatching {
        MimeTypes.getDefaultMimeTypes().forName(type).extension
    }.getOrNull().orEmpty()

    // Reads the request body once, hashing and writing it to [tempFile] in the
    // same pass over the data. Runs on Dispatchers.IO: both the channel read and
    // the file write block.
    private suspend fun readBodyAndHash(call: ApplicationCall, tempFile: File): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        call.receiveChannel().toInputStream().use { input ->
            tempFile.outputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    size += read
                }
            }
        }
        return digest.digest().toHex() to size
    }

    private suspend fun ApplicationCall.respondDescriptor(descriptor: BlobDescriptor) {
        respondText(descriptor.toJson(), ContentType.Application.Json)
    }

    companion object {
        /** NIP-56 report event kind (BUD-09). */
        private const val REPORT_KIND = 1984

        private val HASH_IN_PATH = Regex("([0-9a-f]{64})")
    }
}
