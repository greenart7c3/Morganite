package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.MorganiteLog
import com.greenart7c3.morganite.service.FileStore
import com.greenart7c3.morganite.service.PortInUseNotifier
import com.greenart7c3.morganite.tor.TorManager
import com.vitorpamplona.quartz.nip01Core.relay.client.NostrClient
import com.vitorpamplona.quartz.nip01Core.relay.client.accessories.downloadFirstEvent
import com.vitorpamplona.quartz.nip01Core.relay.filters.Filter
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.sockets.okhttp.BasicOkHttpWebSocket
import com.vitorpamplona.quartz.nip65RelayList.AdvertisedRelayListEvent
import com.vitorpamplona.quartz.nipB7Blossom.BlossomServersEvent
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
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Port the local HTTP server listens on. Public so the UI can show it in the
// "port already in use" dialog.
const val SERVER_PORT = 24242

// Hop-by-hop and framing headers from the upstream response must not be relayed to
// the local client: Ktor throws UnsafeHeaderException when Transfer-Encoding is
// appended (the engine owns chunked framing), a relayed Content-Length conflicts
// with the Transfer-Encoding Ktor adds for respondOutputStream, and the rest are
// per-hop headers (RFC 9110 §7.6.1) that only apply to the upstream connection.
private val NON_RELAYED_UPSTREAM_HEADERS = setOf(
    HttpHeaders.ContentLength,
    HttpHeaders.TransferEncoding,
    HttpHeaders.Connection,
    "Keep-Alive", // no HttpHeaders constant exists in Ktor 3.4.0
    HttpHeaders.ProxyAuthenticate,
    HttpHeaders.ProxyAuthorization,
    HttpHeaders.TE,
    HttpHeaders.Trailer,
    HttpHeaders.Upgrade,
).map { it.lowercase() }.toSet()

// Tor needs far more patience than OkHttp's 10s defaults. For an .onion URL the
// SOCKS CONNECT only completes after Tor has built a circuit and finished the
// rendezvous handshake with the hidden service (typically 6 hops total, easily
// 10-30s, longer on cold mobile connections), so a short connect timeout fails
// before Tor even finishes. The call timeout only bounds runaway stalls — a
// healthy download should never reach it.
private const val TOR_CONNECT_TIMEOUT_MS = 60_000L
private const val TOR_READ_TIMEOUT_MS = 60_000L
private const val TOR_CALL_TIMEOUT_MS = 5 * 60_000L

// While the built-in Tor has no SOCKS listener, Tor-routed clients point here
// instead: a privileged port no app can bind, so dials are refused at once
// rather than leaking to the clearnet or to whatever another app listens on.
private const val FAIL_CLOSED_SOCKS_PORT = 1

// A timed-out fetch is retried once per server before giving up on it and moving
// to the next server. Only timeouts that happen before anything was sent to the
// local client are retried (see RetryableTimeoutException).
private const val MAX_FETCH_ATTEMPTS = 2
private const val RETRY_DELAY_MS = 1_000L

/** A blob downloaded by [CustomHttpServer.downloadToTemp], with the origin's Content-Type header. */
internal data class DownloadedBlob(val file: File, val sha256: String, val contentType: String?)

/** A fetch timed out before anything was sent to the local client, so the attempt can be retried. */
private class RetryableTimeoutException(cause: Throwable) : Exception(cause)

class CustomHttpServer(
    val fileStore: FileStore,
    val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    private val portInUseNotifier: PortInUseNotifier,
) {
    val isRunning = MutableStateFlow(value = false)
    val portInUse = MutableStateFlow(value = false)
    lateinit var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>
    @Volatile private var rootClient = OkHttpClient.Builder().build()
    @Volatile private var torClient = OkHttpClient.Builder().build()
    val socketBuilder = BasicOkHttpWebSocket.Builder { _ -> if (settingsStore.settings.value.useTor) torClient else rootClient }
    val nostrClient = NostrClient(socketBuilder)

    private val fallbackRelays = listOf(
        NormalizedRelayUrl("wss://nostr.land"),
        NormalizedRelayUrl("wss://nos.lol"),
        NormalizedRelayUrl("wss://relay.damus.io"),
    )

    // Number of author-server lookups currently in flight. downloadFirstEvent only
    // closes the subscription, not the relay socket, and NostrClient's RelayPool
    // keeps that socket alive with an auto-reconnect loop. We therefore disconnect
    // once the last lookup finishes so no WebSocket lingers (and reconnects) in the
    // background — the main source of battery drain while the app is idle.
    private val activeAuthorLookups = AtomicInteger(0)

    // Tor is started at app startup when the setting is enabled (so the first
    // tor-routed request doesn't pay the cold-bootstrap latency) and restarted on
    // demand by ensureTorReady() if it is ever found off. It is never stopped
    // automatically: it keeps running (and keeps its circuits warm) until the
    // user disables the setting or stops the server. The battery trade-off of
    // always-on Tor is accepted in exchange for instantly-available fetches —
    // every cold Tor start would otherwise re-add the circuit-build/rendezvous
    // latency that used to cause fetch timeouts.
    private val torStartMutex = Mutex()
    private val torBootstrapTimeoutMs = 60 * 1000L

    // Settings and SOCKS port the current clients were built for; null before the first build.
    private var clientsBuiltFor: Pair<Pair<Boolean, Boolean>, Int>? = null

    init {
        updateClients()

        // The built-in Tor binds a fresh SOCKS port on every start: rebuild the
        // clients whenever it changes (including back to 0 when Tor stops).
        scope.launch {
            TorManager.socksPort.collect { updateClients() }
        }

        scope.launch {
            // The settings StateFlow emits its current value on collect, so the
            // first iteration here (previousTor == null) is effectively "app
            // startup": if Tor was left enabled, it is brought up immediately.
            // Later emissions only act on actual transitions of the Tor settings —
            // toggling an unrelated setting must not resurrect Tor after a stop.
            var previousTor: Pair<Boolean, Boolean>? = null
            settingsStore.settings.collect {
                val tor = it.needsTor to it.exposesOnion
                if (tor != previousTor) {
                    if (it.needsTor) {
                        MorganiteLog.d(Morganite.TAG, "Tor needed (onion service: ${it.exposesOnion}), starting built-in Tor")
                        TorManager.start(it.exposesOnion)
                    } else if (TorManager.state.value != TorManager.State.Off) {
                        // Tor is never stopped automatically; disabling the settings is
                        // an explicit user action and the only thing that tears it down.
                        MorganiteLog.d(Morganite.TAG, "Tor disabled in settings, stopping built-in Tor")
                        TorManager.stop()
                    }
                }
                previousTor = tor
                updateClients()
            }
        }
    }

    @Synchronized
    private fun updateClients() {
        val settings = settingsStore.settings.value
        val socksPort = TorManager.socksPort.value
        val config = (settings.useTor to settings.useTorForAllUrls) to socksPort
        if (config == clientsBuiltFor) return
        clientsBuiltFor = config
        MorganiteLog.d(Morganite.TAG, "Updating clients. useTor: ${settings.useTor}, socksPort: $socksPort")

        // Capture the clients we are about to replace so their idle connection
        // pools and dispatcher threads can be released afterwards. Without this,
        // every settings/Tor-status change leaks an OkHttpClient whose idle
        // sockets keep the radio warm until OkHttp's ~5 min eviction.
        val oldRootClient = rootClient
        val oldTorClient = torClient

        // Fail closed until the built-in Tor reports its SOCKS port. The listener
        // requires the per-start credentials TorSocksAuthenticator hands to the
        // java.net SOCKS client OkHttp dials through.
        val port = if (socksPort > 0) socksPort else FAIL_CLOSED_SOCKS_PORT
        val torProxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))

        if (settings.useTor) {
            // Always configure torClient with proxy if useTor is enabled
            // This ensures no leaks for .onion even during bootstrap
            torClient = OkHttpClient.Builder()
                .proxy(torProxy)
                .connectTimeout(TOR_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(TOR_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(TOR_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()

            rootClient = if (settings.useTorForAllUrls) {
                MorganiteLog.d(Morganite.TAG, "Routing all traffic through Tor proxy")
                torClient
            } else {
                OkHttpClient.Builder().build()
            }
        } else {
            rootClient = OkHttpClient.Builder().build()
            torClient = rootClient
        }

        // Release each distinct replaced client that is not reused as a new one.
        // evictAll() closes idle sockets (network I/O) and updateClients() may run
        // on the main thread, so do the release
        // on a background dispatcher to avoid NetworkOnMainThreadException. evictAll()
        // only closes idle connections and shutdown() is graceful, so any in-flight
        // request on an old client is left to finish on its own.
        val clientsToRelease = setOf(oldRootClient, oldTorClient)
            .filter { it !== rootClient && it !== torClient }
        if (clientsToRelease.isNotEmpty()) {
            scope.launch {
                for (old in clientsToRelease) {
                    old.connectionPool.evictAll()
                    old.dispatcher.executorService.shutdown()
                }
            }
        }
    }

    suspend fun start() {
        // Another app (or a leftover socket from a previous run) may already hold
        // the port: the CIO engine binds from an internal coroutine, so a
        // BindException there escapes as an unhandled coroutine exception and
        // kills the process instead of reaching this method's caller. Probing the
        // port up front lets us fail with a readable message instead.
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
        // Tor is started eagerly by the settings collector in init (initial
        // emission of the settings flow) and restarted on demand by ensureTorReady.
        // stop() tears it down, so a restart from the UI brings it back here: the
        // onion service has no request that would restart it on demand.
        val settings = settingsStore.settings.value
        if (settings.needsTor) TorManager.start(settings.exposesOnion)
        updateClients()
        // Always build a fresh engine: a CIO engine that was stopped does not bind
        // its port again when it is restarted, it only reports ApplicationStarted.
        server = startKtorHttpServer()
        startMonitoring()
        server.startSuspend()
    }

    fun dismissPortInUseError() {
        portInUse.value = false
        portInUseNotifier.cancel(CACHE_PORT_IN_USE_NOTIFICATION_ID)
    }

    /**
     * Ensures Tor is running and bootstrapped before a tor-routed request proceeds.
     * Starts the built-in Tor if it is off and suspends until it is Running (or the
     * bootstrap timeout elapses, in which case the request goes ahead and is allowed
     * to fail). Safe to call concurrently — the mutex makes only the first caller
     * start Tor while the rest wait for the same bootstrap.
     */
    private suspend fun ensureTorReady() {
        if (TorManager.state.value !is TorManager.State.Running) {
            torStartMutex.withLock {
                if (TorManager.state.value is TorManager.State.Running) return@withLock
                // start() is a no-op while Tor is already starting; it retries after an error.
                TorManager.start(settingsStore.settings.value.exposesOnion)
                // Stop waiting on an error too: the request then fails fast instead
                // of sitting out the whole timeout.
                val outcome = withTimeoutOrNull(torBootstrapTimeoutMs) {
                    TorManager.state.first { it is TorManager.State.Running || it is TorManager.State.Error }
                }
                if (outcome is TorManager.State.Error) {
                    MorganiteLog.w(Morganite.TAG, "Built-in Tor failed to start: ${outcome.message}")
                } else if (outcome == null) {
                    MorganiteLog.w(Morganite.TAG, "Tor did not become ready within ${torBootstrapTimeoutMs}ms")
                }
            }
        }
        // The socksPort collector rebuilds the clients asynchronously; make sure
        // the caller picks a client built for the current SOCKS port.
        updateClients()
    }

    suspend fun stop() {
        MorganiteLog.d(Morganite.TAG, "Stopping CustomHttpServer")
        server.stopSuspend()
        nostrClient.disconnect()
        // User pressed "Stop" — explicit action, so Tor is torn down here too.
        if (TorManager.state.value != TorManager.State.Off) {
            TorManager.stop()
        }
    }

    fun buildUrl(server: String, hash: String, extension: String): String {
        // Onion services rarely serve TLS (Tor itself encrypts and authenticates
        // the connection), so scheme-less .onion servers must default to http://.
        val scheme = when {
            server.startsWith("http://") || server.startsWith("https://") -> ""
            server.contains(".onion") -> "http://"
            else -> "https://"
        }
        return "$scheme$server/$hash$extension"
    }

    suspend fun fetchInboxRelays(pubkey: String): List<NormalizedRelayUrl> {
        MorganiteLog.d(Morganite.TAG, "Fetching inbox relays for $pubkey")
        val event = nostrClient.downloadFirstEvent(
            filters = fallbackRelays.associateWith {
                listOf(
                    Filter(
                        kinds = listOf(AdvertisedRelayListEvent.KIND),
                        authors = listOf(pubkey),
                        limit = 1,
                    ),
                )
            },
        )

        val relays = (event as? AdvertisedRelayListEvent)?.readRelaysNorm() ?: emptyList()
        MorganiteLog.d(Morganite.TAG, "Found ${relays.size} inbox relays for $pubkey")
        return relays
    }

    suspend fun fetchAuthorServers(pubkey: String): List<String> {
        MorganiteLog.d(Morganite.TAG, "Fetching author servers for $pubkey")
        // The relay websocket is routed through Tor when the setting is on, so make
        // sure Tor is up first.
        val needsTor = settingsStore.settings.value.useTor
        activeAuthorLookups.incrementAndGet()
        try {
            if (needsTor) ensureTorReady()
            val inboxRelays = fetchInboxRelays(pubkey)
            val queryRelays = (inboxRelays + fallbackRelays).distinct()

            val event = nostrClient.downloadFirstEvent(
                filters = queryRelays.associateWith {
                    listOf(
                        Filter(
                            kinds = listOf(BlossomServersEvent.KIND),
                            authors = listOf(pubkey),
                            limit = 1,
                        ),
                    )
                },
            )

            val servers = (event as? BlossomServersEvent)?.servers() ?: emptyList()
            MorganiteLog.d(Morganite.TAG, "Found ${servers.size} servers for $pubkey")
            return servers
        } finally {
            // Close the relay socket once no lookup is still using it, so it does
            // not stay connected (and keep reconnecting) in the background.
            if (activeAuthorLookups.decrementAndGet() == 0) {
                MorganiteLog.d(Morganite.TAG, "No author lookups in flight, disconnecting nostr client")
                nostrClient.disconnect()
            }
        }
    }

    internal suspend fun tryFetchAndSave(
        server: String,
        hash: String,
        extension: String,
    ): Boolean {
        val url = buildUrl(server, hash, extension)
        val useTor = url.contains(".onion") || settingsStore.settings.value.useTorForAllUrls
        MorganiteLog.d(Morganite.TAG, "Attempting to fetch and save from $url (Use Tor: $useTor)")

        val needsTor = settingsStore.settings.value.useTor && useTor
        return fetchWithRetry(url, needsTor, useTor) { client ->
            fetchAndSave(client, url, hash)
        }
    }

    /**
     * The client for fetching a blob from a server a client named: `xs` hints,
     * `as` authors' server lists (kind 10063 events anyone can publish), and the
     * Blossom mirror endpoints. Direct connections to this device or the local
     * network are refused ([PrivateAddressGuard]), on every redirect hop.
     * Without this, anyone who can reach either port could have the device fetch
     * its own LAN or localhost and relay the answer back: proxied bytes are
     * streamed before the hash is checked, with permissive CORS headers.
     *
     * Relay websockets keep the unguarded clients.
     */
    private fun blobFetchClient(useTor: Boolean): OkHttpClient {
        val client = if (useTor) torClient else rootClient
        // newBuilder() shares the connection pool and dispatcher, so this is cheap.
        return client.newBuilder().addNetworkInterceptor(PrivateAddressGuard).build()
    }

    /**
     * Runs a fetch, retrying it when it fails with a timeout before anything was
     * sent to the local client. A timeout on a Tor-routed request usually means
     * the circuit/rendezvous to the onion service was not established in time,
     * and a second attempt frequently succeeds once Tor has a warm circuit, so
     * each server gets up to [MAX_FETCH_ATTEMPTS] attempts before the caller
     * moves on to the next server. Non-timeout failures are not retried.
     */
    private suspend fun fetchWithRetry(
        url: String,
        needsTor: Boolean,
        useTor: Boolean,
        fetch: suspend (OkHttpClient) -> Boolean,
    ): Boolean {
        var attempt = 1
        while (true) {
            // Re-check Tor readiness and re-pick the client on every attempt: if
            // the first try raced Tor's bootstrap, the retry gets a client built
            // with the real SOCKS port instead of the default-port guess.
            if (needsTor) ensureTorReady()
            val client = blobFetchClient(useTor)
            try {
                return fetch(client)
            } catch (_: RetryableTimeoutException) {
                if (attempt >= MAX_FETCH_ATTEMPTS) {
                    MorganiteLog.w(Morganite.TAG, "Fetch from $url timed out $attempt times, giving up on this server")
                    return false
                }
                attempt++
                MorganiteLog.d(Morganite.TAG, "Fetch from $url timed out, retrying (attempt $attempt of $MAX_FETCH_ATTEMPTS)")
                delay(RETRY_DELAY_MS)
            }
        }
    }

    // Hashes currently being filled in the background, so a player opening several
    // ranged connections while probing (moov discovery + seek) doesn't start duplicate
    // full downloads of the same blob.
    private val backgroundCacheFills =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun startBackgroundCacheFill(client: OkHttpClient, url: String, hash: String) {
        if (!backgroundCacheFills.add(hash)) return
        MorganiteLog.d(Morganite.TAG, "Fetching $hash in the background to fill the cache")
        scope.launch {
            try {
                if (!fetchAndSave(client, url, hash)) {
                    MorganiteLog.d(Morganite.TAG, "Background cache fill failed for $hash")
                }
            } catch (e: Exception) {
                // Must not crash the app scope: fetchAndSave can throw
                // RetryableTimeoutException on Tor timeouts.
                // MorganiteLog.d has no throwable overload; w carries the stack trace.
                MorganiteLog.w(Morganite.TAG, "Background cache fill failed for $hash", e)
            } finally {
                backgroundCacheFills.remove(hash)
            }
        }
    }

    // Runs on Dispatchers.IO: OkHttp's execute() and the stream copy are blocking,
    // and parking a Ktor CIO event-loop thread on them stalls every other request
    // the server is handling for the duration of the download.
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

                val body = response.body

                val tempFile = File.createTempFile("download-", ".tmp")

                try {
                    // Hash while the bytes are already in hand instead of re-reading
                    // the finished file from flash for verification — one pass over
                    // the data instead of two.
                    val digest = MessageDigest.getInstance("SHA-256")
                    body.byteStream().use { inputStream ->
                        tempFile.outputStream().use { fileOut ->
                            val buffer = ByteArray(COPY_BUFFER_SIZE)
                            while (true) {
                                val bytesRead = inputStream.read(buffer)
                                if (bytesRead == -1) break
                                digest.update(buffer, 0, bytesRead)
                                fileOut.write(buffer, 0, bytesRead)
                            }
                        }
                    }

                    val actualHash = digest.digest().toHex()
                    if (actualHash != hash) {
                        MorganiteLog.w(Morganite.TAG, "Hash mismatch from $url: expected $hash but got $actualHash")
                        tempFile.delete()
                        return@withContext false
                    }

                    fileStore.moveFile(tempFile, hash)
                    MorganiteLog.d(Morganite.TAG, "Successfully saved $hash from $url")
                    true
                } catch (e: Exception) {
                    MorganiteLog.e(Morganite.TAG, "Error while saving from $url", e)
                    if (tempFile.exists()) tempFile.delete()
                    // Nothing was sent to the local client, so a timeout is worth a retry.
                    if (e.isTimeout()) throw RetryableTimeoutException(e)
                    false
                }
            }
        } catch (e: RetryableTimeoutException) {
            throw e // Already handled below the fold; let the retry wrapper see it.
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Network error fetching from $url", e)
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            false
        }
    }

    internal suspend fun tryFetchAndStream(
        server: String,
        hash: String,
        extension: String,
        call: ApplicationCall,
    ): Boolean {
        val url = buildUrl(server, hash, extension)
        val useTor = url.contains(".onion") || settingsStore.settings.value.useTorForAllUrls
        MorganiteLog.d(Morganite.TAG, "Attempting to fetch and stream from $url (Use Tor: $useTor)")

        val needsTor = settingsStore.settings.value.useTor && useTor
        return fetchWithRetry(url, needsTor, useTor) { client ->
            streamFromServer(client, url, hash, call)
        }
    }

    // Runs on Dispatchers.IO: OkHttp's execute() and the copy loop inside
    // respondOutputStream are blocking, and parking a Ktor CIO event-loop thread
    // on them stalls every other request the server is handling.
    private suspend fun streamFromServer(
        client: OkHttpClient,
        url: String,
        hash: String,
        call: ApplicationCall,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val requestBuilder = Request.Builder().url(url)
            // Relay the client's Range request to the upstream server so it can serve
            // just the requested slice (206) instead of the whole blob.
            call.request.header(HttpHeaders.Range)?.let { requestBuilder.header(HttpHeaders.Range, it) }
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    MorganiteLog.d(Morganite.TAG, "Fetch failed from $url: ${response.code}")
                    return@withContext false // Try next server
                }

                val body = response.body
                val contentType = response.header("Content-Type")?.let { ContentType.parse(it) }
                    ?: ContentType.Application.OctetStream

                response.headers.forEach { (name, value) ->
                    if (name.lowercase() in NON_RELAYED_UPSTREAM_HEADERS) return@forEach
                    call.response.headers.appendIfAbsent(name, value)
                }

                val ranged = response.code == 206 // HttpStatusCode.PartialContent

                if (ranged) {
                    // The body is only a slice, so it cannot be hash-verified or cached. Fill the
                    // cache with a separate full download that outlives this call: video players
                    // routinely close this connection right after the first range arrives.
                    startBackgroundCacheFill(client, url, hash)
                    call.respondOutputStream(contentType, HttpStatusCode.fromValue(response.code)) {
                        body.byteStream().use { inputStream ->
                            inputStream.copyTo(this, COPY_BUFFER_SIZE)
                        }
                    }
                    return@use true
                }

                val tempFile = File.createTempFile("download-", ".tmp")
                val digest = MessageDigest.getInstance("SHA-256")

                try {
                    // Ktor streaming; the digest is fed in the same pass so the
                    // blob never has to be re-read from flash to verify it.
                    call.respondOutputStream(contentType, HttpStatusCode.fromValue(response.code)) {
                        body.byteStream().use { inputStream ->
                            tempFile.outputStream().use { fileOut ->
                                val buffer = ByteArray(COPY_BUFFER_SIZE)
                                var bytesRead: Int
                                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                                    digest.update(buffer, 0, bytesRead)
                                    fileOut.write(buffer, 0, bytesRead)
                                    this.write(buffer, 0, bytesRead)
                                }
                            }
                        }
                    }

                    // Finalize. Only cache the blob if its content matches the hash
                    // it was requested under; caching a corrupt/forged blob would
                    // serve bad data forever and make clients re-download it from
                    // remote servers over and over. The response has already been
                    // streamed to the client at this point, so on mismatch we still
                    // return true — there is no way to retry another server.
                    val actualHash = digest.digest().toHex()
                    if (actualHash != hash) {
                        MorganiteLog.w(Morganite.TAG, "Hash mismatch from $url: expected $hash but got $actualHash, not caching")
                        tempFile.delete()
                    } else {
                        fileStore.moveFile(tempFile, hash)
                        MorganiteLog.d(Morganite.TAG, "Successfully streamed and saved $hash from $url")
                    }
                    true // Signal SUCCESS to the loop
                } catch (e: Exception) {
                    MorganiteLog.e(Morganite.TAG, "Error while streaming from $url", e)
                    if (tempFile.exists()) tempFile.delete()

                    // If the user (the client) disconnected, throw to stop everything
                    if (e is java.io.IOException && e.message?.contains("Broken pipe") == true) {
                        throw e
                    }
                    false // Server error mid-stream, return false to try next server
                }
            }
        } catch (e: RetryableTimeoutException) {
            throw e // Nothing was sent to the local client; the retry wrapper decides.
        } catch (e: Exception) {
            MorganiteLog.e(Morganite.TAG, "Network error fetching from $url", e)
            // Timeouts here happened while connecting/fetching headers, before the
            // response body started — retryable. Timeouts once streaming has begun
            // are handled by the catch inside the respondOutputStream block (the
            // response is already committed and cannot be retried).
            if (e.isTimeout()) throw RetryableTimeoutException(e)
            false // Connection error, return false to try next server
        }
    }

    /**
     * Downloads [url] into a temp file and returns it together with the SHA-256 of
     * its content and the origin's Content-Type, or null when the download failed.
     * Used by the Blossom server's mirror endpoints (BUD-04 `PUT /mirror`, BUD-13
     * `POST /<sha256>`), which only trust a blob after hashing it.
     *
     * Direct connections to this device or the local network are refused
     * ([PrivateAddressGuard]), on every redirect hop: the URL comes from a client.
     *
     * @param expectedSize when known (a BUD-10 `sz` hint), a response whose
     *   Content-Length differs is skipped before downloading it.
     * @throws SizeLimitExceededException when the blob is larger than [maxBytes],
     *   judged from the response's Content-Length and again while copying (the
     *   header can be missing or wrong).
     */
    internal suspend fun downloadToTemp(url: String, maxBytes: Long, expectedSize: Long? = null): DownloadedBlob? {
        val useTor = url.contains(".onion") || settingsStore.settings.value.useTorForAllUrls
        val needsTor = settingsStore.settings.value.useTor && useTor
        MorganiteLog.d(Morganite.TAG, "Downloading $url (Use Tor: $useTor)")

        var attempt = 1
        while (true) {
            // Re-check Tor readiness and re-pick the client on every attempt, like
            // fetchWithRetry does for the cache fills.
            if (needsTor) ensureTorReady()
            val client = blobFetchClient(useTor)
            try {
                return downloadToTempOnce(client, url, maxBytes, expectedSize)
            } catch (_: RetryableTimeoutException) {
                if (attempt >= MAX_FETCH_ATTEMPTS) {
                    MorganiteLog.w(Morganite.TAG, "Download from $url timed out $attempt times, giving up")
                    return null
                }
                attempt++
                MorganiteLog.d(Morganite.TAG, "Download from $url timed out, retrying (attempt $attempt of $MAX_FETCH_ATTEMPTS)")
                delay(RETRY_DELAY_MS)
            }
        }
    }

    // Runs on Dispatchers.IO: OkHttp's execute() and the stream copy are blocking.
    private suspend fun downloadToTempOnce(
        client: OkHttpClient,
        url: String,
        maxBytes: Long,
        expectedSize: Long?,
    ): DownloadedBlob? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    MorganiteLog.d(Morganite.TAG, "Download failed from $url: ${response.code}")
                    return@withContext null
                }
                val declaredLength = response.body.contentLength()
                if (declaredLength > maxBytes) throw SizeLimitExceededException(maxBytes)
                if (expectedSize != null && declaredLength >= 0 && declaredLength != expectedSize) {
                    MorganiteLog.d(Morganite.TAG, "Skipping $url: $declaredLength bytes, expected $expectedSize")
                    return@withContext null
                }
                val contentType = response.header("Content-Type")

                val tempFile = File.createTempFile("download-", ".tmp")
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    response.body.byteStream().use { inputStream ->
                        tempFile.outputStream().use { fileOut ->
                            val buffer = ByteArray(COPY_BUFFER_SIZE)
                            while (true) {
                                val bytesRead = inputStream.read(buffer)
                                if (bytesRead == -1) break
                                total += bytesRead
                                if (total > maxBytes) throw SizeLimitExceededException(maxBytes)
                                digest.update(buffer, 0, bytesRead)
                                fileOut.write(buffer, 0, bytesRead)
                            }
                        }
                    }
                    DownloadedBlob(tempFile, digest.digest().toHex(), contentType)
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

    /**
     * Serves a blob by hash. Shared by the cache server (BUD-10) and the Blossom
     * server: [localLookup] resolves a hash to a file within whichever stores that
     * server owns, and anything missing is fetched from the `xs`/`as` hints (and
     * ends up in the cache, since a proxied blob has no upload owner).
     * [mimeTypeOf] picks the Content-Type of a local file; the Blossom server uses
     * it to serve uploads with the type recorded at upload time.
     */
    internal suspend fun serveBlob(
        call: ApplicationCall,
        localLookup: (String) -> File? = fileStore::getFileByHash,
        mimeTypeOf: suspend (hash: String, file: File) -> String = { _, file -> fileStore.detectMimeType(file) },
    ) {
        val path = call.request.path() // e.g., "/b1674...f553.pdf"
        MorganiteLog.d(Morganite.TAG, "GET request: $path")
        val match = BLOB_PATH_REGEX.find(path) ?: run {
            MorganiteLog.d(Morganite.TAG, "Invalid SHA-256 hash in path: $path")
            return call.respond(HttpStatusCode.BadRequest, "Invalid SHA-256 hash")
        }

        val hash = match.groupValues[1]
        val extension = match.groupValues.getOrNull(2) ?: ""

        // Check if blob exists locally
        val file = localLookup(hash)
        if (file != null && file.exists()) {
            val hashETag = "\"$hash\""
            if (call.request.header(HttpHeaders.IfNoneMatch) == hashETag) {
                MorganiteLog.d(Morganite.TAG, "Serving $hash (Not Modified)")
                return call.respond(HttpStatusCode.NotModified)
            }

            val mimeType = mimeTypeOf(hash, file)
            MorganiteLog.d(Morganite.TAG, "Serving $hash from local storage ($mimeType)")
            call.respondFile(file) {
                call.response.headers.appendIfAbsent(HttpHeaders.ContentType, mimeType)
                call.response.headers.appendIfAbsent(HttpHeaders.ETag, hashETag)
            }
            return
        }

        // Blob not found locally → attempt proxy retrieval using BUD-10 hints
        val xsServers = call.request.queryParameters.getAll("xs") ?: emptyList()
        val authorPubkeys = call.request.queryParameters.getAll("as") ?: emptyList()

        MorganiteLog.d(Morganite.TAG, "$hash not found locally. Attempting proxy (xs: ${xsServers.size}, as: ${authorPubkeys.size})")

        // Attempt retrieval from xs hints
        for (server in xsServers) {
            MorganiteLog.d(Morganite.TAG, "Trying xs hint server: $server")
            val success = tryFetchAndStream(server, hash, extension, call)
            if (success) return // Exit the route on first success
        }

        // Attempt retrieval from author server lists
        for (pubkey in authorPubkeys) {
            val servers = fetchAuthorServers(pubkey) // BUD-03 kind:10063
            for (server in servers) {
                MorganiteLog.d(Morganite.TAG, "Trying author server: $server for $pubkey")
                val success = tryFetchAndStream(server, hash, extension, call)
                if (success) return // Exit the route on first success
            }
        }

        MorganiteLog.d(Morganite.TAG, "Resource $hash not found on any server")
        call.respond(HttpStatusCode.NotFound)
    }

    /** HEAD counterpart of [serveBlob]: no body, same lookup and proxy behaviour. */
    internal suspend fun headBlob(
        call: ApplicationCall,
        localLookup: (String) -> File? = fileStore::getFileByHash,
        mimeTypeOf: suspend (hash: String, file: File) -> String = { _, file -> fileStore.detectMimeType(file) },
    ) {
        val path = call.request.path()
        MorganiteLog.d(Morganite.TAG, "HEAD request: $path")
        val match = BLOB_PATH_REGEX.find(path) ?: run {
            MorganiteLog.d(Morganite.TAG, "Invalid SHA-256 hash in path: $path")
            return call.respond(HttpStatusCode.BadRequest)
        }

        val hash = match.groupValues[1]
        val extension = match.groupValues.getOrNull(2) ?: ""

        var file = localLookup(hash)
        if (file == null || !file.exists()) {
            // Blob not found locally → attempt proxy retrieval using BUD-10 hints
            val xsServers = call.request.queryParameters.getAll("xs") ?: emptyList()
            val authorPubkeys = call.request.queryParameters.getAll("as") ?: emptyList()

            MorganiteLog.d(Morganite.TAG, "$hash not found locally for HEAD. Attempting proxy (xs: ${xsServers.size}, as: ${authorPubkeys.size})")

            for (server in xsServers) {
                MorganiteLog.d(Morganite.TAG, "Trying xs hint server: $server")
                if (tryFetchAndSave(server, hash, extension)) {
                    file = localLookup(hash)
                    break
                }
            }

            if (file == null || !file.exists()) {
                for (pubkey in authorPubkeys) {
                    val servers = fetchAuthorServers(pubkey)
                    var found = false
                    for (server in servers) {
                        MorganiteLog.d(Morganite.TAG, "Trying author server: $server for $pubkey")
                        if (tryFetchAndSave(server, hash, extension)) {
                            file = localLookup(hash)
                            found = true
                            break
                        }
                    }
                    if (found) break
                }
            }
        }

        if (file == null || !file.exists()) {
            MorganiteLog.d(Morganite.TAG, "File not found for hash: $hash")
            return call.respond(HttpStatusCode.NotFound)
        }

        val mimeType = mimeTypeOf(hash, file)
        MorganiteLog.d(Morganite.TAG, "HEAD response for $hash: $mimeType, ${file.length()} bytes")

        // Answer with a body-less content that carries the blob's length. Appending
        // Content-Length by hand and never responding made Ktor add its own
        // "Content-Length: 0" for the empty response, so every HEAD carried two
        // conflicting lengths, which strict clients (Node's fetch) reject.
        val length = file.length()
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

    fun startMonitoring() {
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
    private fun startKtorHttpServer(host: String = "0.0.0.0", port: Int = SERVER_PORT): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> {
        return embeddedServer(
            CIO,
            port = port,
            host = host,
        ) {
            install(PartialContent)
            install(CachingHeaders)

            routing {
                route("/") {
                    options {
                        call.applyCorsHeaders()
                        call.respond(HttpStatusCode.OK)
                    }

                    head {
                        call.respondText("")
                    }
                }

                route("/{path...}") {
                    options {
                        call.applyCorsHeaders()
                        call.respond(HttpStatusCode.OK)
                    }

                    get {
                        serveBlob(call)
                    }

                    head {
                        headBlob(call)
                    }
                }
            }
        }
    }

    companion object {
        /** Blob hash with an optional extension, as found at the end of a request path. */
        private val BLOB_PATH_REGEX = Regex("([0-9a-f]{64})(\\.[a-z0-9]+)?")
    }
}
