package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.COPY_BUFFER_SIZE
import com.greenart7c3.morganite.CustomHttpServer
import com.greenart7c3.morganite.SizeLimitExceededException
import com.greenart7c3.morganite.applyCorsHeaders
import com.greenart7c3.morganite.cancelPortInUseNotification
import com.greenart7c3.morganite.canBindPort
import com.greenart7c3.morganite.BLOSSOM_PORT_IN_USE_NOTIFICATION_ID
import com.greenart7c3.morganite.localIpv4Address
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.models.BlobDescriptor
import com.greenart7c3.morganite.models.SettingsManager
import com.greenart7c3.morganite.notifyPortInUse
import com.greenart7c3.morganite.respondOptions
import com.greenart7c3.morganite.toHex
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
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
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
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
 * A Blossom server (BUD-01/02/04/05/06/08/09/11/12/13, resolving BUD-10 URIs and
 * BUD-03 server lists for mirrors) running on [BLOSSOM_SERVER_PORT], alongside the
 * local cache on its own port.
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

            // BUD-01: Access-Control-Allow-Origin on *all* responses, including the
            // ones Ktor produces itself (unmatched routes, exceptions). Only headers
            // that are the same everywhere go here: the per-endpoint method lists
            // are set by respondOptions, and appendIfAbsent would let a default
            // set here win over them.
            intercept(ApplicationCallPipeline.Plugins) {
                context.response.headers.appendIfAbsent("Access-Control-Allow-Origin", "*")
                context.response.headers.appendIfAbsent("Access-Control-Expose-Headers", "Allow, X-Reason, *")
            }

            routing {
                // BUD-01 feature discovery: every endpoint answers OPTIONS with
                // exactly the methods it supports.
                options("/upload") { call.respondOptions(METHODS_UPLOAD) }
                options("/media") { call.respondOptions(METHODS_UPLOAD) }
                options("/mirror") { call.respondOptions(METHODS_PUT_ONLY) }
                options("/report") { call.respondOptions(METHODS_PUT_ONLY) }
                options("/list/{pubkey}") { call.respondOptions(METHODS_LIST) }
                options("/{path...}") { call.respondOptions(METHODS_BLOB) }

                // ...and answers the methods it does not support with 405 and the
                // same list in `Allow`, instead of falling through to the blob
                // routes (GET /upload used to be read as a blob path).
                methodNotAllowedRoutes("/", METHODS_ROOT)
                methodNotAllowedRoutes("/upload", METHODS_UPLOAD)
                methodNotAllowedRoutes("/media", METHODS_UPLOAD)
                methodNotAllowedRoutes("/mirror", METHODS_PUT_ONLY)
                methodNotAllowedRoutes("/report", METHODS_PUT_ONLY)
                methodNotAllowedRoutes("/list/{pubkey}", METHODS_LIST)
                methodNotAllowedRoutes("/{path...}", METHODS_BLOB)

                route("/") {
                    options {
                        call.respondOptions(METHODS_ROOT)
                    }

                    // Health check
                    head {
                        call.respondText("")
                    }

                    // BUD-09: a landing page with the rules that affect reports.
                    get {
                        call.respondText(LANDING_PAGE)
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
                put("/{path...}") { handlePutBlob(call) }
                post("/{path...}") { handlePostBlob(call) }

                // Blobs: the upload store first, then the download cache, then the
                // BUD-10 xs/as proxy hints (which fill the cache, not the uploads).
                get("/{path...}") {
                    if (blobHashFromPath(call.request.path()) == null) {
                        return@get call.respondError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
                    }
                    httpServer.serveBlob(call, ::localLookup, ::servedMimeType)
                }

                head("/{path...}") {
                    if (blobHashFromPath(call.request.path()) == null) {
                        return@head call.respondError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
                    }
                    // BUD-01: signal Range support on HEAD.
                    call.response.headers.appendIfAbsent(HttpHeaders.AcceptRanges, "bytes")
                    httpServer.headBlob(call, ::localLookup, ::servedMimeType)
                }
            }
        }
    }

    /** Registers a 405 handler on [path] for every common method not in [allowed]. */
    private fun Route.methodNotAllowedRoutes(path: String, allowed: String) {
        val supported = allowed.split(",").map { it.trim() }.toSet()
        for (method in UNSUPPORTED_CANDIDATES) {
            if (method.value in supported) continue
            route(path, method) {
                handle {
                    call.response.headers.appendIfAbsent(HttpHeaders.Allow, allowed)
                    call.applyCorsHeaders(allowed)
                    call.respondError(HttpStatusCode.MethodNotAllowed, "${method.value} is not supported on this endpoint")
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
            publicBaseUrl = settingsManager.settings.value.publicBaseUrl,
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

    /** A request body hashed into a temp file by [receiveBlob]. */
    private class ReceivedBlob(val file: File, val hash: String, val size: Long)

    /**
     * Streams the request body to a temp file while hashing it, bounded by the free
     * space. Returns null once it has answered with the failure: 413 when too large,
     * 400 when unreadable, and 409 (BUD-02/05/13) when [expectedHash] is set and the
     * bytes hash to something else, in which case nothing is kept.
     */
    private suspend fun receiveBlob(call: ApplicationCall, expectedHash: String?, conflictReason: String): ReceivedBlob? {
        val declaredLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
        if (declaredLength != null && !uploadStore.hasSpaceFor(declaredLength)) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return null
        }

        val tempFile = File.createTempFile("upload-", ".tmp")
        val (hash, size) = try {
            withContext(Dispatchers.IO) { readBodyAndHash(call, tempFile, uploadStore.availableBytes()) }
        } catch (e: SizeLimitExceededException) {
            // A chunked body has no Content-Length to check up front.
            tempFile.delete()
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return null
        } catch (e: Exception) {
            tempFile.delete()
            MorganiteLog.e(TAG, "Could not read the uploaded body", e)
            call.respondError(HttpStatusCode.BadRequest, "Could not read the request body")
            return null
        }

        if (expectedHash != null && expectedHash != hash) {
            tempFile.delete()
            MorganiteLog.w(TAG, "Upload expected $expectedHash but hashed to $hash")
            call.respondError(HttpStatusCode.Conflict, conflictReason)
            return null
        }
        return ReceivedBlob(tempFile, hash, size)
    }

    /**
     * BUD-02 `PUT /upload` and BUD-05 `PUT /media` (stored as-is). The body is
     * streamed to a temp file while being hashed, then stored under its sha256 and
     * recorded with the uploading pubkey as owner.
     *
     * BUD-11 scopes `/media` to the `X-SHA-256` header. Legacy `/upload` is not in
     * its table; it is held to the same rule as `PUT /<sha256>`: the token's x tags
     * must name the blob, so an unscoped upload token is not accepted.
     */
    private suspend fun handleUpload(call: ApplicationCall, verb: String) {
        val declaredHash = call.request.header(HEADER_SHA256)?.lowercase()
        if (declaredHash != null && !HEX_HASH.matches(declaredHash)) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid $HEADER_SHA256 header")
            return
        }
        val isMedia = verb == BlossomVerb.MEDIA
        val event = call.requireAuth(verb, hash = if (isMedia) declaredHash else null, requireAllowlist = true) ?: return

        val received = receiveBlob(call, declaredHash, "Content does not match $HEADER_SHA256") ?: return

        if (received.hash !in event.blossomHashes()) {
            received.file.delete()
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event does not cover this blob")
            return
        }

        val type = resolveMimeType(call, received.file)
        respondStored(call, store(received.file, received.hash, received.size, type, event.pubKey))
    }

    /**
     * BUD-13 `PUT /<sha256>`: an upload named by its hash. The token must cover the
     * path hash before the body is read, and a body hashing to anything else is
     * refused with 409 without being kept.
     */
    private suspend fun handlePutBlob(call: ApplicationCall) {
        val hash = blobHashFromPath(call.request.path())
        if (hash == null) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
            return
        }
        // Remote sources only go in the body of POST /<sha256>.
        if (call.request.queryParameters.contains("url")) {
            call.respondError(HttpStatusCode.BadRequest, "PUT /<sha256> does not take a url parameter, use POST to mirror")
            return
        }
        val event = call.requireAuth(BlossomVerb.UPLOAD, hash = hash, requireAllowlist = true) ?: return
        val received = receiveBlob(call, hash, "Content does not match the sha256 in the path") ?: return

        val type = resolveMimeType(call, received.file)
        respondStored(call, store(received.file, received.hash, received.size, type, event.pubKey))
    }

    /**
     * BUD-13 `POST /<sha256>`: mirror the blob from the sources listed in the body
     * (http(s) URLs and BUD-10 `blossom:` URIs, one per line). The list is
     * validated before anything is fetched; sources are tried in order until one
     * returns the right bytes.
     */
    private suspend fun handlePostBlob(call: ApplicationCall) {
        val hash = blobHashFromPath(call.request.path())
        if (hash == null) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
            return
        }
        val event = call.requireAuth(BlossomVerb.UPLOAD, hash = hash, requireAllowlist = true) ?: return

        val bytes = try {
            withContext(Dispatchers.IO) { readBodyBytes(call, MAX_SOURCE_LIST_BYTES) }
        } catch (e: SizeLimitExceededException) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Source list is larger than $MAX_SOURCE_LIST_BYTES bytes")
            return
        }
        val body = decodeUtf8Strict(bytes)
        if (body == null) {
            call.respondError(HttpStatusCode.BadRequest, "Request body is not valid UTF-8")
            return
        }
        val sources = when (val parsed = parseMirrorSources(body, hash)) {
            is MirrorSourcesResult.Invalid -> {
                call.respondError(HttpStatusCode.fromValue(parsed.status), parsed.reason)
                return
            }
            is MirrorSourcesResult.Valid -> parsed.sources
        }

        // Already stored: no need to fetch, only record the new owner.
        uploadStore.get(hash)?.let { existing ->
            respondStored(call, recordOwner(hash, event.pubKey, existing.length(), existingType(hash, existing), created = false))
            return
        }

        var sawWrongBlob = false
        val tried = mutableSetOf<String>()

        // Fetches one candidate URL; true once the blob is stored.
        suspend fun attempt(url: String, expectedSize: Long?): Boolean {
            if (!tried.add(url)) return false
            val downloaded = httpServer.downloadToTemp(url, uploadStore.availableBytes(), expectedSize) ?: return false
            if (downloaded.sha256 != hash) {
                MorganiteLog.w(TAG, "$url served ${downloaded.sha256}, not $hash")
                downloaded.file.delete()
                sawWrongBlob = true
                return false
            }
            // The origin's Content-Type describes the blob; the request's only
            // describes the source list (BUD-13).
            val type = declaredMimeType(downloaded.contentType) ?: detectMimeType(downloaded.file)
            respondStored(call, store(downloaded.file, hash, downloaded.file.length(), type, event.pubKey))
            return true
        }

        try {
            for (source in sources) {
                when (source) {
                    is MirrorSource.Http -> if (attempt(source.url, null)) return
                    is MirrorSource.Blossom -> {
                        // BUD-10 resolution: the xs server hints first, then the
                        // BUD-03 server lists of the as authors (fetched only if
                        // the hints did not have it, as that needs relays).
                        for (server in source.servers) {
                            for (url in blobUrlsForServerHint(server, source.hash, source.extension)) {
                                if (attempt(url, source.size)) return
                            }
                        }
                        for (author in source.authors) {
                            val servers = runCatching { httpServer.fetchAuthorServers(author) }.getOrDefault(emptyList())
                            for (server in servers.filter { isHttpUrl(it) }) {
                                val url = "${server.trimEnd('/')}/${source.hash}.${source.extension}"
                                if (attempt(url, source.size)) return
                            }
                        }
                    }
                }
            }
        } catch (e: SizeLimitExceededException) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }

        if (sawWrongBlob) {
            call.respondError(HttpStatusCode.Conflict, "The sources served a different blob than $hash")
        } else {
            call.respondError(HttpStatusCode.BadGateway, "Could not fetch $hash from any source")
        }
    }

    /**
     * BUD-06 upload check: tells the client up front whether an upload would be
     * accepted, without transferring the blob.
     */
    private suspend fun handleUploadCheck(call: ApplicationCall, verb: String) {
        val hash = call.request.header(HEADER_SHA256)?.lowercase()
        if (hash == null || !HEX_HASH.matches(hash)) {
            call.respondError(HttpStatusCode.BadRequest, "Missing or invalid $HEADER_SHA256 header")
            return
        }
        val lengthHeader = call.request.header(HEADER_CONTENT_LENGTH)
        if (lengthHeader == null) {
            call.respondError(HttpStatusCode.LengthRequired, "Missing $HEADER_CONTENT_LENGTH header")
            return
        }
        val length = lengthHeader.trim().toLongOrNull()
        if (length == null || length < 0) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid $HEADER_CONTENT_LENGTH header")
            return
        }
        val contentType = call.request.header(HEADER_CONTENT_TYPE)
        if (contentType != null && runCatching { ContentType.parse(contentType) }.isFailure) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid $HEADER_CONTENT_TYPE header")
            return
        }
        // BUD-11: the token's x tags must name the X-SHA-256 hash.
        call.requireAuth(verb, hash = hash, requireAllowlist = true) ?: return
        if (!uploadStore.hasSpaceFor(length)) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }

        call.respondText("", status = HttpStatusCode.OK)
    }

    /**
     * BUD-04 `PUT /mirror` (legacy; BUD-13 `POST /<sha256>` replaces it): the
     * server downloads the blob from another URL and stores it.
     */
    private suspend fun handleMirror(call: ApplicationCall) {
        val event = call.requireAuth(BlossomVerb.UPLOAD, hash = null, requireAllowlist = true) ?: return
        // BUD-11: the x tag is required here; its hash is only known after the download.
        val hashes = event.blossomHashes()
        if (hashes.isEmpty()) {
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event has no x tag")
            return
        }

        // BUD-04 says `{"url": ...}`, but nak sends the Go default `{"URL": ...}`,
        // so accept both spellings.
        val payload = runCatching {
            JSONObject(withContext(Dispatchers.IO) { readBodyText(call, MAX_SOURCE_LIST_BYTES) })
        }.getOrNull()
        val url = payload?.optString("url")?.ifBlank { payload.optString("URL") }
        if (url.isNullOrBlank() || !isHttpUrl(url)) {
            call.respondError(HttpStatusCode.BadRequest, "Missing or invalid url in request body")
            return
        }

        val downloaded = try {
            httpServer.downloadToTemp(url, maxBytes = uploadStore.availableBytes())
        } catch (e: SizeLimitExceededException) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }
        if (downloaded == null) {
            call.respondError(HttpStatusCode.BadGateway, "Could not download $url")
            return
        }

        if (downloaded.sha256 !in hashes) {
            downloaded.file.delete()
            call.respondError(HttpStatusCode.Conflict, "The mirrored blob does not match the authorized x tag")
            return
        }

        // The origin's Content-Type describes the blob (BUD-04 SHOULD).
        val type = declaredMimeType(downloaded.contentType) ?: detectMimeType(downloaded.file)
        respondStored(call, store(downloaded.file, downloaded.sha256, downloaded.file.length(), type, event.pubKey))
    }

    /**
     * BUD-12 list: descriptors of the blobs a pubkey owns, newest first, with
     * `cursor`/`limit` paging (and the deprecated `since`/`until` range).
     */
    private suspend fun handleList(call: ApplicationCall) {
        // Lowercased once so the comparison with the event and the query agree.
        val pubkey = call.parameters["pubkey"]?.lowercase()
        if (pubkey == null || !HEX_HASH.matches(pubkey)) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid pubkey")
            return
        }
        val params = call.request.queryParameters
        val query = parseListQuery(params["cursor"], params["limit"], params["since"], params["until"])
        if (query == null) {
            call.respondError(HttpStatusCode.BadRequest, "Malformed cursor, limit, since or until parameter")
            return
        }
        val event = call.requireAuth(BlossomVerb.LIST, hash = null, requireAllowlist = false) ?: return
        if (event.pubKey != pubkey) {
            call.respondError(HttpStatusCode.Unauthorized, "Authorization event is for another pubkey")
            return
        }

        val limit = query.limit ?: -1
        val page = if (query.cursor == null) {
            dao.listByPubkey(pubkey, query.since, query.until, limit)
        } else {
            val cursorRow = dao.getOwned(query.cursor, pubkey)
            if (cursorRow == null) {
                call.respondError(HttpStatusCode.BadRequest, "Unknown cursor")
                return
            }
            dao.listByPubkeyAfter(pubkey, query.since, query.until, cursorRow.uploaded, cursorRow.sha256, limit)
        }
        val host = call.request.header(HttpHeaders.Host)

        val json = page.joinToString(",", "[", "]") { entity ->
            describe(entity.sha256, entity.size, entity.type, entity.uploaded, host).toJson()
        }
        call.respondText(json, ContentType.Application.Json)
    }

    /**
     * Deletes the caller's ownership; the file goes away with the last owner.
     * Not restricted to the allowlist: only an owner can delete, and a key that was
     * removed from the allowlist must still be able to take its blobs down.
     */
    private suspend fun handleDelete(call: ApplicationCall) {
        val hash = blobHashFromPath(call.request.path())
        if (hash == null) {
            call.respondError(HttpStatusCode.BadRequest, "Invalid SHA-256 hash")
            return
        }
        val event = call.requireAuth(BlossomVerb.DELETE, hash = hash, requireAllowlist = false) ?: return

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

    /**
     * BUD-09 report: stores a NIP-56 (kind 1984) report about one or more blobs.
     *
     * Anyone may report, so storage is bounded: the body is capped, only blobs
     * stored here are recorded, a reporter keeps one report per blob (the newest),
     * and each blob keeps at most [MAX_REPORTS_PER_BLOB] reports.
     */
    private suspend fun handleReport(call: ApplicationCall) {
        val declaredLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
        if (declaredLength != null && declaredLength > MAX_REPORT_BYTES) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Report is larger than $MAX_REPORT_BYTES bytes")
            return
        }
        // Chunked bodies have no Content-Length, so the read itself is bounded too.
        val body = try {
            withContext(Dispatchers.IO) { readBodyText(call, MAX_REPORT_BYTES) }
        } catch (e: SizeLimitExceededException) {
            call.respondError(HttpStatusCode.PayloadTooLarge, "Report is larger than $MAX_REPORT_BYTES bytes")
            return
        }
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

        val xTags = event.tags.filter { it.size > 1 && it[0] == "x" }
        if (xTags.isEmpty()) {
            call.respondError(HttpStatusCode.BadRequest, "Report has no x tag")
            return
        }
        val reported = xTags
            .filter { HEX_HASH.matches(it[1]) && uploadStore.exists(it[1]) }
            .distinctBy { it[1] }
        if (reported.isEmpty()) {
            call.respondError(HttpStatusCode.NotFound, "None of the reported blobs are stored on this server")
            return
        }

        var recorded = 0
        for (tag in reported) {
            val hash = tag[1]
            // Replacing the reporter's previous report keeps one row per reporter
            // and blob; only a new reporter counts against the per-blob cap.
            dao.deleteReportsBy(hash, event.pubKey)
            if (dao.reportCount(hash) >= MAX_REPORTS_PER_BLOB) continue
            dao.insertReport(
                ReportEntity(
                    id = event.id,
                    sha256 = hash,
                    reporterPubkey = event.pubKey,
                    reportType = tag.getOrNull(2) ?: "other",
                    content = event.content,
                    createdAt = event.createdAt,
                    eventJson = body,
                ),
            )
            recorded++
        }
        MorganiteLog.w(TAG, "Received report from ${event.pubKey} about ${reported.size} blob(s), recorded $recorded")
        call.respondText("", status = HttpStatusCode.OK)
    }

    // Reads the whole body, stopping with SizeLimitExceededException once it
    // passes [maxBytes]. Blocking: run on Dispatchers.IO.
    private suspend fun readBodyBytes(call: ApplicationCall, maxBytes: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        call.receiveChannel().toInputStream().use { input ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (out.size() + read > maxBytes) throw SizeLimitExceededException(maxBytes)
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    // Lenient UTF-8 (JSON bodies); POST /<sha256> decodes strictly instead.
    private suspend fun readBodyText(call: ApplicationCall, maxBytes: Long): String =
        readBodyBytes(call, maxBytes).toString(Charsets.UTF_8)

    /** Result of storing a blob: [created] is false when the blob was already here (BUD-02 200 vs 201). */
    private class StoreOutcome(val created: Boolean, val entity: UploadEntity)

    /** Moves a hashed temp file into the upload store and records [pubkey] as an owner. */
    private suspend fun store(tempFile: File, hash: String, size: Long, type: String, pubkey: String): StoreOutcome {
        val created = uploadStore.put(tempFile, hash)
        // An existing blob keeps the type recorded when it was first stored, so
        // every owner gets the same descriptor.
        val recordedType = if (created) type else dao.get(hash)?.type ?: type
        val outcome = recordOwner(hash, pubkey, size, recordedType, created)
        MorganiteLog.d(TAG, "Stored $hash ($size bytes, ${outcome.entity.type}) for $pubkey, created: $created")
        return outcome
    }

    /**
     * Records [pubkey] as an owner of a stored blob. An owner that already had it
     * keeps its row (and `uploaded` time), so a re-upload returns the existing
     * descriptor.
     */
    private suspend fun recordOwner(hash: String, pubkey: String, size: Long, type: String, created: Boolean): StoreOutcome {
        val existing = dao.getOwned(hash, pubkey)
        val entity = existing ?: UploadEntity(
            sha256 = hash,
            pubkey = pubkey,
            size = size,
            type = type,
            uploaded = System.currentTimeMillis() / 1000,
        ).also { dao.insertUploadIfAbsent(it) }
        return StoreOutcome(created, entity)
    }

    /** Type recorded for a stored blob, or detected when there is no record. */
    private suspend fun existingType(hash: String, file: File): String = dao.get(hash)?.type ?: detectMimeType(file)

    /** BUD-02/04/13: 201 Created with the descriptor for a new blob, 200 OK for an existing one. */
    private suspend fun respondStored(call: ApplicationCall, outcome: StoreOutcome) {
        val entity = outcome.entity
        val descriptor = describe(entity.sha256, entity.size, entity.type, entity.uploaded, call.request.header(HttpHeaders.Host))
        val status = if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK
        call.respondText(descriptor.toJson(), ContentType.Application.Json, status)
    }

    /**
     * Request content type when the client sent a real one, Tika's guess otherwise.
     * The raw header is read on purpose: Ktor's `contentType()` reports a missing
     * header as the wildcard type, which used to end up in descriptors.
     */
    private fun resolveMimeType(call: ApplicationCall, file: File): String =
        declaredMimeType(call.request.header(HttpHeaders.ContentType)) ?: detectMimeType(file)

    // runCatching also catches Errors: Tika's XML detection hits a missing
    // javax.xml.stream class on Android (NoClassDefFoundError).
    private fun detectMimeType(file: File): String =
        runCatching { tika.detect(file) }.getOrDefault(ContentType.Application.OctetStream.toString())

    /** Content-Type to serve a local blob with: the type recorded at upload time, if any. */
    private suspend fun servedMimeType(hash: String, file: File): String {
        val recorded = if (uploadStore.get(hash) != null) dao.get(hash)?.type else null
        return declaredMimeType(recorded) ?: detectMimeType(file)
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

    /** URL of a stored upload for the file browser, using this device's LAN address. */
    fun urlFor(hash: String, type: String): String =
        blobUrl(hash, type, localIpv4Address()?.let { "$it:$BLOSSOM_SERVER_PORT" })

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

    // BUD-02: the url MUST carry a file extension; `.bin` when the type has none
    // (the BUD-10 default for unknown types).
    private fun extensionFor(type: String): String = runCatching {
        MimeTypes.getDefaultMimeTypes().forName(type).extension
    }.getOrNull().orEmpty().ifEmpty { ".bin" }

    // Reads the request body once, hashing and writing it to [tempFile] in the
    // same pass over the data. Runs on Dispatchers.IO: both the channel read and
    // the file write block.
    // Stops with SizeLimitExceededException once the body passes [maxBytes].
    private suspend fun readBodyAndHash(call: ApplicationCall, tempFile: File, maxBytes: Long): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        call.receiveChannel().toInputStream().use { input ->
            tempFile.outputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (size + read > maxBytes) throw SizeLimitExceededException(maxBytes)
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    size += read
                }
            }
        }
        return digest.digest().toHex() to size
    }

    companion object {
        /** NIP-56 report event kind (BUD-09). */
        private const val REPORT_KIND = 1984

        /** A report is one signed event; real ones are a few hundred bytes. */
        private const val MAX_REPORT_BYTES = 64L * 1024L

        /** Reports kept per blob, so random keys cannot grow the database forever. */
        private const val MAX_REPORTS_PER_BLOB = 100

        // Methods each endpoint supports, advertised on OPTIONS (BUD-01).
        private const val METHODS_ROOT = "GET, HEAD, OPTIONS"
        private const val METHODS_UPLOAD = "HEAD, PUT, OPTIONS"
        private const val METHODS_PUT_ONLY = "PUT, OPTIONS"
        private const val METHODS_LIST = "GET, OPTIONS"
        // BUD-13 adds PUT (upload) and POST (mirror) to the blob path.
        private const val METHODS_BLOB = "GET, HEAD, PUT, POST, DELETE, OPTIONS"

        /** Body cap for `POST /<sha256>` source lists and `PUT /mirror` JSON. */
        private const val MAX_SOURCE_LIST_BYTES = 64L * 1024L

        private const val LANDING_PAGE =
            "Morganite Blossom server\n\n" +
                "Uploads are accepted only from public keys the operator allowlisted.\n" +
                "Reports (PUT /report, BUD-09) are stored for the operator to review; " +
                "only reports about blobs stored on this server are kept.\n"

        private val UNSUPPORTED_CANDIDATES = listOf(
            HttpMethod.Get,
            HttpMethod.Head,
            HttpMethod.Put,
            HttpMethod.Post,
            HttpMethod.Delete,
            HttpMethod.Patch,
        )
    }
}
