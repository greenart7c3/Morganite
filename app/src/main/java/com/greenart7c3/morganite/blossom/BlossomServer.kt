package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.BLOSSOM_PORT_IN_USE_NOTIFICATION_ID
import com.greenart7c3.morganite.CustomHttpServer
import com.greenart7c3.morganite.applyCorsHeaders
import com.greenart7c3.morganite.canBindPort
import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.respondOptions
import com.greenart7c3.morganite.service.PortInUseNotifier
import com.vitorpamplona.quartz.nip01Core.core.Event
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
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.Routing
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import java.io.File
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow

const val BLOSSOM_SERVER_PORT = 24243

private const val TAG = "BlossomServer"
private const val HEADER_SHA256 = "X-SHA-256"
private const val HEADER_CONTENT_LENGTH = "X-Content-Length"
private const val HEADER_CONTENT_TYPE = "X-Content-Type"

private val HEX_HASH = Regex("^[0-9a-f]{64}$")

class BlossomServer(
    private val uploadStore: UploadStore,
    private val httpServer: CustomHttpServer,
    database: BlossomDatabase,
    private val settingsStore: SettingsStore,
    private val portInUseNotifier: PortInUseNotifier,
) {
    val isRunning = MutableStateFlow(value = false)
    val portInUse = MutableStateFlow(value = false)

    private lateinit var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>

    private val dao = database.uploadDao()
    private val storage = BlossomStorage(uploadStore, dao, settingsStore)
    private val mirrorHandlers = BlossomMirrorHandlers(uploadStore, httpServer, storage)
    private val reportHandler = BlossomReportHandler(uploadStore, database.reportDao())

    suspend fun start() {
        if (isRunning.value) return
        if (!canBindPort(BLOSSOM_SERVER_PORT)) {
            portInUse.value = true
            MorganiteLog.e(TAG, "Port $BLOSSOM_SERVER_PORT is already in use by another app")
            portInUseNotifier.notify(BLOSSOM_SERVER_PORT, BLOSSOM_PORT_IN_USE_NOTIFICATION_ID)
            return
        }
        portInUse.value = false
        portInUseNotifier.cancel(BLOSSOM_PORT_IN_USE_NOTIFICATION_ID)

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
        portInUseNotifier.cancel(BLOSSOM_PORT_IN_USE_NOTIFICATION_ID)
    }

    fun urlFor(hash: String, type: String): String = storage.urlFor(hash, type)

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
    private fun startKtorServer(): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> = embeddedServer(
        CIO,
        port = BLOSSOM_SERVER_PORT,
        host = "0.0.0.0",
    ) {
        install(PartialContent)
        install(CachingHeaders)

        intercept(ApplicationCallPipeline.Plugins) {
            context.response.headers.appendIfAbsent("Access-Control-Allow-Origin", "*")
            context.response.headers.appendIfAbsent("Access-Control-Expose-Headers", "Allow, X-Reason, *")
        }

        routing {
            registerOptionsAndMethodNotAllowedRoutes()
            registerRootRoutes()
            registerBlossomWriteRoutes()
            registerBlobReadRoutes()
        }
    }

    private fun Routing.registerOptionsAndMethodNotAllowedRoutes() {
        options("/upload") { call.respondOptions(METHODS_UPLOAD) }
        options("/media") { call.respondOptions(METHODS_UPLOAD) }
        options("/mirror") { call.respondOptions(METHODS_PUT_ONLY) }
        options("/report") { call.respondOptions(METHODS_PUT_ONLY) }
        options("/list/{pubkey}") { call.respondOptions(METHODS_LIST) }
        options("/{path...}") { call.respondOptions(METHODS_BLOB) }

        methodNotAllowedRoutes("/", METHODS_ROOT)
        methodNotAllowedRoutes("/upload", METHODS_UPLOAD)
        methodNotAllowedRoutes("/media", METHODS_UPLOAD)
        methodNotAllowedRoutes("/mirror", METHODS_PUT_ONLY)
        methodNotAllowedRoutes("/report", METHODS_PUT_ONLY)
        methodNotAllowedRoutes("/list/{pubkey}", METHODS_LIST)
        methodNotAllowedRoutes("/{path...}", METHODS_BLOB)
    }

    private fun Routing.registerRootRoutes() {
        route("/") {
            options { call.respondOptions(METHODS_ROOT) }
            head { call.respondText("") }
            get { call.respondText(LANDING_PAGE) }
        }
    }

    private fun Routing.registerBlossomWriteRoutes() {
        put("/upload") { handleUpload(call, BlossomVerb.UPLOAD) }
        head("/upload") { handleUploadCheck(call, BlossomVerb.UPLOAD) }
        put("/media") { handleUpload(call, BlossomVerb.MEDIA) }
        head("/media") { handleUploadCheck(call, BlossomVerb.MEDIA) }
        put("/mirror") { mirrorHandlers.handleMirror(call, ::requireAuth) }
        put("/report") { reportHandler.handleReport(call) }
        get("/list/{pubkey}") { handleList(call) }
        delete("/{path...}") { handleDelete(call) }
        put("/{path...}") { handlePutBlob(call) }
        post("/{path...}") { mirrorHandlers.handlePostBlob(call, ::requireAuth) }
    }

    private fun Routing.registerBlobReadRoutes() {
        get("/{path...}") {
            if (blobHashFromPath(call.request.path()) == null) {
                return@get call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
            }
            httpServer.serveBlob(call, ::localLookup, storage::servedMimeType)
        }

        head("/{path...}") {
            if (blobHashFromPath(call.request.path()) == null) {
                return@head call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
            }
            call.response.headers.appendIfAbsent(HttpHeaders.AcceptRanges, "bytes")
            httpServer.headBlob(call, ::localLookup, storage::servedMimeType)
        }
    }

    private fun Route.methodNotAllowedRoutes(path: String, allowed: String) {
        val supported = allowed.split(",").map { it.trim() }.toSet()
        for (method in UNSUPPORTED_CANDIDATES) {
            if (method.value in supported) continue
            route(path, method) {
                handle {
                    call.response.headers.appendIfAbsent(HttpHeaders.Allow, allowed)
                    call.applyCorsHeaders(allowed)
                    call.respondBlossomError(HttpStatusCode.MethodNotAllowed, "${method.value} is not supported on this endpoint")
                }
            }
        }
    }

    private fun localLookup(hash: String): File? = uploadStore.get(hash) ?: httpServer.fileStore.getFileByHash(hash)

    private suspend fun requireAuth(
        call: ApplicationCall,
        verb: String,
        hash: String?,
        requireAllowlist: Boolean,
    ): Event? {
        val event = parseAuthorizationHeader(call.request.header(HttpHeaders.Authorization))
        if (event == null) {
            call.respondBlossomError(HttpStatusCode.Unauthorized, "Missing or invalid authorization event")
            return null
        }

        val outcome = checkBlossomAuth(
            event = event.toBlossomAuthData(),
            verb = verb,
            hash = hash,
            host = call.request.header(HttpHeaders.Host),
            allowedPubkeys = settingsStore.settings.value.allowedPubkeys,
            requireAllowlist = requireAllowlist,
            nowSeconds = System.currentTimeMillis() / 1000,
            publicBaseUrl = settingsStore.settings.value.publicBaseUrl,
        )
        if (outcome is BlossomAuthOutcome.Denied) {
            call.respondBlossomError(HttpStatusCode.fromValue(outcome.status), outcome.reason)
            return null
        }
        return event
    }

    private suspend fun handleUpload(call: ApplicationCall, verb: String) {
        val declaredHash = call.request.header(HEADER_SHA256)?.lowercase()
        if (declaredHash != null && !HEX_HASH.matches(declaredHash)) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid $HEADER_SHA256 header")
            return
        }
        val isMedia = verb == BlossomVerb.MEDIA
        val event = requireAuth(call, verb, hash = if (isMedia) declaredHash else null, requireAllowlist = true) ?: return

        val received = storage.receiveBlob(call, declaredHash, "Content does not match $HEADER_SHA256") ?: return
        if (received.hash !in event.blossomHashes()) {
            received.file.delete()
            call.respondBlossomError(HttpStatusCode.Unauthorized, "Authorization event does not cover this blob")
            return
        }

        val type = storage.resolveMimeType(call, received.file)
        storage.respondStored(call, storage.store(received.file, received.hash, received.size, type, event.pubKey))
    }

    private suspend fun handlePutBlob(call: ApplicationCall) {
        val hash = blobHashFromPath(call.request.path())
        if (hash == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid SHA-256 path")
            return
        }
        if (call.request.queryParameters.contains("url")) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "PUT /<sha256> does not take a url parameter, use POST to mirror")
            return
        }
        val event = requireAuth(call, BlossomVerb.UPLOAD, hash = hash, requireAllowlist = true) ?: return
        val received = storage.receiveBlob(call, hash, "Content does not match the sha256 in the path") ?: return

        val type = storage.resolveMimeType(call, received.file)
        storage.respondStored(call, storage.store(received.file, received.hash, received.size, type, event.pubKey))
    }

    private suspend fun handleUploadCheck(call: ApplicationCall, verb: String) {
        val hash = call.request.header(HEADER_SHA256)?.lowercase()
        if (hash == null || !HEX_HASH.matches(hash)) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Missing or invalid $HEADER_SHA256 header")
            return
        }
        val length = parseUploadCheckLength(call) ?: return
        val contentType = call.request.header(HEADER_CONTENT_TYPE)
        if (contentType != null && runCatching { ContentType.parse(contentType) }.isFailure) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid $HEADER_CONTENT_TYPE header")
            return
        }
        requireAuth(call, verb, hash = hash, requireAllowlist = true) ?: return
        if (!uploadStore.hasSpaceFor(length)) {
            call.respondBlossomError(HttpStatusCode.PayloadTooLarge, "Not enough free space on this server")
            return
        }
        call.respondText("", status = HttpStatusCode.OK)
    }

    private suspend fun parseUploadCheckLength(call: ApplicationCall): Long? {
        val lengthHeader = call.request.header(HEADER_CONTENT_LENGTH)
        if (lengthHeader == null) {
            call.respondBlossomError(HttpStatusCode.LengthRequired, "Missing $HEADER_CONTENT_LENGTH header")
            return null
        }
        val length = lengthHeader.trim().toLongOrNull()
        if (length == null || length < 0) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid $HEADER_CONTENT_LENGTH header")
            return null
        }
        return length
    }

    private suspend fun handleList(call: ApplicationCall) {
        val pubkey = call.parameters["pubkey"]?.lowercase()
        if (pubkey == null || !HEX_HASH.matches(pubkey)) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid pubkey")
            return
        }
        val params = call.request.queryParameters
        val query = parseListQuery(params["cursor"], params["limit"], params["since"], params["until"])
        if (query == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Malformed cursor, limit, since or until parameter")
            return
        }
        val event = requireAuth(call, BlossomVerb.LIST, hash = null, requireAllowlist = false) ?: return
        if (event.pubKey != pubkey) {
            call.respondBlossomError(HttpStatusCode.Unauthorized, "Authorization event is for another pubkey")
            return
        }

        val page = queryUploadPage(call, pubkey, query) ?: return
        val host = call.request.header(HttpHeaders.Host)
        val json = page.joinToString(",", "[", "]") { entity ->
            storage.describe(entity.sha256, entity.size, entity.type, entity.uploaded, host).toJson()
        }
        call.respondText(json, ContentType.Application.Json)
    }

    private suspend fun queryUploadPage(
        call: ApplicationCall,
        pubkey: String,
        query: ListQuery,
    ): List<UploadEntity>? {
        val limit = query.limit ?: -1
        val cursor = query.cursor ?: return dao.listByPubkey(pubkey, query.since, query.until, limit)
        val cursorRow = dao.getOwned(cursor, pubkey)
        if (cursorRow == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Unknown cursor")
            return null
        }
        return dao.listByPubkeyAfter(pubkey, query.since, query.until, cursorRow.uploaded, cursorRow.sha256, limit)
    }

    private suspend fun handleDelete(call: ApplicationCall) {
        val hash = blobHashFromPath(call.request.path())
        if (hash == null) {
            call.respondBlossomError(HttpStatusCode.BadRequest, "Invalid SHA-256 hash")
            return
        }
        val event = requireAuth(call, BlossomVerb.DELETE, hash = hash, requireAllowlist = false) ?: return

        val owners = dao.owners(hash)
        if (event.pubKey !in owners) {
            call.respondBlossomError(HttpStatusCode.NotFound, "Blob not found")
            return
        }

        dao.deleteOwner(hash, event.pubKey)
        if (dao.owners(hash).isEmpty()) {
            uploadStore.delete(hash)
        }
        MorganiteLog.d(TAG, "Deleted $hash for ${event.pubKey}")
        call.respondText("", status = HttpStatusCode.OK)
    }

    companion object {
        private const val METHODS_ROOT = "GET, HEAD, OPTIONS"
        private const val METHODS_UPLOAD = "HEAD, PUT, OPTIONS"
        private const val METHODS_PUT_ONLY = "PUT, OPTIONS"
        private const val METHODS_LIST = "GET, OPTIONS"
        private const val METHODS_BLOB = "GET, HEAD, PUT, POST, DELETE, OPTIONS"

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
